package kwa.cli

import kwa.binary.ModuleDecodeException
import kwa.binary.decodeModule
import kwa.execution.Extern
import kwa.execution.FunctionInstance
import kwa.execution.GlobalInstance
import kwa.execution.GuestException
import kwa.execution.ImportResolver
import kwa.execution.LinkException
import kwa.execution.ModuleInstance
import kwa.execution.PrecompiledCode
import kwa.execution.Store
import kwa.execution.Trap
import kwa.execution.Value
import kwa.execution.aot.AotException
import kwa.execution.aot.compileArtifact
import kwa.execution.aot.loadArtifact
import kwa.execution.instantiate
import kwa.module.FunctionType
import kwa.module.GlobalType
import kwa.module.Limits
import kwa.module.MemoryType
import kwa.module.TableType
import kwa.module.ValueType
import kwa.validation.ModuleValidationException
import kwa.validation.validateModule

// `kwa script`: the execution half of the official core tests. scripts/spec.py turns each
// converted .wast script into a plain text file with one command per line, and this runs it in one
// store, so that registered modules stay linked across commands. The format, field by field:
//
//   module <line> <name> <path>
//   register <line> <as> <name>
//   action <line> <action>
//   assert_return <line> <action> = <expected>...
//   assert_trap <line> <action> = <message>
//   assert_exhaustion <line> <action> = <message>
//   assert_exception <line> <action>
//   assert_unlinkable <line> <path> <message>
//   assert_uninstantiable <line> <path> <message>
//
//   <action> is `invoke <module> <field> <argument>...` or `get <module> <field>`
//
// Names, fields, paths and messages are hex-encoded UTF-8 so that they never contain a space; `-`
// means "none" (the current module, an unnamed module). A value is `<type>:<bits>` with the bits
// as an unsigned decimal, as wasm-tools writes them; an expected float may instead be
// `nan:canonical` or `nan:arithmetic`, and an expected reference `*` (any non-null one). A vector is
// `v128:<lane type>:<bits>,<bits>,...`, lane 0 first, each lane written like a scalar of its type.
//
// Every command prints `<line> ok` or `<line> fail <reason>` on standard output.

private const val NONE = "-"
private const val SEPARATOR = "="
private const val ANY_REFERENCE = "*"
private const val NULL = "null"
private const val NAN_CANONICAL = "nan:canonical"
private const val NAN_ARITHMETIC = "nan:arithmetic"
private const val V128_BITS = 128
private const val HEX_RADIX = 16
private const val HEX_DIGITS_PER_BYTE = 2

private const val F32_EXPONENT_AND_QUIET = 0x7FC0_0000
private const val F32_NO_SIGN = 0x7FFF_FFFF
private const val F64_EXPONENT_AND_QUIET = 0x7FF8_0000_0000_0000L
private const val F64_NO_SIGN = 0x7FFF_FFFF_FFFF_FFFFL

/** What the `spectest` module of the reference interpreter provides. */
private const val SPECTEST = "spectest"
private const val SPECTEST_GLOBAL_INTEGER = 666
private const val SPECTEST_GLOBAL_FLOAT = 666.6
private const val SPECTEST_TABLE_MIN = 10u
private const val SPECTEST_TABLE_MAX = 20u
private const val SPECTEST_MEMORY_MIN = 1u
private const val SPECTEST_MEMORY_MAX = 2u

private class ScriptFailure(
    message: String,
) : Exception(message)

/** A trap during an action, for the assertions that expect one. */
private class TrapFailure(
    val trap: Trap,
) : Exception(trap.message)

/** An exception that no guest function caught during an action, for the assertions that expect one. */
private class UncaughtFailure : Exception("uncaught exception")

internal fun runScript(
    path: String,
    io: CliIo,
    aot: Boolean = false,
): Int {
    val text =
        try {
            io.readFile(path).decodeToString()
        } catch (failure: FileReadException) {
            io.err("kwa: ${failure.message}")
            return EXIT_FAILURE
        }
    val runner = ScriptRunner(io, aot)
    var status = EXIT_OK
    for (line in text.lines()) {
        if (line.isBlank()) continue
        val fields = line.trim().split(' ')
        val number = fields.getOrElse(1) { "?" }
        try {
            runner.execute(fields)
            io.out("$number ok")
        } catch (failure: ScriptFailure) {
            io.out("$number fail ${failure.message}")
            status = EXIT_FAILURE
        } catch (failure: Exception) {
            // A malformed script line or a bug in the engine: report it and go on with the next line.
            io.out("$number fail error: ${failure::class.simpleName}: ${failure.message}")
            status = EXIT_FAILURE
        }
    }
    return status
}

