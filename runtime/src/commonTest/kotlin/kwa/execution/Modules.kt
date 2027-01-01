package kwa.execution

import kwa.module.Export
import kwa.module.ExternalKind
import kwa.module.Instruction
import kwa.module.LocalGroup
import kwa.module.Module
import kwa.module.NumericOp
import kwa.module.ValueType
import kwa.validation.NO_TYPES
import kwa.validation.function
import kwa.validation.testModule
import kwa.validation.validateModule
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

// Execution tests build modules as objects with the validator's test helpers, validate them, and
// run them. Every module goes through the validator first, as the CLI does.

internal const val MAIN = "main"

internal fun Module.copy(
    exports: List<Export> = this.exports,
    start: UInt? = this.start,
): Module =
    Module(
        types = types,
        imports = imports,
        functions = functions,
        tables = tables,
        memories = memories,
        globals = globals,
        exports = exports,
        start = start,
        elements = elements,
        dataCount = dataCount,
        code = code,
        data = data,
        customSections = customSections,
        tags = tags,
    )

/** Function 0 of [module] (the first defined one, after the imports) exported as [MAIN]. */
internal fun exportMain(module: Module): Module =
    module.copy(
        exports =
            module.exports +
                Export(
                    MAIN,
                    ExternalKind.Function,
                    module.imports
                        .count {
                            it.descriptor is kwa.module.ImportDescriptor.Function
                        }.toUInt(),
                ),
    )

/** A module whose exported [MAIN] has the given signature and body. */
internal fun mainFunction(
    vararg instructions: Instruction,
    parameters: List<ValueType> = NO_TYPES,
    results: List<ValueType> = NO_TYPES,
    locals: List<LocalGroup> = emptyList(),
    around: Module = testModule(),
): Module =
    exportMain(function(*instructions, parameters = parameters, results = results, locals = locals, around = around))

internal fun instantiateValid(
    module: Module,
    store: Store = Store(),
    imports: ImportResolver = ImportResolver.NONE,
): ModuleInstance {
    validateModule(module)
    return store.instantiate(module, imports)
}

internal fun run(
    module: Module,
    vararg arguments: Value,
): List<Value> = instantiateValid(module).invoke(MAIN, arguments.toList())

internal fun assertTrap(
    expected: TrapKind,
    block: () -> Unit,
): Trap {
    val trap = assertFailsWith<Trap> { block() }
    assertEquals(expected, trap.kind, trap.message)
    return trap
}

internal fun i32(value: Int): Value = Value.I32(value)

internal fun i64(value: Long): Value = Value.I64(value)

internal fun numeric(op: NumericOp): Instruction = Instruction.Numeric(op)
