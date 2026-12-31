package kwa.validation

import kwa.module.ConstExpression
import kwa.module.DataSegment
import kwa.module.ElementSegment
import kwa.module.Export
import kwa.module.FunctionBody
import kwa.module.FunctionType
import kwa.module.Global
import kwa.module.GlobalType
import kwa.module.Import
import kwa.module.ImportDescriptor
import kwa.module.Instruction
import kwa.module.Limits
import kwa.module.LocalGroup
import kwa.module.MemoryType
import kwa.module.Module
import kwa.module.TableType
import kwa.module.TagType
import kwa.module.ValueType
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

// Validator tests build modules as objects: the rules under test are about the model, and the
// decoder has its own tests.

internal val I32 = ValueType.I32
internal val I64 = ValueType.I64
internal val F32 = ValueType.F32
internal val F64 = ValueType.F64
internal val FuncRef = ValueType.FuncRef
internal val ExternRef = ValueType.ExternRef
internal val ExnRef = ValueType.ExnRef

internal val NO_TYPES: List<ValueType> = emptyList()

/** `[] -> []`. */
internal val PROCEDURE = FunctionType(NO_TYPES, NO_TYPES)

internal fun testModule(
    types: List<FunctionType> = emptyList(),
    imports: List<Import> = emptyList(),
    functions: List<UInt> = emptyList(),
    tables: List<TableType> = emptyList(),
    memories: List<MemoryType> = emptyList(),
    globals: List<Global> = emptyList(),
    exports: List<Export> = emptyList(),
    start: UInt? = null,
    elements: List<ElementSegment> = emptyList(),
    code: List<FunctionBody> = emptyList(),
    data: List<DataSegment> = emptyList(),
    tags: List<TagType> = emptyList(),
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
        dataCount = data.size.toUInt(),
        code = code,
        data = data,
        customSections = emptyList(),
        tags = tags,
    )

internal fun const(vararg instructions: Instruction): ConstExpression = ConstExpression(instructions.toList())

internal fun i32(value: Int): Instruction = Instruction.I32Const(value)

internal fun body(vararg instructions: Instruction): FunctionBody = FunctionBody(emptyList(), instructions.toList())

internal fun table(
    type: ValueType = FuncRef,
    min: UInt = 1u,
    max: UInt? = null,
): TableType = TableType(type, Limits(min, max))

internal fun memory(
    min: UInt = 1u,
    max: UInt? = null,
): MemoryType = MemoryType(Limits(min, max))

internal fun global(
    type: ValueType,
    vararg init: Instruction,
    mutable: Boolean = false,
): Global = Global(GlobalType(type, mutable), const(*init))

internal fun importGlobal(
    type: ValueType,
    mutable: Boolean = false,
): Import = Import("env", "g", ImportDescriptor.Global(GlobalType(type, mutable)))

internal fun importFunction(typeIndex: UInt): Import = Import("env", "f", ImportDescriptor.Function(typeIndex))

/**
 * A module whose function 0 has the given signature, locals and instructions. [around] supplies
 * whatever else the instructions refer to; its own types follow the function's type, which is type 0.
 */
internal fun function(
    vararg instructions: Instruction,
    parameters: List<ValueType> = NO_TYPES,
    results: List<ValueType> = NO_TYPES,
    locals: List<LocalGroup> = emptyList(),
    around: Module = testModule(),
): Module =
    testModule(
        types = listOf(FunctionType(parameters, results)) + around.types,
        imports = around.imports,
        functions = listOf(0u) + around.functions,
        tables = around.tables,
        memories = around.memories,
        globals = around.globals,
        exports = around.exports,
        start = around.start,
        elements = around.elements,
        code = listOf(FunctionBody(locals, instructions.toList())) + around.code,
        data = around.data,
        tags = around.tags,
    )

internal fun assertValid(module: Module) = validateModule(module)

internal fun assertInvalid(
    expected: ValidationError,
    module: Module,
): ModuleValidationException {
    val failure = assertFailsWith<ModuleValidationException> { validateModule(module) }
    assertEquals(expected, failure.error, failure.message)
    return failure
}
