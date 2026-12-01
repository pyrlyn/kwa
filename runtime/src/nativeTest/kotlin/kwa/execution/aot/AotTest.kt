@file:OptIn(ExperimentalForeignApi::class)

package kwa.execution.aot

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.pointed
import kotlinx.cinterop.toKString
import platform.posix.closedir
import platform.posix.opendir
import platform.posix.readdir
import platform.posix.rmdir

import kwa.binary.decodeModule
import kwa.execution.ImportResolver
import kwa.execution.ModuleInstance
import kwa.execution.Store
import kwa.execution.Trap
import kwa.execution.TrapKind
import kwa.execution.Value
import kwa.execution.WasmFunction
import kwa.execution.instantiate
import kwa.module.FunctionType
import kwa.module.ValueType
import kwa.validation.ModuleValidationException
import kwa.validation.validateModule
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// The AOT tests compile testdata/aot.wasm with the clang on the PATH (or KWA_CC), as
// `kwa compile` does, and check that native code and the interpreter agree on every export.

/** Snapshot of testdata/aot.wasm (wasm-tools parse testdata/aot.wat). */
private val AOT_MODULE: ByteArray =
    hex(
        """
        0061736d0100000001540f60027f7f017f60017f017f60017f017e60027e7e017e60017e017e60017c017f60017d017e
        60027d7d017d60027c7e017c60027c7c017f60027f7f027f7f60037f7e7e017e60037f7f7f017f6000017f600000020c
        0104686f7374036164640000031f1e00000102010000030104050605070809020101010101010b0c000d010e01040401
        7000040504010101030612027f0141000b7c0044000000000000f83f0b07fd011c036669620003056669623634000405
        636f756e740005056469765f7300060572656d5f730007076469765f7536340008046269747300090477696465000a05
        7472756e63000b097472756e635f753634000c097472756e635f736174000d05666c6f6174000e06646f75626c65000f
        07636f6d706172650010066d656d6f727900110467726f7700120462756c6b0013046c6f61640014047469636b001506
        7377697463680016047061697200170673656c656374001808696e646972656374001904686f7374001a0a7461626c65
        5f73697a65001b0e63616c6c735f66616c6c6261636b001c0b756e726561636861626c65001d0464656570001e090901
        0041000b030102030a80041e0700200020016a0b0700200020016b0b1c002000410248047f200005200041016b100320
        0041026b10036a0b0b2901027e42012102024003402000450d01200120027c200221012102200041016b21000c000b0b
        20010b2101017f024003402000450d01200120006a2101200041016b21000c000b0b20010b0700200020016d0b070020
        0020016f0b070020002001800b1d002000672000686a2000696a20004105777320004121766a2000c06a0b1800200042
        037e200042c1008685200042078a7c2000c47d0b05002000aa0b05002000af0b06002000fc030b1b0020002001962000
        2001979220009092200191922000200198940b160020009c2001baa02301a220009a99a12000b6bba30b190020002001
        632000200162410174722000200166410274720b1c00200020002d001041e4006a3b0120200029031020002e0120ac7c
        0b0c00200040003f004110746a0b240041c00020004108fc0b0041c80041104108fc0a000041c00028020041cc002802
        006a0b070020002802000b0b00230020006a240023000b1f00027f02400240024020000e020001020b410a0c020b4114
        0c010b411e0b0b150020004101020a41026a0b6c2000040141016a0b0b09002001200220001b0b0b0020012002200011
        00000b0b0020002001100041016a0b0500fc10000b0700101b20006a0b0300000b0900200041016a101e0b0b0e010041
        100b080102030405060708005c046e616d65012c060008686f73745f6164640103616464020373756203036669621b0a
        7461626c655f73697a651e04646565700209010402010161020162040901000662696e6172790711020007636f756e74
        657201057363616c65
        """,
    )

private const val HEX_RADIX = 16
private const val HEX_DIGITS_PER_BYTE = 2

private fun hex(text: String): ByteArray =
    text
        .filterNot { it.isWhitespace() }
        .chunked(HEX_DIGITS_PER_BYTE)
        .map { it.toInt(HEX_RADIX).toByte() }
        .toByteArray()

/** Compiled once: clang takes a moment, and every test reads the same artifact. */
private val ARTIFACT: CompiledArtifact by lazy { compileArtifact(AOT_MODULE) }

private val BINARY = FunctionType(listOf(ValueType.I32, ValueType.I32), listOf(ValueType.I32))

/** `host.add`, the import of the fixture. */
private fun hostImports(store: Store): ImportResolver {
    val add = store.hostFunction(BINARY) { (a, b) -> listOf(Value.I32((a as Value.I32).value + (b as Value.I32).value)) }
    return ImportResolver { module, name -> if (module == "host" && name == "add") add else null }
}