private fun unhex(field: String): String =
    if (field == NONE) {
        ""
    } else {
        ByteArray(field.length / HEX_DIGITS_PER_BYTE) {
            field.substring(it * HEX_DIGITS_PER_BYTE, (it + 1) * HEX_DIGITS_PER_BYTE).toInt(HEX_RADIX).toByte()
        }.decodeToString()
    }

private class ScriptRunner(
    private val io: CliIo,
    /** Whether every module is compiled ahead of time, so that its supported functions run as native code. */
    private val aot: Boolean,
) {
    private val store = Store()
    private val spectest = spectest(store)
    private val named = HashMap<String, ModuleInstance>()
    private val registered = HashMap<String, ModuleInstance>()
    private var current: ModuleInstance? = null

    private val imports =
        ImportResolver { module, name ->
            if (module == SPECTEST) spectest[name] else registered[module]?.export(name)
        }

    /** Runs one command; throws [ScriptFailure] if it does not do what it expects. */
    fun execute(fields: List<String>) {
        try {
            dispatch(fields)
        } catch (unexpected: TrapFailure) {
            throw ScriptFailure("unexpected trap: ${unexpected.message}")
        } catch (unexpected: UncaughtFailure) {
            throw ScriptFailure("unexpected exception: ${unexpected.message}")
        }
    }

    private fun dispatch(fields: List<String>) {
        val command = fields[0]
        val rest = fields.drop(2)
        when (command) {
            "module" -> {
                val instance =
                    instantiate(
                        unhex(rest[1]),
                    ).getOrElse { throw ScriptFailure("cannot instantiate: ${it.message}") }
                current = instance
                if (rest[0] != NONE) named[rest[0]] = instance
            }

            "register" -> {
                registered[unhex(rest[0])] = module(rest[1])
            }

            "action" -> {
                perform(rest)
            }

            "assert_return" -> {
                val separator = rest.indexOf(SEPARATOR)
                val results = perform(rest.subList(0, separator))
                val expected = rest.subList(separator + 1, rest.size)
                if (results.size != expected.size || results.indices.any { !matches(results[it], expected[it]) }) {
                    throw ScriptFailure(
                        "expected ${expected.joinToString(" ")}, got ${results.joinToString(" ") { describe(it) }}",
                    )
                }
            }

            "assert_trap", "assert_exhaustion" -> {
                val separator = rest.indexOf(SEPARATOR)
                val message = unhex(rest[separator + 1])
                val results =
                    try {
                        perform(rest.subList(0, separator))
                    } catch (trap: TrapFailure) {
                        expectMessage(trap.trap.message ?: "", trap.trap.kind.message, message)
                        return
                    }
                throw ScriptFailure("expected a trap \"$message\", got ${results.joinToString(" ") { describe(it) }}")
            }

            "assert_exception" -> {
                val results =
                    try {
                        perform(rest)
                    } catch (_: UncaughtFailure) {
                        return
                    }
                throw ScriptFailure("expected an exception, got ${results.joinToString(" ") { describe(it) }}")
            }

            "assert_unlinkable", "assert_uninstantiable" -> {
                val message = unhex(rest[1])
                val outcome = instantiate(unhex(rest[0]))
                val failure =
                    outcome.exceptionOrNull()
                        ?: throw ScriptFailure("expected \"$message\", but the module instantiated")
                val expectedType = if (command == "assert_unlinkable") failure is LinkException else failure is Trap
                if (!expectedType) throw ScriptFailure("expected \"$message\", got ${failure.message}")
                val kind = if (failure is LinkException) failure.error.message else (failure as Trap).kind.message
                expectMessage(failure.message ?: "", kind, message)
            }

            else -> {
                throw ScriptFailure("unknown command $command")
            }
        }
    }

    /**
     * The message must name the same failure. The test suite sometimes adds a detail to it
     * ("uninitialized element 2"), so either the message starts with the expected text, or the
     * expected text starts with the message of the failure's kind.
     */
    private fun expectMessage(
        actual: String,
        kind: String,
        expected: String,
    ) {
        if (!actual.startsWith(expected) && !expected.startsWith(kind)) {
            throw ScriptFailure("expected \"$expected\", got \"$actual\"")
        }
    }

    private fun module(name: String): ModuleInstance =
        if (name == NONE) {
            current ?: throw ScriptFailure("no module")
        } else {
            named[name] ?: throw ScriptFailure("no module $name")
        }

    private fun instantiate(path: String): Result<ModuleInstance> {
        var precompiled: PrecompiledCode? = null
        val module =
            try {
                val bytes = io.readFile(path)
                if (aot) {
                    precompiled = loadArtifact(compileArtifact(bytes).bytes)
                    precompiled.module
                } else {
                    decodeModule(bytes).also { validateModule(it) }
                }
            } catch (failure: FileReadException) {
                throw ScriptFailure(failure.message ?: "cannot read $path")
            } catch (failure: ModuleDecodeException) {
                throw ScriptFailure("malformed module: ${failure.message}")
            } catch (failure: ModuleValidationException) {
                throw ScriptFailure("invalid module: ${failure.message}")
            } catch (failure: AotException) {
                throw ScriptFailure("aot: ${failure.message}")
            }
        return try {
            Result.success(store.instantiate(module, imports, precompiled))
        } catch (failure: LinkException) {
            Result.failure(failure)
        } catch (failure: Trap) {
            Result.failure(failure)
        } catch (failure: GuestException) {
            Result.failure(failure)
        }
    }

    /**
     * Runs an action. A trap becomes a [TrapFailure] and an exception an [UncaughtFailure], for the
     * assertions that expect one; any other problem is a [ScriptFailure].
     */
    private fun perform(action: List<String>): List<Value> {
        val instance = module(action[1])
        val field = unhex(action[2])
        val extern = instance.export(field) ?: throw ScriptFailure("no export \"$field\"")
        return when (action[0]) {
            "get" -> {
                listOf((extern as? GlobalInstance ?: throw ScriptFailure("\"$field\" is not a global")).value)
            }

            "invoke" -> {
                val function = extern as? FunctionInstance ?: throw ScriptFailure("\"$field\" is not a function")
                val arguments = action.drop(3).map { parseValue(it) }
                try {
                    store.invoke(function, arguments)
                } catch (trap: Trap) {
                    throw TrapFailure(trap)
                } catch (_: GuestException) {
                    throw UncaughtFailure()
                } catch (failure: IllegalArgumentException) {
                    throw ScriptFailure(failure.message ?: "bad arguments")
                }
            }

            else -> {
                throw ScriptFailure("unknown action ${action[0]}")
            }
        }
    }
}

