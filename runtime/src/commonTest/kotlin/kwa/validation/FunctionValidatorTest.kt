package kwa.validation

import kwa.module.BlockType
import kwa.module.DataMode
import kwa.module.DataSegment
import kwa.module.ElementMode
import kwa.module.ElementSegment
import kwa.module.Export
import kwa.module.ExternalKind
import kwa.module.FunctionBody
import kwa.module.FunctionType
import kwa.module.Instruction
import kwa.module.Instruction.Block
import kwa.module.Instruction.Br
import kwa.module.Instruction.BrIf
import kwa.module.Instruction.BrTable
import kwa.module.Instruction.Call
import kwa.module.Instruction.CallIndirect
import kwa.module.Instruction.DataDrop
import kwa.module.Instruction.Drop
import kwa.module.Instruction.ElemDrop
import kwa.module.Instruction.Else
import kwa.module.Instruction.End
import kwa.module.Instruction.F32Const
import kwa.module.Instruction.F64Const
import kwa.module.Instruction.GlobalGet
import kwa.module.Instruction.GlobalSet
import kwa.module.Instruction.I64Const
import kwa.module.Instruction.If
import kwa.module.Instruction.Load
import kwa.module.Instruction.LocalGet
import kwa.module.Instruction.LocalSet
import kwa.module.Instruction.LocalTee
import kwa.module.Instruction.Loop
import kwa.module.Instruction.MemoryCopy
import kwa.module.Instruction.MemoryFill
import kwa.module.Instruction.MemoryGrow
import kwa.module.Instruction.MemoryInit
import kwa.module.Instruction.MemorySize
import kwa.module.Instruction.Nop
import kwa.module.Instruction.Numeric
import kwa.module.Instruction.RefFunc
import kwa.module.Instruction.RefIsNull
import kwa.module.Instruction.RefNull
import kwa.module.Instruction.Return
import kwa.module.Instruction.Select
import kwa.module.Instruction.SelectTyped
import kwa.module.Instruction.Store
import kwa.module.Instruction.TableCopy
import kwa.module.Instruction.TableFill
import kwa.module.Instruction.TableGet
import kwa.module.Instruction.TableGrow
import kwa.module.Instruction.TableInit
import kwa.module.Instruction.TableSet
import kwa.module.Instruction.TableSize
import kwa.module.Instruction.Unreachable
import kwa.module.LaneOp
import kwa.module.LoadOp
import kwa.module.LocalGroup
import kwa.module.NumericOp
import kwa.module.StoreOp
import kwa.module.VectorLoadOp
import kwa.module.VectorOp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val DEEP_NESTING = 100_000
private const val STACK_LIMIT = 1 shl 20

private val EMPTY = BlockType.Empty
private val I32_RESULT = BlockType.Value(I32)
private val I32_ADD = Numeric(NumericOp.I32Add)

class FunctionValidatorTest {
    private val results1 = listOf(I32)

    // Results and the operand stack

    @Test
    fun bodyMustLeaveExactlyTheResults() {
        assertValid(function())
        assertValid(function(i32(1), results = results1))
        assertValid(function(i32(1), I64Const(2), results = listOf(I32, I64)))
        assertInvalid(ValidationError.TypeMismatch, function(results = results1))
        assertInvalid(ValidationError.TypeMismatch, function(i32(1)))
        assertInvalid(ValidationError.TypeMismatch, function(I64Const(1), results = results1))
        assertInvalid(ValidationError.TypeMismatch, function(I64Const(2), i32(1), results = listOf(I32, I64)))
    }

    @Test
    fun numericOperatorsCheckTheirOperands() {
        assertValid(function(i32(1), i32(2), I32_ADD, results = results1))
        assertValid(
            function(F64Const(0), Numeric(NumericOp.I64TruncSatF64S), Numeric(NumericOp.I64Eqz), results = results1),
        )
        assertInvalid(ValidationError.TypeMismatch, function(i32(1), I64Const(2), I32_ADD, results = results1))
        assertInvalid(ValidationError.TypeMismatch, function(i32(1), I32_ADD, results = results1))
        assertInvalid(
            ValidationError.TypeMismatch,
            function(F32Const(0), Numeric(NumericOp.I32Eqz), results = results1),
        )
    }

