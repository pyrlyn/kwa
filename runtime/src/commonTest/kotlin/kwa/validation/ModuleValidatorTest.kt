package kwa.validation

import kwa.module.DataMode
import kwa.module.DataSegment
import kwa.module.ElementMode
import kwa.module.ElementSegment
import kwa.module.Export
import kwa.module.ExternalKind
import kwa.module.FunctionType
import kwa.module.Import
import kwa.module.ImportDescriptor
import kwa.module.Instruction
import kwa.module.NumericOp
import kwa.module.TagType
import kwa.module.ValueType
import kotlin.test.Test
import kotlin.test.assertTrue

private const val MAX_PAGES = 65536u
private const val MAX_ARITY = 1000

class ModuleValidatorTest {
    @Test
    fun emptyModuleIsValid() {
        assertValid(testModule())
    }

    // Functions

    @Test
    fun functionTypeIndexMustExist() {
        assertInvalid(
            ValidationError.UnknownType,
            testModule(types = listOf(PROCEDURE), functions = listOf(1u), code = listOf(body())),
        )
        assertInvalid(ValidationError.UnknownType, testModule(imports = listOf(importFunction(0u))))
        assertValid(testModule(types = listOf(PROCEDURE), imports = listOf(importFunction(0u))))
    }

    @Test
    fun everyFunctionNeedsABody() {
        assertInvalid(ValidationError.InvalidStructure, testModule(types = listOf(PROCEDURE), functions = listOf(0u)))
        assertInvalid(ValidationError.InvalidStructure, testModule(types = listOf(PROCEDURE), code = listOf(body())))
    }

    @Test
    fun functionTypesHaveAnArityLimit() {
        val atLimit = List(MAX_ARITY) { I32 }
        assertValid(testModule(types = listOf(FunctionType(atLimit, atLimit))))
        assertInvalid(
            ValidationError.ImplementationLimit,
            testModule(types = listOf(FunctionType(atLimit + I32, NO_TYPES))),
        )
        assertInvalid(
            ValidationError.ImplementationLimit,
            testModule(types = listOf(FunctionType(NO_TYPES, atLimit + I32))),
        )
    }

    // Tables and memories

    @Test
    fun tableLimits() {
        assertValid(
            testModule(tables = listOf(table(min = 0u), table(min = 2u, max = 2u), table(min = UInt.MAX_VALUE))),
        )
        assertInvalid(ValidationError.InvalidLimits, testModule(tables = listOf(table(min = 2u, max = 1u))))
        val imported = Import("env", "t", ImportDescriptor.Table(table(min = 2u, max = 1u)))
        assertInvalid(ValidationError.InvalidLimits, testModule(imports = listOf(imported)))
    }

    @Test
    fun tableElementsAreReferences() {
        assertValid(testModule(tables = listOf(table(ExternRef))))
        assertInvalid(ValidationError.InvalidStructure, testModule(tables = listOf(table(I32))))
    }

    @Test
    fun memoryLimits() {
        assertValid(testModule(memories = listOf(memory(min = 0u))))
        assertValid(testModule(memories = listOf(memory(min = MAX_PAGES, max = MAX_PAGES))))
        assertInvalid(ValidationError.MemoryTooLarge, testModule(memories = listOf(memory(min = MAX_PAGES + 1u))))
        assertInvalid(
            ValidationError.MemoryTooLarge,
            testModule(memories = listOf(memory(min = 0u, max = MAX_PAGES + 1u))),
        )
        assertInvalid(ValidationError.InvalidLimits, testModule(memories = listOf(memory(min = 2u, max = 1u))))
        val imported = Import("env", "m", ImportDescriptor.Memory(memory(min = MAX_PAGES + 1u)))
        assertInvalid(ValidationError.MemoryTooLarge, testModule(imports = listOf(imported)))
    }

    @Test
    fun atMostOneMemory() {
        assertInvalid(ValidationError.MultipleMemories, testModule(memories = listOf(memory(), memory())))
        val imported = Import("env", "m", ImportDescriptor.Memory(memory()))
        assertValid(testModule(imports = listOf(imported)))
        assertInvalid(
            ValidationError.MultipleMemories,
            testModule(imports = listOf(imported), memories = listOf(memory())),
        )
    }

    // Globals and constant expressions

    @Test
    fun globalInitializersOfEveryType() {
        assertValid(
            testModule(
                types = listOf(PROCEDURE),
                functions = listOf(0u),
                code = listOf(body()),
                imports = listOf(importGlobal(I64)),
                globals =
                    listOf(
                        global(I32, i32(1), mutable = true),
                        global(I64, Instruction.I64Const(2)),
                        global(F32, Instruction.F32Const(0)),
                        global(F64, Instruction.F64Const(0)),
                        global(I64, Instruction.GlobalGet(0u)),
                        global(FuncRef, Instruction.RefNull(FuncRef)),
                        global(ExternRef, Instruction.RefNull(ExternRef)),
                        global(FuncRef, Instruction.RefFunc(0u)),
                    ),
            ),
        )
    }