// wasm-tools writes the bits unsigned, but some values signed (`-1`); both mean the same bits.

private fun bits32(text: String): Int = text.toIntOrNull() ?: text.toUInt().toInt()

private fun bits64(text: String): Long = text.toLongOrNull() ?: text.toULong().toLong()

private fun parseValue(field: String): Value {
    val (type, bits) = field.split(':', limit = 2).let { it[0] to it[1] }
    return when (type) {
        "i32" -> Value.I32(bits32(bits))
        "i64" -> Value.I64(bits64(bits))
        "f32" -> Value.F32(bits32(bits))
        "f64" -> Value.F64(bits64(bits))
        "funcref" -> if (bits == NULL) Value.FuncRef(null) else throw ScriptFailure("cannot pass a non-null funcref")
        "exnref" -> if (bits == NULL) Value.ExnRef(null) else throw ScriptFailure("cannot pass a non-null exnref")
        "externref" -> Value.ExternRef(if (bits == NULL) null else bits.toLong())
        "v128" -> parseVector(bits)
        else -> throw ScriptFailure("unsupported value $field")
    }
}

/** The lane type and the lanes of `<lane type>:<bits>,<bits>,...`. */
private fun lanesOf(text: String): Pair<String, List<String>> =
    text.split(':', limit = 2).let { it[0] to it[1].split(',') }

/** The lanes [lanes] of type [type] packed into a vector. */
private fun parseVector(text: String): Value.V128 {
    val (type, lanes) = lanesOf(text)
    val laneBits = V128_BITS / lanes.size
    val mask = if (laneBits == Long.SIZE_BITS) -1L else (1L shl laneBits) - 1
    val halves = LongArray(2)
    for ((index, lane) in lanes.withIndex()) {
        val bits =
            when (val value = parseValue("${if (laneBits < Int.SIZE_BITS) "i32" else type}:$lane")) {
                is Value.I32 -> value.value.toLong()
                is Value.I64 -> value.value
                is Value.F32 -> value.bits.toLong()
                is Value.F64 -> value.bits
                else -> throw ScriptFailure("unsupported lane type $type")
            }
        val at = index * laneBits
        halves[at / Long.SIZE_BITS] = halves[at / Long.SIZE_BITS] or ((bits and mask) shl (at % Long.SIZE_BITS))
    }
    return Value.V128(halves[0], halves[1])
}