    @Test
    fun dropNeedsAnOperand() {
        assertValid(function(i32(1), Drop))
        assertInvalid(ValidationError.TypeMismatch, function(Drop))
    }

    @Test
    fun failureSaysWhereItIs() {
        val failure = assertInvalid(ValidationError.TypeMismatch, function(Nop, Nop, Drop))
        assertTrue("function 0, instruction 2" in failure.message.orEmpty(), failure.message)
    }

    // Locals and globals

    @Test
    fun localsAreParametersThenDeclaredLocals() {
        val locals = listOf(LocalGroup(2u, I64), LocalGroup(1u, F32))
        assertValid(
            function(
                LocalGet(0u), LocalSet(0u), // the i32 parameter
                LocalGet(1u), LocalSet(2u), // both i64
                LocalGet(3u), LocalTee(3u), Drop, // f32
                parameters = listOf(I32),
                locals = locals,
            ),
        )
        assertInvalid(
            ValidationError.UnknownLocal,
            function(LocalGet(4u), Drop, parameters = listOf(I32), locals = locals),
        )
        assertInvalid(ValidationError.UnknownLocal, function(i32(0), LocalSet(0u)))
        assertInvalid(ValidationError.UnknownLocal, function(i32(0), LocalTee(0u), Drop))
        assertInvalid(
            ValidationError.TypeMismatch,
            function(i32(0), LocalSet(1u), parameters = listOf(I32), locals = locals),
        )
        assertInvalid(ValidationError.TypeMismatch, function(LocalGet(1u), results = results1, locals = locals))
        assertInvalid(ValidationError.TypeMismatch, function(I64Const(0), LocalTee(0u), Drop, parameters = listOf(I32)))
    }

    @Test
    fun hugeLocalGroupsAreNotExpanded() {
        val locals = listOf(LocalGroup(UInt.MAX_VALUE, I32), LocalGroup(1u, I64))
        assertValid(
            function(
                LocalGet(UInt.MAX_VALUE - 1u),
                LocalGet(UInt.MAX_VALUE),
                results = listOf(I32, I64),
                locals = locals,
            ),
        )
    }

    @Test
    fun globals() {
        val around = testModule(globals = listOf(global(I32, i32(0)), global(I64, I64Const(0), mutable = true)))
        assertValid(function(GlobalGet(0u), Drop, GlobalGet(1u), GlobalSet(1u), around = around))
        assertInvalid(ValidationError.UnknownGlobal, function(GlobalGet(2u), Drop, around = around))
        assertInvalid(ValidationError.UnknownGlobal, function(i32(0), GlobalSet(2u), around = around))
        assertInvalid(ValidationError.ImmutableGlobal, function(i32(0), GlobalSet(0u), around = around))
        assertInvalid(ValidationError.TypeMismatch, function(i32(0), GlobalSet(1u), around = around))
    }

    // Blocks

    @Test
    fun blocksProduceTheirResults() {
        assertValid(function(Block(EMPTY), End))
        assertValid(function(Block(I32_RESULT), i32(1), End, results = results1))
        assertValid(function(Loop(I32_RESULT), i32(1), End, results = results1))
        assertInvalid(ValidationError.TypeMismatch, function(Block(I32_RESULT), End, results = results1))
        assertInvalid(ValidationError.TypeMismatch, function(Block(EMPTY), i32(1), End))
        assertInvalid(ValidationError.TypeMismatch, function(Block(I32_RESULT), I64Const(1), End, results = results1))
        // A block cannot reach below its own operands.
        assertInvalid(ValidationError.TypeMismatch, function(i32(1), Block(EMPTY), Drop, End))
    }

