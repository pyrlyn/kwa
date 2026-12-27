@file:OptIn(ExperimentalForeignApi::class)

package kwa.execution.aot

import kotlinx.cinterop.CFunction
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.get
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kwa.binary.decodeModule
import kwa.execution.ModuleInstance
import kwa.execution.NativeFunction
import kwa.execution.PrecompiledCode
import kwa.module.Module
import kwa.validation.validateModule
import kotlin.experimental.ExperimentalNativeApi
import platform.posix.RTLD_LOCAL
import platform.posix.RTLD_NOW
import platform.posix.dlclose
import platform.posix.dlerror
import platform.posix.dlopen
import platform.posix.dlsym

/** The C signature of `kwa_entry_<index>`: context, argument slots, result slots. */
internal typealias NativeEntry = CPointer<CFunction<(CPointer<LongVar>?, CPointer<LongVar>?, CPointer<LongVar>?) -> Unit>>

private const val MACOS_ARM64_TRIPLE = "arm64-apple-macosx11.0.0"
private const val LINUX_X64_TRIPLE = "x86_64-unknown-linux-gnu"

/** The optimization level the library is built with. */
private const val OPTIMIZATION = "-O2"

/**
 * The baseline x86-64 CPU: v2 has SSE4.1, so `floor`, `ceil`, `trunc` and `nearest` compile to
 * `roundss`/`roundsd` instead of calls into libm, and the library needs nothing but `memmove`
 * and `memset` from the process.
 */
private const val LINUX_X64_CPU = "-march=x86-64-v2"

/** The files of one compiler run, inside its scratch directory. */
private const val SCRATCH_SOURCE = "module.ll"
internal const val SCRATCH_LIBRARY = "module.so"
private const val SCRATCH_LOG = "clang.log"

/** Every target AOT supports, whatever the host. */
internal val AOT_TARGETS: List<String> = listOf(MACOS_ARM64_TRIPLE, LINUX_X64_TRIPLE)

@OptIn(ExperimentalNativeApi::class)
public actual fun hostTargetTriple(): String =
    when {
        Platform.osFamily == OsFamily.MACOSX && Platform.cpuArchitecture == CpuArchitecture.ARM64 -> MACOS_ARM64_TRIPLE
        Platform.osFamily == OsFamily.LINUX && Platform.cpuArchitecture == CpuArchitecture.X64 -> LINUX_X64_TRIPLE
        else -> throw AotException(AotError.TargetMismatch, "no AOT target for ${Platform.osFamily} ${Platform.cpuArchitecture}")
    }

/** The clang flags of code generation for [triple] on top of the common ones. */
private fun codeFlags(triple: String): List<String> = if (triple == LINUX_X64_TRIPLE) listOf(LINUX_X64_CPU) else emptyList()

/** The clang flags that link a shared library for [triple]. */
private fun linkFlags(triple: String): List<String> =
    // No C runtime on Linux: the library's few libc references resolve against the process at load time.
    listOf("-shared") + if (triple == LINUX_X64_TRIPLE) listOf("-nostdlib") else emptyList()

private fun compilerOf(options: AotOptions): String = options.compiler ?: environment("KWA_CC") ?: "clang"

public actual fun compileArtifact(
    wasm: ByteArray,
    options: AotOptions,
): CompiledArtifact {
    val module = decodeModule(wasm)
    validateModule(module)
    val triple = hostTargetTriple()
    val emitted = emitLlvmModule(module, triple)
    val library = buildLibrary(emitted.text, triple, options)
    return CompiledArtifact(encodeArtifact(triple, emitted.compiled, wasm, library), emitted.compiled, emitted.fallbacks, emitted.text)
}

/**
 * Runs clang on [ir] and returns the shared library it builds, or with [link] false only the
 * object file (which needs no linker for [triple], so any clang with that backend can check that
 * the IR compiles for a target other than the host). Every scratch file is deleted again.
 */