    @Test
    fun globalInitializerMustHaveTheGlobalsType() {
        assertInvalid(ValidationError.TypeMismatch, testModule(globals = listOf(global(I32, Instruction.I64Const(1)))))
        assertInvalid(ValidationError.TypeMismatch, testModule(globals = listOf(global(I32))))
        assertInvalid(ValidationError.TypeMismatch, testModule(globals = listOf(global(I32, i32(1), i32(2)))))
        assertInvalid(
            ValidationError.TypeMismatch,
            testModule(globals = listOf(global(FuncRef, Instruction.RefNull(ExternRef)))),
        )
        assertInvalid(
            ValidationError.TypeMismatch,
            testModule(imports = listOf(importGlobal(I64)), globals = listOf(global(I32, Instruction.GlobalGet(0u)))),
        )
    }

    @Test
    fun globalInitializerMustBeConstant() {
        val sum = global(I32, i32(1), i32(2), Instruction.Numeric(NumericOp.I32Add))
        assertInvalid(ValidationError.ConstantExpressionRequired, testModule(globals = listOf(sum)))
        assertInvalid(
            ValidationError.ConstantExpressionRequired,
            testModule(globals = listOf(global(I32, i32(1), Instruction.Nop))),
        )
        // A mutable global may change before it is read.
        assertInvalid(
            ValidationError.ConstantExpressionRequired,
            testModule(
                imports = listOf(importGlobal(I32, mutable = true)),
                globals = listOf(global(I32, Instruction.GlobalGet(0u))),
            ),
        )
    }

    @Test
    fun globalInitializerSeesImportedGlobalsOnly() {
        assertInvalid(
            ValidationError.UnknownGlobal,
            testModule(globals = listOf(global(I32, i32(1)), global(I32, Instruction.GlobalGet(0u)))),
        )
        assertInvalid(
            ValidationError.UnknownGlobal,
            testModule(globals = listOf(global(I32, Instruction.GlobalGet(0u)))),
        )
        assertInvalid(
            ValidationError.UnknownFunction,
            testModule(globals = listOf(global(FuncRef, Instruction.RefFunc(0u)))),
        )
    }

    // Exports and the start function

    @Test
    fun exportsMustPointAtSomething() {
        fun exporting(
            kind: ExternalKind,
            index: UInt,
        ) = testModule(
            types = listOf(PROCEDURE),
            functions = listOf(0u),
            code = listOf(body()),
            tables = listOf(table()),
            memories = listOf(memory()),
            globals = listOf(global(I32, i32(0))),
            tags = listOf(TagType(0u)),
            exports = listOf(Export("x", kind, index)),
        )

        ExternalKind.entries.forEach { assertValid(exporting(it, 0u)) }
        assertInvalid(ValidationError.UnknownFunction, exporting(ExternalKind.Function, 1u))
        assertInvalid(ValidationError.UnknownTable, exporting(ExternalKind.Table, 1u))
        assertInvalid(ValidationError.UnknownMemory, exporting(ExternalKind.Memory, 1u))
        assertInvalid(ValidationError.UnknownGlobal, exporting(ExternalKind.Global, 1u))
        assertInvalid(ValidationError.UnknownTag, exporting(ExternalKind.Tag, 1u))
    }

    @Test
    fun exportNamesAreUnique() {
        val twice =
            listOf(
                Export("same", ExternalKind.Memory, 0u),
                Export("other", ExternalKind.Memory, 0u),
                Export("same", ExternalKind.Global, 0u),
            )
        assertInvalid(
            ValidationError.DuplicateExportName,
            testModule(memories = listOf(memory()), globals = listOf(global(I32, i32(0))), exports = twice),
        )
        // The same item under two names is fine.
        assertValid(testModule(memories = listOf(memory()), exports = twice.take(2)))
    }

    @Test
    fun startFunctionTakesAndReturnsNothing() {
        fun starting(
            type: FunctionType,
            start: UInt,
        ) = testModule(
            types = listOf(type),
            functions = listOf(0u),
            code = listOf(body(Instruction.Unreachable)),
            start = start,
        )

        assertValid(starting(PROCEDURE, 0u))
        assertInvalid(ValidationError.UnknownFunction, starting(PROCEDURE, 1u))
        assertInvalid(ValidationError.InvalidStartFunction, starting(FunctionType(listOf(I32), NO_TYPES), 0u))
        assertInvalid(ValidationError.InvalidStartFunction, starting(FunctionType(NO_TYPES, listOf(I32)), 0u))
    }

    // Segments