    @Test
    fun blocksWithParameters() {
        // Type 1 is [i32 i32] -> [i32]; type 0 is the function's own.
        val around = testModule(types = listOf(FunctionType(listOf(I32, I32), listOf(I32))))
        val binary = BlockType.Function(1u)
        assertValid(function(i32(1), i32(2), Block(binary), I32_ADD, End, results = results1, around = around))
        assertValid(function(i32(1), i32(2), Loop(binary), I32_ADD, End, results = results1, around = around))
        assertInvalid(
            ValidationError.TypeMismatch,
            function(i32(1), Block(binary), I32_ADD, End, results = results1, around = around),
        )
        assertInvalid(ValidationError.UnknownType, function(Block(BlockType.Function(2u)), End, around = around))
    }

    @Test
    fun ifNeedsACondition() {
        assertValid(function(i32(1), If(EMPTY), Nop, End))
        assertValid(function(i32(1), If(EMPTY), Nop, Else, Nop, End))
        assertInvalid(ValidationError.TypeMismatch, function(If(EMPTY), End))
        assertInvalid(ValidationError.TypeMismatch, function(I64Const(1), If(EMPTY), End))
    }

    @Test
    fun ifWithoutElseCannotProduceWhatItDidNotTake() {
        assertValid(function(i32(1), If(I32_RESULT), i32(2), Else, i32(3), End, results = results1))
        assertInvalid(ValidationError.TypeMismatch, function(i32(1), If(I32_RESULT), i32(2), End, results = results1))
        assertInvalid(
            ValidationError.TypeMismatch,
            function(i32(1), If(I32_RESULT), i32(2), Else, End, results = results1),
        )
        assertInvalid(
            ValidationError.TypeMismatch,
            function(i32(1), If(I32_RESULT), i32(2), Else, I64Const(3), End, results = results1),
        )
        // [i32] -> [i32] passes its operand through when the condition is false.
        val around = testModule(types = listOf(FunctionType(listOf(I32), listOf(I32))))
        assertValid(function(i32(5), i32(1), If(BlockType.Function(1u)), End, results = results1, around = around))
    }

    // Branches

    @Test
    fun branchTargetsMustExist() {
        assertValid(function(Br(0u)))
        assertValid(function(Block(EMPTY), Br(1u), End))
        assertInvalid(ValidationError.UnknownLabel, function(Br(1u)))
        assertInvalid(ValidationError.UnknownLabel, function(Block(EMPTY), Br(2u), End))
        assertInvalid(ValidationError.UnknownLabel, function(i32(0), BrIf(1u)))
        assertInvalid(ValidationError.UnknownLabel, function(i32(0), BrTable(listOf(0u, 1u), 0u)))
        assertInvalid(ValidationError.UnknownLabel, function(i32(0), BrTable(listOf(0u), 1u)))
    }

    @Test
    fun branchCarriesTheLabelsOperands() {
        assertValid(function(Block(I32_RESULT), i32(1), Br(0u), End, results = results1))
        assertInvalid(ValidationError.TypeMismatch, function(Block(I32_RESULT), Br(0u), End, results = results1))
        assertInvalid(
            ValidationError.TypeMismatch,
            function(Block(I32_RESULT), I64Const(1), Br(0u), End, results = results1),
        )
        // Branching to a loop restarts it, so it takes the loop's parameters, not its results.
        assertValid(function(Loop(I32_RESULT), Br(0u), End, results = results1))
        val around = testModule(types = listOf(FunctionType(listOf(I32), NO_TYPES)))
        assertInvalid(
            ValidationError.TypeMismatch,
            function(i32(1), Loop(BlockType.Function(1u)), Drop, Br(0u), End, around = around),
        )
        assertValid(function(i32(1), Loop(BlockType.Function(1u)), Br(0u), End, around = around))
    }