/** An interpreted instance of the fixture. */
private fun interpreted(): ModuleInstance {
    val module = decodeModule(AOT_MODULE).also { validateModule(it) }
    val store = Store()
    return store.instantiate(module, hostImports(store))
}

/** An instance of the fixture made from its artifact, after a round trip through its bytes. */
private fun native(artifact: ByteArray = ARTIFACT.bytes): ModuleInstance {
    val code = loadArtifact(artifact)
    val store = Store()
    return store.instantiate(code.module, hostImports(store), code)
}

/** A call's outcome in a form two engines can be compared by: the results, or the trap kind. */
private fun outcome(
    instance: ModuleInstance,
    name: String,
    arguments: List<Value>,
): Any =
    try {
        instance.invoke(name, arguments).map(::comparable)
    } catch (trap: Trap) {
        trap.kind
    }

/** Floats by their bits, except that any NaN equals any other: their payloads may differ. */
private fun comparable(value: Value): Any =
    when (value) {
        is Value.F32 -> if (value.value.isNaN()) "nan" else value
        is Value.F64 -> if (value.value.isNaN()) "nan" else value
        else -> value
    }

private fun i32(value: Int) = Value.I32(value)

private fun i64(value: Long) = Value.I64(value)

private fun f32(value: Float) = Value.f32(value)

private fun f64(value: Double) = Value.f64(value)

/** Calls in order: some of them change memory or globals, which the later ones then read. */
private val CALLS: List<Pair<String, List<Value>>> =
    listOf(
        "fib" to listOf(i32(0)),
        "fib" to listOf(i32(1)),
        "fib" to listOf(i32(20)),
        "fib64" to listOf(i32(0)),
        "fib64" to listOf(i32(90)),
        "count" to listOf(i32(0)),
        "count" to listOf(i32(100_000)),
        "div_s" to listOf(i32(-7), i32(2)),
        "div_s" to listOf(i32(1), i32(0)),
        "div_s" to listOf(i32(Int.MIN_VALUE), i32(-1)),
        "rem_s" to listOf(i32(Int.MIN_VALUE), i32(-1)),
        "rem_s" to listOf(i32(-7), i32(2)),
        "rem_s" to listOf(i32(-7), i32(0)),
        "div_u64" to listOf(i64(-1), i64(3)),
        "bits" to listOf(i32(0)),
        "bits" to listOf(i32(-1)),
        "bits" to listOf(i32(0x1234_5678)),
        "wide" to listOf(i64(0)),
        "wide" to listOf(i64(-1)),
        "wide" to listOf(i64(Long.MIN_VALUE)),
        "trunc" to listOf(f64(-1.9)),
        "trunc" to listOf(f64(2147483647.9)),
        "trunc" to listOf(f64(2147483648.0)),
        "trunc" to listOf(f64(Double.NaN)),
        "trunc_u64" to listOf(f32(1.5f)),
        "trunc_u64" to listOf(f32(-1f)),
        "trunc_u64" to listOf(f32(1.8e19f)),
        "trunc_u64" to listOf(f32(1.9e19f)),
        "trunc_sat" to listOf(f64(Double.NaN)),
        "trunc_sat" to listOf(f64(-5.0)),
        "trunc_sat" to listOf(f64(1e20)),
        "trunc_sat" to listOf(f64(3.7)),
        "float" to listOf(f32(1.5f), f32(-2.25f)),
        "float" to listOf(f32(-0f), f32(0f)),
        "float" to listOf(f32(Float.NaN), f32(1f)),
        "double" to listOf(f64(2.75), i64(5)),
        "double" to listOf(f64(-1.5), i64(-1)),
        "compare" to listOf(f64(1.0), f64(2.0)),
        "compare" to listOf(f64(Double.NaN), f64(1.0)),
        "compare" to listOf(f64(2.0), f64(2.0)),
        "memory" to listOf(i32(0)),
        "memory" to listOf(i32(4)),
        "memory" to listOf(i32(65535)),
        "load" to listOf(i32(16)),
        "load" to listOf(i32(65533)),
        "load" to listOf(i32(-1)),
        "grow" to listOf(i32(0)),
        "grow" to listOf(i32(1)),
        "grow" to listOf(i32(5)),
        "load" to listOf(i32(65536 + 4)),
        "bulk" to listOf(i32(0x11)),
        "tick" to listOf(i32(1)),
        "tick" to listOf(i32(41)),
        "switch" to listOf(i32(0)),
        "switch" to listOf(i32(1)),
        "switch" to listOf(i32(2)),
        "switch" to listOf(i32(-1)),
        "pair" to listOf(i32(0)),
        "pair" to listOf(i32(5)),
        "select" to listOf(i32(0), i64(1), i64(2)),
        "select" to listOf(i32(7), i64(1), i64(2)),
        "indirect" to listOf(i32(0), i32(5), i32(3)),
        "indirect" to listOf(i32(1), i32(5), i32(3)),
        "indirect" to listOf(i32(2), i32(5), i32(3)),
        "indirect" to listOf(i32(3), i32(5), i32(3)),
        "indirect" to listOf(i32(9), i32(5), i32(3)),
        "host" to listOf(i32(2), i32(3)),
        "table_size" to emptyList(),
        "calls_fallback" to listOf(i32(1)),
        "unreachable" to emptyList(),
        "deep" to listOf(i32(0)),
        // After the traps the instance must still work.
        "fib" to listOf(i32(10)),
        "tick" to listOf(i32(0)),
    )

