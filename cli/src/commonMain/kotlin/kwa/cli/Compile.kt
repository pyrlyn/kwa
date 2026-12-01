package kwa.cli

import kwa.binary.ModuleDecodeException
import kwa.execution.aot.AotException
import kwa.execution.aot.compileArtifact
import kwa.validation.ModuleValidationException

private const val OPTION_OUTPUT = "-o"
private const val OPTION_EMIT_LLVM = "--emit-llvm"
private const val WASM_SUFFIX = ".wasm"

/** The extension of an artifact, after Wasmtime's. */
internal const val ARTIFACT_SUFFIX = ".cwasm"

/**
 * `kwa compile <file.wasm> [-o <file.cwasm>] [--emit-llvm <file.ll>]`: compiles a module ahead of
 * time and writes the artifact (by default next to the module, with `.cwasm` for `.wasm`). Prints
 * how many functions were compiled and, one per line, each function left to the interpreter.
 */
internal fun compile(
    operands: List<String>,
    io: CliIo,
): Int {
    var input: String? = null
    var output: String? = null
    var llvm: String? = null
    var at = 0
    while (at < operands.size) {
        val operand = operands[at]
        when {
            operand == OPTION_OUTPUT || operand == OPTION_EMIT_LLVM -> {
                val value = operands.getOrNull(at + 1) ?: return usage(io)
                if (operand == OPTION_OUTPUT) output = value else llvm = value
                at += 2
            }

            input == null && !operand.startsWith("-") -> {
                input = operand
                at++
            }

            else -> {
                return usage(io)
            }
        }
    }
    val path = input ?: return usage(io)
    val target = output ?: (path.removeSuffix(WASM_SUFFIX) + ARTIFACT_SUFFIX)
    val bytes =
        try {
            io.readFile(path)
        } catch (failure: FileReadException) {
            io.err("kwa: ${failure.message}")
            return EXIT_FAILURE
        }
    val artifact =
        try {
            compileArtifact(bytes)
        } catch (failure: ModuleDecodeException) {
            io.err("kwa: $path: malformed module: ${failure.message}")
            return EXIT_FAILURE
        } catch (failure: ModuleValidationException) {
            io.err("kwa: $path: invalid module: ${failure.message}")
            return EXIT_FAILURE
        } catch (failure: AotException) {
            io.err("kwa: $path: cannot compile: ${failure.message}")
            return EXIT_FAILURE
        }
    try {
        io.writeFile(target, artifact.bytes)
        llvm?.let { io.writeFile(it, artifact.llvmIr.encodeToByteArray()) }
    } catch (failure: FileWriteException) {
        io.err("kwa: ${failure.message}")
        return EXIT_FAILURE
    }
    val total = artifact.compiledFunctions.size + artifact.fallbacks.size
    io.out("$target: ${artifact.compiledFunctions.size} of $total functions compiled to native code")
    for ((index, reason) in artifact.fallbacks) io.out("func $index: interpreter: $reason")
    return EXIT_OK
}

private fun usage(io: CliIo): Int {
    io.err(USAGE)
    return EXIT_USAGE
}