    @Test
    fun codeAfterABranchIsUnreachable() {
        // The stack is polymorphic there: any operands may be assumed.
        assertValid(function(Br(0u), I32_ADD, Drop))
        assertValid(function(Unreachable, I32_ADD, results = results1))
        assertValid(function(Return, Drop, Drop))
        assertValid(function(Block(EMPTY), Br(0u), i32(1), I32_ADD, Drop, End))
        // Operands pushed after the branch are still checked.
        assertInvalid(ValidationError.TypeMismatch, function(Unreachable, I64Const(1), I32_ADD, Drop))
        assertInvalid(ValidationError.TypeMismatch, function(Unreachable, i32(1)))
        // Unreachability ends with the block.
        assertInvalid(ValidationError.TypeMismatch, function(Block(EMPTY), Br(0u), End, Drop))
    }

    @Test
    fun conditionalBranchKeepsItsOperands() {
        assertValid(function(Block(I32_RESULT), i32(1), i32(0), BrIf(0u), End, results = results1))
        assertInvalid(
            ValidationError.TypeMismatch,
            function(Block(I32_RESULT), i32(0), BrIf(0u), End, results = results1),
        )
        assertInvalid(
            ValidationError.TypeMismatch,
            function(Block(I32_RESULT), i32(1), BrIf(0u), i32(2), End, results = results1),
        )
        assertInvalid(ValidationError.TypeMismatch, function(Block(EMPTY), I64Const(0), BrIf(0u), End))
    }

    @Test
    fun branchTableTargetsAgree() {
        assertValid(function(Block(EMPTY), Block(EMPTY), i32(0), BrTable(listOf(0u, 1u), 2u), End, End))
        assertValid(function(Block(I32_RESULT), i32(1), i32(0), BrTable(listOf(0u), 1u), End, results = results1))
        // Label 0 takes an i32, label 1 (the function) takes nothing.
        assertInvalid(
            ValidationError.TypeMismatch,
            function(Block(I32_RESULT), i32(1), i32(0), BrTable(listOf(0u), 1u), End, Drop),
        )
        assertInvalid(
            ValidationError.TypeMismatch,
            function(Block(I32_RESULT), i32(1), i32(0), BrTable(listOf(1u), 0u), End, Drop),
        )
        // Same arity, different types.
        assertInvalid(
            ValidationError.TypeMismatch,
            function(
                Block(BlockType.Value(I64)),
                Block(I32_RESULT), i32(1), i32(0), BrTable(listOf(1u), 0u), End,
                Drop, I64Const(0), End,
                Drop,
            ),
        )
        assertInvalid(ValidationError.TypeMismatch, function(Block(EMPTY), I64Const(0), BrTable(emptyList(), 0u), End))
        // Only the index is on the stack, and each target wants an i32 besides it.
        val missingOperand =
            assertInvalid(
                ValidationError.TypeMismatch,
                function(Block(I32_RESULT), i32(0), BrTable(listOf(0u), 0u), End, results = results1),
            )
        assertEquals(
            "function 0, instruction 2: type mismatch: expected i32, but the operand is missing",
            missingOperand.message,
        )
        // Unreachable operands satisfy targets of different types, but not of different arity.
        assertValid(
            function(
                Block(BlockType.Value(I64)),
                Block(I32_RESULT), Unreachable, BrTable(listOf(1u), 0u), End,
                Drop, I64Const(0), End,
                Drop,
            ),
        )
        assertInvalid(
            ValidationError.TypeMismatch,
            function(Block(I32_RESULT), Unreachable, BrTable(listOf(0u), 1u), End, Drop),
        )
    }

    @Test
    fun returnTakesTheFunctionsResults() {
        assertValid(function(i32(1), Return, results = results1))
        assertValid(function(Block(EMPTY), i32(1), Return, End, i32(2), results = results1))
        assertInvalid(ValidationError.TypeMismatch, function(Return, results = results1))
        assertInvalid(ValidationError.TypeMismatch, function(I64Const(1), Return, results = results1))
    }

    // Calls

