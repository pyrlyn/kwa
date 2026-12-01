package kwa.cli

import kwa.binary.ModuleDecodeException
import kwa.execution.FunctionInstance
import kwa.execution.LinkException
import kwa.execution.PrecompiledCode
import kwa.execution.Store
import kwa.execution.StoreLimits
import kwa.execution.Trap
import kwa.execution.Value
import kwa.execution.aot.AotException
import kwa.execution.aot.loadArtifact
import kwa.execution.instantiate
import kwa.module.Module
import kwa.module.ValueType
import kwa.validation.ModuleValidationException
import kwa.validation.validateModule

/**
 * `kwa run`: validates and instantiates the module at [path] without imports, calls its exported
 * function [export] with [arguments] parsed by the parameter types, and prints the results. With
 * [precompiled] the file is an artifact of `kwa compile`, and its compiled functions run natively.
 */
internal fun runExport(
    path: String,
    export: String,
    arguments: List<String>,
    io: CliIo,
    limits: StoreLimits = StoreLimits(),
    precompiled: Boolean = false,
): Int {
    if (precompiled && limits.gas != null) {
        io.err("kwa: $OPTION_GAS cannot be used with $FLAG_ALLOW_PRECOMPILED: native code does not meter gas")
        return EXIT_USAGE
    }
    val code: PrecompiledCode?
    val module: Module
    if (precompiled) {
        code = loadPrecompiled(path, io) ?: return EXIT_FAILURE
        module = code.module
    } else {
        code = null
        module = load(path, io) ?: return EXIT_FAILURE
        try {
            validateModule(module)
        } catch (failure: ModuleValidationException) {
            io.err("kwa: $path: invalid module: ${failure.message}")
            return EXIT_FAILURE
        }
    }
    return try {
        val store = Store(limits)
        val instance = store.instantiate(module, precompiled = code)
        val function = instance.export(export) as? FunctionInstance
        if (function == null) {
            io.err("kwa: $path: no exported function ${quote(export)}")
            return EXIT_FAILURE
        }
        val parameters = function.type.parameters
        if (arguments.size != parameters.size) {
            io.err("kwa: ${quote(export)} takes ${parameters.size} argument(s), got ${arguments.size}")
            return EXIT_USAGE
        }
        val values =
            arguments.mapIndexed { index, text ->
                parseArgument(parameters[index], text) ?: run {
                    io.err("kwa: argument ${index + 1}: ${quote(text)} is not a ${parameters[index].text}")
                    return EXIT_USAGE
                }
            }
        store.invoke(function, values).forEach { io.out(formatResult(it)) }
        EXIT_OK
    } catch (failure: LinkException) {
        io.err("kwa: $path: cannot link: ${failure.message}")
        EXIT_FAILURE
    } catch (trap: Trap) {
        io.err("kwa: $path: trap: ${trap.message}")
        EXIT_FAILURE
    }
}

internal const val OPTION_GAS = "--gas"
internal const val OPTION_MAX_MEMORY = "--max-memory"

/** The options of `kwa run` and the operands after them. */
internal class RunOptions(
    val limits: StoreLimits,
    val rest: List<String>,
    /** `--allow-precompiled`: the file is an artifact of `kwa compile` rather than a module. */
    val precompiled: Boolean = false,
)

/**
 * Reads the leading `--gas <n>`, `--max-memory <bytes>` and `--allow-precompiled` options of
 * `kwa run`. Null on an unknown option, a repeated one, or a value that is not a whole number of
 * zero or more.
 */
internal fun parseRunOptions(operands: List<String>): RunOptions? {
    var gas: Long? = null
    var maxMemory: Long? = null
    var precompiled = false
    var index = 0
    while (index < operands.size && operands[index].startsWith("--")) {
        val option = operands[index]
        if (option == FLAG_ALLOW_PRECOMPILED) {
            if (precompiled) return null
            precompiled = true
            index++
            continue
        }
        val value = operands.getOrNull(index + 1)?.toLongOrNull()?.takeIf { it >= 0 } ?: return null
        when {
            option == OPTION_GAS && gas == null -> gas = value
            option == OPTION_MAX_MEMORY && maxMemory == null -> maxMemory = value
            else -> return null
        }
        index += 2
    }
    return RunOptions(StoreLimits(maxMemoryBytes = maxMemory, gas = gas), operands.drop(index), precompiled)
}

/** A number in the notation of [type]; integers may be written signed or unsigned. Null if it does not parse. */
internal fun parseArgument(
    type: ValueType,
    text: String,
): Value? =
    when (type) {
        ValueType.I32 -> (text.toIntOrNull() ?: text.toUIntOrNull()?.toInt())?.let { Value.I32(it) }
        ValueType.I64 -> (text.toLongOrNull() ?: text.toULongOrNull()?.toLong())?.let { Value.I64(it) }
        ValueType.F32 -> text.toFloatOrNull()?.let { Value.f32(it) }
        ValueType.F64 -> text.toDoubleOrNull()?.let { Value.f64(it) }
        ValueType.V128, ValueType.FuncRef, ValueType.ExternRef -> null
    }

/** A result as `kwa run` prints it: integers signed, floats in Kotlin's notation, references by kind. */
internal fun formatResult(value: Value): String =
    when (value) {
        is Value.I32 -> value.value.toString()
        is Value.I64 -> value.value.toString()
        is Value.F32 -> value.value.toString()
        is Value.F64 -> value.value.toString()
        is Value.FuncRef -> if (value.function == null) "ref.null func" else "ref.func"
        is Value.ExternRef -> if (value.reference == null) "ref.null extern" else "ref.extern"
    }

/** Reads and loads the artifact at [path]. A failure is reported on standard error and gives null. */
private fun loadPrecompiled(
    path: String,
    io: CliIo,
): PrecompiledCode? =
    try {
        loadArtifact(io.readFile(path))
    } catch (failure: FileReadException) {
        io.err("kwa: ${failure.message}")
        null
    } catch (failure: AotException) {
        io.err("kwa: $path: cannot load artifact: ${failure.message}")
        null
    } catch (failure: ModuleDecodeException) {
        io.err("kwa: $path: malformed module in artifact: ${failure.message}")
        null
    } catch (failure: ModuleValidationException) {
        io.err("kwa: $path: invalid module in artifact: ${failure.message}")
        null
    }