class AotTest {
    @Test
    fun nativeCodeAgreesWithTheInterpreter() {
        val reference = interpreted()
        val compiled = native()
        for ((name, arguments) in CALLS) {
            assertEquals(outcome(reference, name, arguments), outcome(compiled, name, arguments), "$name $arguments")
        }
        assertEquals(reference.memoryBytes(), compiled.memoryBytes())
        // And the code that ran was native: every compiled export has an entry point bound to it.
        for (index in ARTIFACT.compiledFunctions) {
            assertTrue((compiled.functions[index] as WasmFunction).native != null, "function $index")
        }
    }

    @Test
    fun trapsAreReportedWithTheirKind() {
        val compiled = native()
        assertEquals(TrapKind.IntegerDivideByZero, outcome(compiled, "div_s", listOf(i32(1), i32(0))))
        assertEquals(TrapKind.IntegerOverflow, outcome(compiled, "div_s", listOf(i32(Int.MIN_VALUE), i32(-1))))
        assertEquals(TrapKind.InvalidConversionToInteger, outcome(compiled, "trunc", listOf(f64(Double.NaN))))
        assertEquals(TrapKind.IntegerOverflow, outcome(compiled, "trunc", listOf(f64(3e9))))
        assertEquals(TrapKind.MemoryOutOfBounds, outcome(compiled, "load", listOf(i32(65533))))
        assertEquals(TrapKind.Unreachable, outcome(compiled, "unreachable", emptyList()))
        assertEquals(TrapKind.CallStackExhausted, outcome(compiled, "deep", listOf(i32(0))))
        assertEquals(TrapKind.IndirectCallTypeMismatch, outcome(compiled, "indirect", listOf(i32(2), i32(1), i32(1))))
        assertEquals(TrapKind.UninitializedElement, outcome(compiled, "indirect", listOf(i32(3), i32(1), i32(1))))
        assertEquals(TrapKind.UndefinedElement, outcome(compiled, "indirect", listOf(i32(4), i32(1), i32(1))))
    }

    @Test
    fun aHostTrapCrossesNativeFrames() {
        val code = loadArtifact(ARTIFACT.bytes)
        val store = Store()
        val failing = store.hostFunction(BINARY) { throw Trap(TrapKind.Unreachable, "from the host") }
        val instance = store.instantiate(code.module, { _, _ -> failing }, code)
        val trap = assertFailsWith<Trap> { instance.invoke("host", listOf(i32(1), i32(2))) }
        assertEquals("unreachable: from the host", trap.message)
        assertEquals(listOf<Value>(i32(55)), instance.invoke("fib", listOf(i32(10))))
    }

    @Test
    fun unsupportedFunctionsStayInTheInterpreter() {
        val module = decodeModule(AOT_MODULE)
        val imported = module.imports.size
        val tableSize = module.exports.single { it.name == "table_size" }.index.toInt()
        assertEquals(mapOf(tableSize to "table instructions"), ARTIFACT.fallbacks)
        assertEquals((imported until module.functionSpace.size).filter { it != tableSize }, ARTIFACT.compiledFunctions)
        assertEquals(ARTIFACT.compiledFunctions, loadArtifact(ARTIFACT.bytes).compiledFunctions)
    }

    @Test
    fun theHeaderNamesModuleEngineAndTarget() {
        val header = readArtifactHeader(ARTIFACT.bytes)
        assertEquals(AOT_ABI_VERSION, header.formatVersion)
        assertEquals(ENGINE_VERSION, header.engineVersion)
        assertEquals(hostTargetTriple(), header.targetTriple)
        assertContentEquals(sha256(AOT_MODULE), header.moduleHash)
    }