    @Test
    fun callsCheckArgumentsAndResults() {
        // Function 1 is [i32 i64] -> [f32]; function 0 is the one under test.
        val around =
            testModule(
                types = listOf(FunctionType(listOf(I32, I64), listOf(F32))),
                functions = listOf(1u),
                code = listOf(body(F32Const(0))),
            )
        assertValid(function(i32(1), I64Const(2), Call(1u), results = listOf(F32), around = around))
        assertValid(function(Call(0u), around = around))
        assertInvalid(ValidationError.UnknownFunction, function(Call(2u), around = around))
        assertInvalid(ValidationError.TypeMismatch, function(I64Const(2), i32(1), Call(1u), Drop, around = around))
        assertInvalid(
            ValidationError.TypeMismatch,
            function(i32(1), I64Const(2), Call(1u), results = results1, around = around),
        )
    }

    @Test
    fun indirectCallsNeedAFunctionTable() {
        val around = testModule(
            types = listOf(FunctionType(listOf(I64), listOf(F32))),
            tables = listOf(table(), table(ExternRef)),
        )
        val call = CallIndirect(type = 1u, table = 0u)
        assertValid(function(I64Const(1), i32(0), call, results = listOf(F32), around = around))
        assertInvalid(ValidationError.TypeMismatch, function(I64Const(1), call, Drop, around = around))
        assertInvalid(ValidationError.TypeMismatch, function(i32(0), i32(0), call, Drop, around = around))
        assertInvalid(
            ValidationError.UnknownTable,
            function(i32(0), CallIndirect(type = 0u, table = 2u), around = around),
        )
        assertInvalid(
            ValidationError.UnknownType,
            function(i32(0), CallIndirect(type = 2u, table = 0u), around = around),
        )
        assertInvalid(
            ValidationError.TypeMismatch,
            function(i32(0), CallIndirect(type = 0u, table = 1u), around = around),
        )
    }

    // Parametric and reference instructions

    @Test
    fun selectWithoutATypeIsForNumbers() {
        assertValid(function(i32(1), i32(2), i32(0), Select, results = results1))
        assertValid(function(F64Const(1), F64Const(2), i32(0), Select, results = listOf(F64)))
        assertInvalid(ValidationError.TypeMismatch, function(i32(1), I64Const(2), i32(0), Select, Drop))
        assertInvalid(ValidationError.TypeMismatch, function(i32(1), i32(2), I64Const(0), Select, Drop))
        assertInvalid(ValidationError.TypeMismatch, function(RefNull(FuncRef), RefNull(FuncRef), i32(0), Select, Drop))
        // With an unknown operand the result takes the type of the known one.
        assertValid(function(Unreachable, i32(1), i32(0), Select, results = results1))
        assertInvalid(
            ValidationError.TypeMismatch,
            function(Unreachable, i32(1), i32(0), Select, results = listOf(I64)),
        )
        assertValid(function(Unreachable, Select, results = listOf(I64)))
        assertInvalid(ValidationError.TypeMismatch, function(Unreachable, RefNull(FuncRef), i32(0), Select, Drop))
    }

    @Test
    fun selectWithATypeTakesExactlyOne() {
        assertValid(
            function(
                RefNull(FuncRef), RefNull(FuncRef), i32(0), SelectTyped(listOf(FuncRef)),
                results = listOf(FuncRef),
            ),
        )
        assertInvalid(ValidationError.TypeMismatch, function(i32(1), i32(2), i32(0), SelectTyped(listOf(I64)), Drop))
        assertInvalid(
            ValidationError.InvalidResultArity,
            function(i32(1), i32(2), i32(0), SelectTyped(emptyList()), Drop),
        )
        assertInvalid(
            ValidationError.InvalidResultArity,
            function(i32(1), i32(2), i32(0), SelectTyped(listOf(I32, I32)), Drop),
        )
    }

    @Test
    fun referenceInstructions() {
        assertValid(function(RefNull(ExternRef), RefIsNull, results = results1))
        assertValid(function(RefNull(FuncRef), RefIsNull, results = results1))
        assertInvalid(ValidationError.TypeMismatch, function(i32(0), RefIsNull, results = results1))
        assertInvalid(ValidationError.TypeMismatch, function(RefIsNull, results = results1))
        assertInvalid(ValidationError.InvalidStructure, function(RefNull(I32), Drop))
    }