/** Compares a vector lane by lane, because a lane may be any NaN of a class. */
private fun matchesLanes(
    actual: Value.V128,
    expected: String,
): Boolean {
    val (type, lanes) = lanesOf(expected)
    if (type != "f32" && type != "f64") return actual == parseVector(expected)
    return lanes.withIndex().all { (index, lane) ->
        val value =
            if (type == "f64") {
                Value.F64(if (index == 0) actual.low else actual.high)
            } else {
                val half = if (index < 2) actual.low else actual.high
                Value.F32((half ushr (index % 2 * Int.SIZE_BITS)).toInt())
            }
        matches(value, "$type:$lane")
    }
}

private fun matches(
    actual: Value,
    expected: String,
): Boolean {
    val (type, bits) = expected.split(':', limit = 2).let { it[0] to it[1] }
    if (actual.type.text != type) return false
    return when (actual) {
        is Value.I32 -> {
            actual.value == bits32(bits)
        }

        is Value.I64 -> {
            actual.value == bits64(bits)
        }

        is Value.F32 -> {
            when (bits) {
                NAN_CANONICAL -> actual.bits and F32_NO_SIGN == F32_EXPONENT_AND_QUIET
                NAN_ARITHMETIC -> actual.bits and F32_EXPONENT_AND_QUIET == F32_EXPONENT_AND_QUIET
                else -> actual.bits == bits32(bits)
            }
        }

        is Value.F64 -> {
            when (bits) {
                NAN_CANONICAL -> actual.bits and F64_NO_SIGN == F64_EXPONENT_AND_QUIET
                NAN_ARITHMETIC -> actual.bits and F64_EXPONENT_AND_QUIET == F64_EXPONENT_AND_QUIET
                else -> actual.bits == bits64(bits)
            }
        }

        is Value.V128 -> {
            matchesLanes(actual, bits)
        }

        is Value.FuncRef -> {
            when (bits) {
                NULL -> actual.function == null
                ANY_REFERENCE -> actual.function != null
                else -> false
            }
        }

        is Value.ExnRef -> {
            when (bits) {
                NULL -> actual.exception == null
                ANY_REFERENCE -> actual.exception != null
                else -> false
            }
        }

        is Value.ExternRef -> {
            when (bits) {
                NULL -> actual.reference == null
                ANY_REFERENCE -> actual.reference != null
                else -> actual.reference == bits.toLong()
            }
        }
    }
}

private fun describe(value: Value): String =
    when (value) {
        is Value.I32 -> "i32:${value.value.toUInt()}"
        is Value.I64 -> "i64:${value.value.toULong()}"
        is Value.F32 -> "f32:${value.bits.toUInt()}"
        is Value.F64 -> "f64:${value.bits.toULong()}"
        is Value.V128 -> "v128:i64:${value.low.toULong()},${value.high.toULong()}"
        is Value.FuncRef -> "funcref:${if (value.function == null) NULL else ANY_REFERENCE}"
        is Value.ExnRef -> "exnref:${if (value.exception == null) NULL else ANY_REFERENCE}"
        is Value.ExternRef -> "externref:${value.reference ?: NULL}"
    }

private fun spectest(store: Store): Map<String, Extern> {
    fun print(vararg parameters: ValueType) =
        store.hostFunction(FunctionType(parameters.toList(), emptyList())) { emptyList() }
    return mapOf(
        "print" to print(),
        "print_i32" to print(ValueType.I32),
        "print_i64" to print(ValueType.I64),
        "print_f32" to print(ValueType.F32),
        "print_f64" to print(ValueType.F64),
        "print_i32_f32" to print(ValueType.I32, ValueType.F32),
        "print_f64_f64" to print(ValueType.F64, ValueType.F64),
        "global_i32" to store.global(GlobalType(ValueType.I32, false), Value.I32(SPECTEST_GLOBAL_INTEGER)),
        "global_i64" to store.global(GlobalType(ValueType.I64, false), Value.I64(SPECTEST_GLOBAL_INTEGER.toLong())),
        "global_f32" to store.global(GlobalType(ValueType.F32, false), Value.f32(SPECTEST_GLOBAL_FLOAT.toFloat())),
        "global_f64" to store.global(GlobalType(ValueType.F64, false), Value.f64(SPECTEST_GLOBAL_FLOAT)),
        "table" to store.table(TableType(ValueType.FuncRef, Limits(SPECTEST_TABLE_MIN, SPECTEST_TABLE_MAX))),
        "memory" to store.memory(MemoryType(Limits(SPECTEST_MEMORY_MIN, SPECTEST_MEMORY_MAX))),
    )
}