    @Test
    fun mismatchedHeadersAreRejected() {
        val bytes = ARTIFACT.bytes
        val engineAt = ARTIFACT_MAGIC.size + 2 * Int.SIZE_BYTES
        val tripleAt = engineAt + ENGINE_VERSION.length + Int.SIZE_BYTES
        val hashAt = tripleAt + hostTargetTriple().length
        val moduleAt = bytes.size - AOT_MODULE.size - Int.SIZE_BYTES - libraryLength(bytes) - Int.SIZE_BYTES

        fun rejected(
            expected: AotError,
            at: Int,
        ) {
            val changed = bytes.copyOf()
            changed[at] = (changed[at] + 1).toByte()
            val failure = assertFailsWith<AotException>("byte $at") { loadArtifact(changed) }
            assertEquals(expected, failure.error, failure.message)
        }
        rejected(AotError.Malformed, 0)
        rejected(AotError.FormatVersionMismatch, ARTIFACT_MAGIC.size)
        rejected(AotError.EngineVersionMismatch, engineAt)
        rejected(AotError.TargetMismatch, tripleAt)
        rejected(AotError.ModuleHashMismatch, hashAt)
        rejected(AotError.ModuleHashMismatch, moduleAt + AOT_MODULE.size - 1)
        for (cut in listOf(0, ARTIFACT_MAGIC.size, hashAt, bytes.size - 1)) {
            val failure = assertFailsWith<AotException>("cut at $cut") { loadArtifact(bytes.copyOf(cut)) }
            assertEquals(AotError.Malformed, failure.error)
        }
        assertEquals(AotError.Malformed, assertFailsWith<AotException> { loadArtifact(bytes + 0) }.error)
    }

    @Test
    fun codeOfAnotherModuleIsRefused() {
        val code = loadArtifact(ARTIFACT.bytes)
        val other = decodeModule(AOT_MODULE).also { validateModule(it) }
        val store = Store()
        assertFailsWith<IllegalArgumentException> { store.instantiate(other, hostImports(store), code) }
    }

    @Test
    fun invalidModulesAreNotCompiled() {
        // A function that claims an i32 result and leaves nothing.
        val invalid = hex("0061736d01000000010501600001 7f030201000a040102000b")
        assertFailsWith<ModuleValidationException> { compileArtifact(invalid) }
    }

    @Test
    fun aMissingCompilerIsReported() {
        val failure = assertFailsWith<AotException> { compileArtifact(AOT_MODULE, AotOptions(compiler = "kwa-no-such-clang")) }
        assertEquals(AotError.Toolchain, failure.error)
    }

    @Test
    fun theCacheKeepsOneLibraryPerArtifact() {
        val directory = createScratchFile(scratchDirectory(AotOptions())).also(::removeFile) + ".cache"
        val options = AotOptions(cacheDirectory = directory)
        val first = loadArtifact(ARTIFACT.bytes, options)
        val second = loadArtifact(ARTIFACT.bytes, options)
        val store = Store()
        for (code in listOf(first, second)) {
            val instance = store.instantiate(code.module, hostImports(store), code)
            assertEquals(listOf<Value>(i32(6765)), instance.invoke("fib", listOf(i32(20))))
        }
        val files = listDirectory(directory)
        assertEquals(1, files.size, "$files")
        assertTrue(files.single().startsWith("kwa-aot-"))
        files.forEach { removeFile("$directory/$it") }
        removeDirectory(directory)
    }

    @Test
    fun hostCallsCanReenterCompiledCode() {
        val code = loadArtifact(ARTIFACT.bytes)
        val store = Store()
        lateinit var instance: ModuleInstance
        // host.add calls back into the instance: fib(a) + b, through native code again.
        val reentrant =
            store.hostFunction(BINARY) { (a, b) ->
                val fib = instance.invoke("fib", listOf(a)).single() as Value.I32
                listOf(i32(fib.value + (b as Value.I32).value))
            }
        instance = store.instantiate(code.module, { _, _ -> reentrant }, code)
        assertEquals(listOf<Value>(i32(55 + 3 + 1)), instance.invoke("host", listOf(i32(10), i32(3))))
        assertEquals(listOf<Value>(i32(2)), instance.invoke("tick", listOf(i32(2))))
    }
}

/** The length of the native library, the last part of an artifact: counted back from the end. */
private fun libraryLength(artifact: ByteArray): Int = decodeArtifact(artifact).library.size

private fun ModuleInstance.memoryBytes(): List<Byte> = memories.first().bytes.toList()

private fun listDirectory(path: String): List<String> {
    val directory = opendir(path) ?: throw AssertionError("cannot open $path")
    try {
        return generateSequence { readdir(directory) }
            .map { it.pointed.d_name.toKString() }
            .filter { it != "." && it != ".." }
            .toList()
    } finally {
        closedir(directory)
    }
}

private fun removeDirectory(path: String) {
    rmdir(path)
}