    @Test
    fun functionReferencesMustBeDeclared() {
        val refFunc = arrayOf<Instruction>(RefFunc(0u), Drop)
        assertInvalid(ValidationError.UndeclaredFunctionReference, function(*refFunc))
        assertInvalid(ValidationError.UnknownFunction, function(RefFunc(1u), Drop))

        val items = listOf(const(RefFunc(0u)))
        val declarative = ElementSegment(FuncRef, ElementMode.Declarative, items)
        assertValid(function(*refFunc, around = testModule(elements = listOf(declarative))))
        assertValid(
            function(
                *refFunc,
                around = testModule(elements = listOf(ElementSegment(FuncRef, ElementMode.Passive, items))),
            ),
        )
        assertValid(function(*refFunc, around = testModule(exports = listOf(Export("f", ExternalKind.Function, 0u)))))
        assertValid(function(*refFunc, around = testModule(globals = listOf(global(FuncRef, RefFunc(0u))))))
        // Being the start function declares nothing.
        assertInvalid(ValidationError.UndeclaredFunctionReference, function(*refFunc, around = testModule(start = 0u)))
    }

    // Tables

    private val tables = testModule(tables = listOf(table(FuncRef), table(ExternRef), table(FuncRef)))

    @Test
    fun tableAccess() {
        assertValid(function(i32(0), TableGet(1u), results = listOf(ExternRef), around = tables))
        assertValid(function(i32(0), RefNull(ExternRef), TableSet(1u), around = tables))
        assertValid(function(TableSize(2u), results = results1, around = tables))
        assertValid(function(RefNull(FuncRef), i32(1), TableGrow(0u), results = results1, around = tables))
        assertValid(function(i32(0), RefNull(FuncRef), i32(1), TableFill(0u), around = tables))

        assertInvalid(ValidationError.UnknownTable, function(i32(0), TableGet(3u), Drop, around = tables))
        assertInvalid(ValidationError.UnknownTable, function(i32(0), RefNull(FuncRef), TableSet(3u), around = tables))
        assertInvalid(ValidationError.UnknownTable, function(TableSize(3u), Drop, around = tables))
        assertInvalid(
            ValidationError.UnknownTable,
            function(RefNull(FuncRef), i32(1), TableGrow(3u), Drop, around = tables),
        )
        assertInvalid(
            ValidationError.UnknownTable,
            function(i32(0), RefNull(FuncRef), i32(1), TableFill(3u), around = tables),
        )

        assertInvalid(
            ValidationError.TypeMismatch,
            function(i32(0), TableGet(1u), results = listOf(FuncRef), around = tables),
        )
        assertInvalid(ValidationError.TypeMismatch, function(i32(0), RefNull(FuncRef), TableSet(1u), around = tables))
        assertInvalid(
            ValidationError.TypeMismatch,
            function(i32(1), RefNull(FuncRef), TableGrow(0u), Drop, around = tables),
        )
        assertInvalid(
            ValidationError.TypeMismatch,
            function(i32(0), RefNull(ExternRef), i32(1), TableFill(0u), around = tables),
        )
    }

    @Test
    fun tableCopyNeedsTablesOfOneType() {
        val args = arrayOf(i32(0), i32(0), i32(1))
        assertValid(function(*args, TableCopy(destination = 0u, source = 2u), around = tables))
        assertInvalid(
            ValidationError.TypeMismatch,
            function(*args, TableCopy(destination = 0u, source = 1u), around = tables),
        )
        assertInvalid(
            ValidationError.UnknownTable,
            function(*args, TableCopy(destination = 3u, source = 0u), around = tables),
        )
        assertInvalid(
            ValidationError.UnknownTable,
            function(*args, TableCopy(destination = 0u, source = 3u), around = tables),
        )
        assertInvalid(ValidationError.TypeMismatch, function(i32(0), i32(0), TableCopy(0u, 0u), around = tables))
    }

