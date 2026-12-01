package kwa.cli

import kwa.binary.ModuleDecodeException
import kwa.binary.decodeModule
import kwa.module.Export
import kwa.module.ExternalKind
import kwa.module.FunctionType
import kwa.module.GlobalType
import kwa.module.Limits
import kwa.module.Module
import kwa.validation.ModuleValidationException
import kwa.validation.validateModule

internal const val EXIT_OK = 0
internal const val EXIT_FAILURE = 1
internal const val EXIT_USAGE = 2

private const val COMMAND_INSPECT = "inspect"
private const val COMMAND_VALIDATE = "validate"
private const val COMMAND_RUN = "run"
private const val COMMAND_SCRIPT = "script"
private const val COMMAND_COMPILE = "compile"

/** `kwa run --allow-precompiled`: the file is an artifact of `kwa compile`, as in Wasmtime. */
internal const val FLAG_ALLOW_PRECOMPILED = "--allow-precompiled"

/** `kwa script --aot`: every module of the script is compiled ahead of time before it is instantiated. */
internal const val FLAG_AOT = "--aot"

/** `run <file> <export>` before the arguments of the call. */
private const val RUN_FIXED_OPERANDS = 2
private val HELP_FLAGS = setOf("-h", "--help", "help")

private const val HEX_RADIX = 16

internal val USAGE =
    """
    usage: kwa <command>

    Commands:
      inspect <file.wasm>       Decode a module and print its exports, one per line.
      validate <file.wasm>...   Decode and validate modules; print a line for each valid one.
      run [--gas <n>] [--max-memory <bytes>] <file.wasm> <export> [argument...]
                                Instantiate a module and call an exported function with
                                the given numbers; print each result on its own line.
                                --gas allows n Wasm instructions, then traps; --max-memory
                                caps each linear memory.
      run --allow-precompiled [--max-memory <bytes>] <file.cwasm> <export> [argument...]
                                The same for an artifact of `kwa compile`: the compiled
                                functions run as native code. Native code does not meter
                                gas, so --gas is refused here.
      compile <file.wasm> [-o <file.cwasm>] [--emit-llvm <file.ll>]
                                Compile a module ahead of time to native code (needs clang;
                                see docs/aot.md) and write the artifact; print which
                                functions stay in the interpreter.
      script [--aot] <file>     Run a test script written by scripts/spec.py; with --aot
                                each module is compiled ahead of time first.
      help                      Print this text.

    Exit status: 0 on success, 1 if a file cannot be read, is not a well-formed module
    or (validate, run, compile) is not a valid one, if an artifact is refused, if the
    module cannot be instantiated or compiled, if the call traps or if a script command
    fails, 2 on a usage error.
    """.trimIndent()

internal class FileReadException(
    message: String,
) : Exception(message)

internal class FileWriteException(
    message: String,
) : Exception(message)

/** How the CLI reaches the outside world. Tests replace it, so the logic runs without files. */
internal interface CliIo {
    /** Reads a whole file, or throws [FileReadException]. */
    fun readFile(path: String): ByteArray

    /** Writes a whole file, replacing it, or throws [FileWriteException]. */
    fun writeFile(
        path: String,
        data: ByteArray,
    )

    fun out(line: String)

    fun err(line: String)
}

internal fun runCli(
    args: List<String>,
    io: CliIo,
): Int {
    val command = args.firstOrNull()
    val operands = args.drop(1)
    return when {
        command in HELP_FLAGS && operands.isEmpty() -> {
            io.out(USAGE)
            EXIT_OK
        }
        command == COMMAND_INSPECT && operands.size == 1 -> inspect(operands.single(), io)
        command == COMMAND_VALIDATE && operands.isNotEmpty() -> validate(operands, io)
        command == COMMAND_RUN -> {
            val options = parseRunOptions(operands)
            if (options == null || options.rest.size < RUN_FIXED_OPERANDS) {
                io.err(USAGE)
                EXIT_USAGE
            } else {
                val rest = options.rest
                runExport(rest[0], rest[1], rest.drop(RUN_FIXED_OPERANDS), io, options.limits, options.precompiled)
            }
        }
        command == COMMAND_SCRIPT && operands.size == 1 -> runScript(operands.single(), io)
        command == COMMAND_SCRIPT && operands.size == 2 && operands[0] == FLAG_AOT -> runScript(operands[1], io, aot = true)
        command == COMMAND_COMPILE && operands.isNotEmpty() -> compile(operands, io)
        else -> {
            io.err(USAGE)
            EXIT_USAGE
        }
    }
}

/** Reads and decodes the module at [path]. A failure is reported on standard error and gives null. */
internal fun load(
    path: String,
    io: CliIo,
): Module? =
    try {
        decodeModule(io.readFile(path))
    } catch (failure: FileReadException) {
        io.err("kwa: ${failure.message}")
        null
    } catch (failure: ModuleDecodeException) {
        io.err("kwa: $path: malformed module: ${failure.message}")
        null
    }

private fun inspect(
    path: String,
    io: CliIo,
): Int {
    val module = load(path, io) ?: return EXIT_FAILURE
    module.exports.forEach { io.out(describeExport(module, it)) }
    return EXIT_OK
}

/** Every file is checked, so that one run reports all of them; any failure makes the run fail. */
private fun validate(
    paths: List<String>,
    io: CliIo,
): Int {
    var status = EXIT_OK
    for (path in paths) {
        val module = load(path, io)
        val valid =
            module != null &&
                try {
                    validateModule(module)
                    true
                } catch (failure: ModuleValidationException) {
                    io.err("kwa: $path: invalid module: ${failure.message}")
                    false
                }
        if (valid) io.out("$path: valid") else status = EXIT_FAILURE
    }
    return status
}

/** One export in a form close to the text format, e.g. `func "add" (param i32 i32) (result i32)`. */
internal fun describeExport(
    module: Module,
    export: Export,
): String {
    val detail =
        when (export.kind) {
            ExternalKind.Function -> module.functionType(export.index)?.let(::describeFunctionType)
            ExternalKind.Table ->
                module.tableType(export.index)?.let { " ${it.elementType.text}${describeLimits(it.limits)}" }
            ExternalKind.Memory -> module.memoryType(export.index)?.let { describeLimits(it.limits) }
            ExternalKind.Global -> module.globalType(export.index)?.let(::describeGlobalType)
        }
    // The module is decoded but not validated, so an export may name something that does not exist.
    return "${export.kind.text} ${quote(export.name)}${detail ?: " <unresolved index ${export.index}>"}"
}

private fun describeFunctionType(type: FunctionType): String =
    buildString {
        if (type.parameters.isNotEmpty()) append(type.parameters.joinToString(" ", " (param ", ")") { it.text })
        if (type.results.isNotEmpty()) append(type.results.joinToString(" ", " (result ", ")") { it.text })
    }

private fun describeGlobalType(type: GlobalType): String =
    if (type.mutable) " (mut ${type.valueType.text})" else " ${type.valueType.text}"

private fun describeLimits(limits: Limits): String = " min=${limits.min}" + (limits.max?.let { " max=$it" } ?: "")

/**
 * Quotes a name the way the text format does. Names come from an untrusted file, so control
 * characters are escaped rather than sent to the terminal.
 */
internal fun quote(name: String): String =
    buildString {
        append('"')
        for (char in name) {
            when {
                char == '"' || char == '\\' -> append('\\').append(char)
                char.isISOControl() -> append("\\u{").append(char.code.toString(HEX_RADIX)).append('}')
                else -> append(char)
            }
        }
        append('"')
    }