internal fun buildLibrary(
    ir: String,
    triple: String,
    options: AotOptions,
    link: Boolean = true,
): ByteArray {
    // The compiler's input and output have fixed names, so they live in a directory of their own.
    val scratch = createScratchDirectory(scratchDirectory(options))
    val source = "$scratch/$SCRATCH_SOURCE"
    val library = "$scratch/$SCRATCH_LIBRARY"
    val log = "$scratch/$SCRATCH_LOG"
    try {
        writeWholeFile(source, ir.encodeToByteArray())
        val compiler = compilerOf(options)
        val arguments =
            listOf(compiler, "--target=$triple", OPTIMIZATION, "-fPIC", "-w") + codeFlags(triple) +
                (if (link) linkFlags(triple) else listOf("-c")) + listOf("-o", library, source)
        val status = runProgram(arguments, log)
        if (status != 0) {
            val output = runCatching { readWholeFile(log).decodeToString() }.getOrDefault("")
            throw AotException(AotError.Toolchain, "$compiler exited with status $status\n${output.trimEnd()}")
        }
        return readWholeFile(library)
    } finally {
        listOf(source, library, log).forEach(::removeFile)
        removeDirectory(scratch)
    }
}

public actual fun loadArtifact(
    artifact: ByteArray,
    options: AotOptions,
): PrecompiledCode {
    val parts = decodeArtifact(artifact)
    checkArtifact(parts, hostTargetTriple())
    val module = decodeModule(parts.module)
    validateModule(module)
    val imported = module.functionSpace.size - module.functions.size
    for (index in parts.compiled) {
        if (index < imported || index >= module.functionSpace.size) {
            throw AotException(AotError.Malformed, "function $index is not defined by the module")
        }
    }
    val handle = openLibrary(parts.library, options)
    val entries =
        try {
            fun symbol(name: String): COpaquePointer =
                dlsym(handle, name) ?: throw AotException(AotError.Load, "the library has no symbol $name")

            val abi = symbol(ABI_SYMBOL).reinterpret<IntVar>()[0]
            if (abi != AOT_ABI_VERSION) throw AotException(AotError.FormatVersionMismatch, "the library is built for ABI $abi")
            parts.compiled.associateWith {
                symbol(entrySymbol(it)).reinterpret<CFunction<(CPointer<LongVar>?, CPointer<LongVar>?, CPointer<LongVar>?) -> Unit>>()
            }
        } catch (failure: Throwable) {
            dlclose(handle)
            throw failure
        }
    return NativeModuleCode(module, parts.compiled, entries, options.stackBudgetBytes)
}

/**
 * Loads [library]: writes it to a scratch file, loads that, and deletes the file again; a loaded
 * library stays mapped after its file is gone. The library is never unloaded, since functions
 * bound to instances may still point into it.
 */
private fun openLibrary(
    library: ByteArray,
    options: AotOptions,
): COpaquePointer {
    val path = createScratchFile(scratchDirectory(options))
    try {
        writeWholeFile(path, library)
        return dlopenChecked(path)
    } finally {
        removeFile(path)
    }
}

private fun dlopenChecked(path: String): COpaquePointer =
    dlopen(path, RTLD_NOW or RTLD_LOCAL) ?: throw AotException(AotError.Load, dlerror()?.toKString() ?: "dlopen failed")

private class NativeModuleCode(
    override val module: Module,
    override val compiledFunctions: List<Int>,
    private val entries: Map<Int, NativeEntry>,
    private val stackBudget: Long,
) : PrecompiledCode() {
    override fun bind(instance: ModuleInstance): Map<Int, NativeFunction> {
        val binding = NativeBinding(instance, stackBudget)
        return entries.mapValues { (index, entry) ->
            val results = module.functionType(index.toUInt())!!.results.size
            NativeFunction { arguments -> binding.invoke(entry, arguments, results) }
        }
    }
}