    @Test
    fun tableInitNeedsASegmentOfTheTablesType() {
        val around =
            testModule(
                tables = listOf(table(FuncRef), table(ExternRef)),
                elements = listOf(ElementSegment(FuncRef, ElementMode.Passive, emptyList())),
            )
        val args = arrayOf(i32(0), i32(0), i32(1))
        assertValid(function(*args, TableInit(element = 0u, table = 0u), ElemDrop(0u), around = around))
        assertInvalid(
            ValidationError.TypeMismatch,
            function(*args, TableInit(element = 0u, table = 1u), around = around),
        )
        assertInvalid(
            ValidationError.UnknownElementSegment,
            function(*args, TableInit(element = 1u, table = 0u), around = around),
        )
        assertInvalid(
            ValidationError.UnknownTable,
            function(*args, TableInit(element = 0u, table = 2u), around = around),
        )
        assertInvalid(ValidationError.UnknownElementSegment, function(ElemDrop(1u), around = around))
    }

    // Memory

    private val withMemory = testModule(
        memories = listOf(memory()),
        data = listOf(DataSegment(DataMode.Passive, ByteArray(0))),
    )

    @Test
    fun loadsAndStores() {
        assertValid(function(i32(0), Load(LoadOp.I64Load16U, 1u, 0u), results = listOf(I64), around = withMemory))
        assertValid(function(i32(0), F32Const(0), Store(StoreOp.F32Store, 2u, UInt.MAX_VALUE), around = withMemory))
        assertInvalid(
            ValidationError.TypeMismatch,
            function(I64Const(0), Load(LoadOp.I32Load, 0u, 0u), Drop, around = withMemory),
        )
        assertInvalid(
            ValidationError.TypeMismatch,
            function(i32(0), Load(LoadOp.I32Load, 0u, 0u), results = listOf(I64), around = withMemory),
        )
        assertInvalid(
            ValidationError.TypeMismatch,
            function(i32(0), i32(0), Store(StoreOp.I64Store8, 0u, 0u), around = withMemory),
        )
        assertInvalid(
            ValidationError.TypeMismatch,
            function(F32Const(0), i32(0), Store(StoreOp.F32Store, 0u, 0u), around = withMemory),
        )
    }

    @Test
    fun alignmentIsAtMostTheAccessWidth() {
        fun load(
            op: LoadOp,
            align: UInt,
        ) = function(i32(0), Load(op, align, 0u), Drop, around = withMemory)

        assertValid(load(LoadOp.I32Load8U, 0u))
        assertValid(load(LoadOp.I32Load, 2u))
        assertValid(load(LoadOp.I64Load, 3u))
        assertInvalid(ValidationError.AlignmentTooLarge, load(LoadOp.I32Load8U, 1u))
        assertInvalid(ValidationError.AlignmentTooLarge, load(LoadOp.I32Load, 3u))
        assertInvalid(ValidationError.AlignmentTooLarge, load(LoadOp.I64Load, 4u))
        assertInvalid(ValidationError.AlignmentTooLarge, load(LoadOp.I64Load, 32u))
        assertInvalid(ValidationError.AlignmentTooLarge, load(LoadOp.I64Load, UInt.MAX_VALUE))
        assertInvalid(
            ValidationError.AlignmentTooLarge,
            function(i32(0), i32(0), Store(StoreOp.I32Store16, 2u, 0u), around = withMemory),
        )
    }

    @Test
    fun vectorInstructionsCheckOperandsLanesAndAlignment() {
        val withMemory = testModule(memories = listOf(memory()))
        val vector = Instruction.V128Const(0, 0)

        fun lane(lane: Int) = function(vector, Instruction.Lane(LaneOp.I16x8ExtractLaneU, lane), Drop)

        fun load(align: UInt) = function(i32(0), Instruction.VectorLoad(VectorLoadOp.V128Load, align, 0u), Drop, around = withMemory)
        assertValid(function(vector, vector, Instruction.Vector(VectorOp.I8x16Add), Drop))
        assertInvalid(ValidationError.TypeMismatch, function(vector, i32(0), Instruction.Vector(VectorOp.I8x16Add), Drop))
        assertInvalid(ValidationError.TypeMismatch, function(vector, vector, Instruction.Vector(VectorOp.I8x16Shl), Drop))
        assertValid(lane(7))
        assertInvalid(ValidationError.InvalidLaneIndex, lane(8))
        assertValid(function(vector, vector, Instruction.Shuffle(31, 0), Drop))
        assertInvalid(ValidationError.InvalidLaneIndex, function(vector, vector, Instruction.Shuffle(0, 32), Drop))
        assertValid(load(4u))
        assertInvalid(ValidationError.AlignmentTooLarge, load(5u))
        assertInvalid(ValidationError.UnknownMemory, function(i32(0), vector, Instruction.VectorStore(0u, 0u)))
    }