    private fun withElement(
        segment: ElementSegment,
        tableType: ValueType? = FuncRef,
    ) = testModule(
        types = listOf(PROCEDURE),
        functions = listOf(0u),
        code = listOf(body()),
        tables = listOfNotNull(tableType?.let { table(it) }),
        elements = listOf(segment),
    )

    private val funcItems = listOf(const(Instruction.RefFunc(0u)), const(Instruction.RefNull(FuncRef)))

    @Test
    fun elementSegmentsOfEveryMode() {
        assertValid(withElement(ElementSegment(FuncRef, ElementMode.Active(0u, const(i32(0))), funcItems)))
        assertValid(withElement(ElementSegment(FuncRef, ElementMode.Passive, funcItems)))
        assertValid(withElement(ElementSegment(FuncRef, ElementMode.Declarative, funcItems)))
        // A passive segment needs no table.
        assertValid(withElement(ElementSegment(ExternRef, ElementMode.Passive, emptyList()), tableType = null))
    }

    @Test
    fun activeElementSegmentNeedsAMatchingTable() {
        val active = ElementMode.Active(0u, const(i32(0)))
        assertInvalid(
            ValidationError.UnknownTable,
            withElement(ElementSegment(FuncRef, active, funcItems), tableType = null),
        )
        assertInvalid(
            ValidationError.UnknownTable,
            withElement(ElementSegment(FuncRef, ElementMode.Active(1u, const(i32(0))), funcItems)),
        )
        assertInvalid(
            ValidationError.TypeMismatch,
            withElement(ElementSegment(FuncRef, active, funcItems), tableType = ExternRef),
        )
    }

    @Test
    fun elementOffsetIsAConstantI32() {
        fun at(vararg offset: Instruction) = withElement(
            ElementSegment(FuncRef, ElementMode.Active(0u, const(*offset)), funcItems),
        )

        assertInvalid(ValidationError.TypeMismatch, at(Instruction.I64Const(0)))
        assertInvalid(ValidationError.TypeMismatch, at())
        assertInvalid(ValidationError.ConstantExpressionRequired, at(i32(0), Instruction.Drop, i32(0)))
    }

    @Test
    fun elementItemsHaveTheSegmentsType() {
        val externNull = listOf(const(Instruction.RefNull(ExternRef)))
        assertInvalid(
            ValidationError.TypeMismatch,
            withElement(ElementSegment(FuncRef, ElementMode.Passive, externNull)),
        )
        assertInvalid(
            ValidationError.TypeMismatch,
            withElement(ElementSegment(ExternRef, ElementMode.Passive, funcItems), tableType = ExternRef),
        )
        assertInvalid(
            ValidationError.UnknownFunction,
            withElement(ElementSegment(FuncRef, ElementMode.Passive, listOf(const(Instruction.RefFunc(1u))))),
        )
        assertInvalid(
            ValidationError.ConstantExpressionRequired,
            withElement(
                ElementSegment(
                    FuncRef,
                    ElementMode.Passive,
                    listOf(const(Instruction.RefNull(FuncRef), Instruction.Nop)),
                ),
            ),
        )
        assertInvalid(
            ValidationError.InvalidStructure,
            withElement(ElementSegment(I32, ElementMode.Passive, emptyList())),
        )
    }

    @Test
    fun dataSegments() {
        val bytes = byteArrayOf(1, 2)
        val active = DataSegment(DataMode.Active(0u, const(i32(0))), bytes)
        assertValid(
            testModule(memories = listOf(memory()), data = listOf(active, DataSegment(DataMode.Passive, bytes))),
        )
        // A passive segment needs no memory.
        assertValid(testModule(data = listOf(DataSegment(DataMode.Passive, bytes))))

        assertInvalid(ValidationError.UnknownMemory, testModule(data = listOf(active)))
        assertInvalid(
            ValidationError.UnknownMemory,
            testModule(
                memories = listOf(memory()),
                data = listOf(DataSegment(DataMode.Active(1u, const(i32(0))), bytes)),
            ),
        )
        assertInvalid(
            ValidationError.TypeMismatch,
            testModule(
                memories = listOf(memory()),
                data = listOf(DataSegment(DataMode.Active(0u, const(Instruction.I64Const(0))), bytes)),
            ),
        )
        assertInvalid(
            ValidationError.ConstantExpressionRequired,
            testModule(
                memories = listOf(memory()),
                data = listOf(DataSegment(DataMode.Active(0u, const(Instruction.MemorySize)), bytes)),
            ),
        )
    }

    @Test
    fun failureSaysWhereItIs() {
        val failure = assertInvalid(
            ValidationError.TypeMismatch,
            testModule(globals = listOf(global(I32, i32(0)), global(I32))),
        )
        assertTrue("global 1" in failure.message.orEmpty(), failure.message)
    }
}
