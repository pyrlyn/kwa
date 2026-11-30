package kwa.cli

import kwa.execution.FunctionInstance
import kwa.execution.LinkException
import kwa.execution.Store
import kwa.execution.Trap
import kwa.execution.Value
import kwa.execution.instantiate
import kwa.module.ValueType
import kwa.validation.ModuleValidationException
import kwa.validation.validateModule

/**
 * `kwa run`: validates and instantiates the module at [path] without imports, calls its exported
 * function [export] with [arguments] parsed by the parameter types, and prints the results.
 */
internal fun runExport(
    path: String,
    export: String,
    arguments: List<String>,
    io: CliIo,
): Int {
    val module = load(path, io) ?: return EXIT_FAILURE
    try {
        validateModule(module)
    } catch (failure: ModuleValidationException) {
        io.err("kwa: $path: invalid module: ${failure.message}")
        return EXIT_FAILURE
    }
    return try {
        val store = Store()
        val instance = store.instantiate(module)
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