    @Test
    fun memoryInstructionsNeedAMemory() {
        assertValid(function(MemorySize, MemoryGrow, results = results1, around = withMemory))
        assertValid(
            function(i32(0), i32(0), i32(0), MemoryCopy, i32(0), i32(0), i32(0), MemoryFill, around = withMemory),
        )
        assertValid(function(i32(0), i32(0), i32(0), MemoryInit(0u), DataDrop(0u), around = withMemory))

        val noMemory = testModule(data = listOf(DataSegment(DataMode.Passive, ByteArray(0))))
        assertInvalid(ValidationError.UnknownMemory, function(MemorySize, Drop))
        assertInvalid(ValidationError.UnknownMemory, function(i32(0), MemoryGrow, Drop))
        assertInvalid(ValidationError.UnknownMemory, function(i32(0), Load(LoadOp.I32Load, 0u, 0u), Drop))
        assertInvalid(ValidationError.UnknownMemory, function(i32(0), i32(0), Store(StoreOp.I32Store, 0u, 0u)))
        assertInvalid(ValidationError.UnknownMemory, function(i32(0), i32(0), i32(0), MemoryCopy))
        assertInvalid(ValidationError.UnknownMemory, function(i32(0), i32(0), i32(0), MemoryFill))
        assertInvalid(
            ValidationError.UnknownMemory,
            function(i32(0), i32(0), i32(0), MemoryInit(0u), around = noMemory),
        )
        // Dropping a data segment does not touch memory.
        assertValid(function(DataDrop(0u), around = noMemory))

        assertInvalid(
            ValidationError.UnknownDataSegment,
            function(i32(0), i32(0), i32(0), MemoryInit(1u), around = withMemory),
        )
        assertInvalid(ValidationError.UnknownDataSegment, function(DataDrop(1u), around = withMemory))
        assertInvalid(ValidationError.TypeMismatch, function(i32(0), i32(0), MemoryFill, around = withMemory))
        assertInvalid(ValidationError.TypeMismatch, function(I64Const(0), MemoryGrow, Drop, around = withMemory))
    }

    // Structure and limits

    @Test
    fun blockStructureIsCheckedForModulesNotMadeByTheDecoder() {
        assertInvalid(ValidationError.InvalidStructure, function(End))
        assertInvalid(ValidationError.InvalidStructure, function(Block(EMPTY)))
        assertInvalid(ValidationError.InvalidStructure, function(Else))
        assertInvalid(ValidationError.InvalidStructure, function(Block(EMPTY), Else, End))
        assertInvalid(ValidationError.InvalidStructure, function(i32(0), If(EMPTY), Else, Else, End))
    }

    private fun singleFunction(instructions: List<Instruction>) =
        testModule(
            types = listOf(PROCEDURE),
            functions = listOf(0u),
            code = listOf(FunctionBody(emptyList(), instructions)),
        )

    @Test
    fun deepNestingIsValidatedWithoutRecursion() {
        assertValid(singleFunction(List<Instruction>(DEEP_NESTING) { Block(EMPTY) } + List(DEEP_NESTING) { End }))
    }

    @Test
    fun operandStackHasALimit() {
        val zero = i32(0)
        val atLimit = List(STACK_LIMIT) { zero } + Unreachable
        assertValid(singleFunction(atLimit))
        assertInvalid(ValidationError.ImplementationLimit, singleFunction(listOf(zero) + atLimit))
    }
}
