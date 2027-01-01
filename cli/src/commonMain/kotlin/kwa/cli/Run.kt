package kwa.cli

import kwa.binary.ModuleDecodeException
import kwa.execution.ExceptionInstance
import kwa.execution.FunctionInstance
import kwa.execution.GuestException
import kwa.execution.LinkException
import kwa.execution.MemoryInstance
import kwa.execution.ModuleInstance
import kwa.execution.PrecompiledCode
import kwa.execution.Store
import kwa.execution.Trap
import kwa.execution.Value
import kwa.execution.aot.AotException
import kwa.execution.aot.loadArtifact
import kwa.execution.instantiate
import kwa.module.Module
import kwa.module.ValueType
import kwa.validation.ModuleValidationException
import kwa.validation.validateModule
import kwa.wasi.MEMORY_EXPORT
import kwa.wasi.START_EXPORT
import kwa.wasi.Wasi
import kwa.wasi.WasiExit

/** Digits after the point that tell any two doubles apart, and how far [exactText] looks, in units of the last one. */
private const val FRACTION_DIGITS = 16
private const val MAX_TEXT_ERROR = 9L

/**
 * `kwa run`: validates and instantiates the module named in [operands] with the WASI preview 1
 * imports, then either runs it as a WASI command (`_start`, exit status from `proc_exit`) or calls
 * the exported function named after the file with numeric arguments and prints the results. With
 * `--allow-precompiled` the file is an artifact of `kwa compile`, whose compiled functions run as
 * native code.
 */
internal fun runModule(
    operands: List<String>,
    io: CliIo,
): Int {
    val options =
        try {
            parseRunOptions(operands)
        } catch (usage: RunUsageException) {
            io.err("kwa: run: ${usage.message}")
            return EXIT_USAGE
        }
    val path = options.file
    val code: PrecompiledCode?
    val module: Module
    if (options.precompiled) {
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
    val wasi =
        try {
            Wasi(wasiConfig(options, io.wasi))
        } catch (usage: RunUsageException) {
            io.err("kwa: run: ${usage.message}")
            return EXIT_USAGE
        }
    return try {
        val store = Store(options.limits)
        val instance = store.instantiate(module, wasi.imports(store), code)
        // A module without a memory still runs; a WASI call that needs one then fails with `fault`.
        if (instance.export(MEMORY_EXPORT) is MemoryInstance) wasi.bind(instance)
        if (options.export == null) {
            if (instance.export(START_EXPORT) !is FunctionInstance) {
                io.err("kwa: $path: no exported function ${quote(START_EXPORT)}; name an export to call")
                return EXIT_FAILURE
            }
            instance.invoke(START_EXPORT)
            return EXIT_OK
        }
        callExport(path, instance, options.export, options.arguments, io)
    } catch (failure: LinkException) {
        io.err("kwa: $path: cannot link: ${failure.message}")
        EXIT_FAILURE
    } catch (exit: WasiExit) {
        exit.code
    } catch (trap: Trap) {
        io.err("kwa: $path: trap: ${trap.message}")
        EXIT_FAILURE
    } catch (thrown: GuestException) {
        io.err("kwa: $path: ${describeException(thrown.exception)}")
        EXIT_FAILURE
    }
}

/** The code of the artifact at [path], already checked against this engine; null after reporting why not. */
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

/** Calls the exported function [export] with [arguments] parsed by its parameter types and prints the results. */
private fun callExport(
    path: String,
    instance: ModuleInstance,
    export: String,
    arguments: List<String>,
    io: CliIo,
): Int {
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
    instance.store.invoke(function, values).forEach { io.out(formatResult(it)) }
    return EXIT_OK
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
        ValueType.V128, ValueType.FuncRef, ValueType.ExternRef, ValueType.ExnRef -> null
    }

/** A result as `kwa run` prints it: integers signed, floats in Kotlin's notation, references by kind. */
internal fun formatResult(value: Value): String =
    when (value) {
        is Value.I32 -> value.value.toString()
        is Value.I64 -> value.value.toString()
        is Value.F32 -> value.value.toString()
        is Value.F64 -> exactText(value.value)
        is Value.FuncRef -> if (value.function == null) "ref.null func" else "ref.func"
        is Value.V128 -> "v128 i64x2 0x${value.low.toHexString()} 0x${value.high.toHexString()}"
        is Value.ExternRef -> if (value.reference == null) "ref.null extern" else "ref.extern"
        is Value.ExnRef -> if (value.exception == null) "ref.null exn" else "ref.exn"
    }

/** An exception no guest function caught, with its values as `kwa run` prints results. */
private fun describeException(exception: ExceptionInstance): String {
    val values = exception.arguments
    return "uncaught exception" + if (values.isEmpty()) "" else values.joinToString(" ", ": ") { formatResult(it) }
}

/**
 * [value] in Kotlin's notation, as a decimal that reads back as the same number. Kotlin/Native 2.4 writes some
 * doubles, 2^64 among them, with a digit too few, so that the text means a neighbouring double. That happens only in
 * the notation with an exponent, and the right decimal is a few units of the last significant digit away.
 */
private fun exactText(value: Double): String {
    val text = value.toString()
    val end = text.indexOf('E')
    if (end < 0 || text.toDouble() == value) return text
    val point = text.indexOf('.')
    val digits = (text.take(point) + text.substring(point + 1, end)).padEnd(point + FRACTION_DIGITS, '0').toLong()
    return (1L..MAX_TEXT_ERROR)
        .flatMap { listOf(digits + it, digits - it) }
        .map { it.toString().run { take(point) + "." + drop(point) } + text.substring(end) }
        .firstOrNull { it.toDouble() == value } ?: text
}
