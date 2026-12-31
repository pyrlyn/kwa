package kwa.execution

import kwa.module.BlockType
import kwa.module.CatchClause
import kwa.module.FunctionType
import kwa.module.Instruction
import kwa.module.Instruction.Block
import kwa.module.Instruction.Br
import kwa.module.Instruction.BrIf
import kwa.module.Instruction.BrTable
import kwa.module.Instruction.Call
import kwa.module.Instruction.Drop
import kwa.module.Instruction.Else
import kwa.module.Instruction.End
import kwa.module.Instruction.I32Const
import kwa.module.Instruction.I64Const
import kwa.module.Instruction.If
import kwa.module.Instruction.Load
import kwa.module.Instruction.LocalGet
import kwa.module.Instruction.LocalSet
import kwa.module.Instruction.LocalTee
import kwa.module.Instruction.Loop
import kwa.module.Instruction.Return
import kwa.module.Instruction.Select
import kwa.module.Instruction.Store
import kwa.module.Instruction.Unreachable
import kwa.module.LoadOp
import kwa.module.LocalGroup
import kwa.module.Module
import kwa.module.NumericOp
import kwa.module.StoreOp
import kwa.module.TagType
import kwa.module.ValueType
import kwa.validation.I32
import kwa.validation.I64
import kwa.validation.body
import kwa.validation.memory
import kwa.validation.testModule
import kwa.validation.validateModule
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val I32_ADD = numeric(NumericOp.I32Add)
private val I32_SUB = numeric(NumericOp.I32Sub)
private val I32_MUL = numeric(NumericOp.I32Mul)
private val I64_ADD = numeric(NumericOp.I64Add)
private val I64_SUB = numeric(NumericOp.I64Sub)
private val I32_RESULT = BlockType.Value(I32)
private val ONE_I32 = listOf(I32)
private val TWO_I32 = listOf(I32, I32)
private val ONE_I32_LOCAL = listOf(LocalGroup(1u, I32))

/** Type 1 of the modules below that need a multi-value block type. */
private val BLOCK_TYPE = BlockType.Function(1u)

private const val LARGE_I64 = 1L shl 40
private const val EXTRA_CONSTANTS = 6
private const val CONSTANT_BASE = 1000

private val I32_SAMPLES =
    listOf(1 to 2, 2 to 1, 2 to 2, -1 to 1, 1 to -1, Int.MIN_VALUE to Int.MAX_VALUE, Int.MAX_VALUE to Int.MIN_VALUE)
private val I64_SAMPLES =
    listOf(
        1L to 2L,
        2L to 1L,
        2L to 2L,
        -1L to 1L,
        1L to -1L,
        Long.MIN_VALUE to Long.MAX_VALUE,
        (1L shl 32) to 0L,
    )

/** Validates [module] and compiles its function 0. */
private fun compiled(module: Module): CompiledFunction {
    validateModule(module)
    return compileFunction(module, module.types[0], module.code[0])
}

private fun code(module: Module): List<String> = disassemble(compiled(module))

/** The instruction names of [module]'s function 0, in order. */
private fun names(module: Module): List<String> = code(module).map { it.substringAfter(": ").substringBefore(' ') }

/** Whether [op] holds for [a] and [b], by the stack interpreter's numeric operators. */
private fun expected(
    op: NumericOp,
    a: Long,
    b: Long,
): Int = binary(op, a, b).toInt()

private fun integerComparisons(): List<NumericOp> = NumericOp.entries.filter { comparisonOf(it) >= 0 }

class RegisterCodeTest {
    @Test
    fun operandsAreReadStraightFromLocals() {
        val module = mainFunction(LocalGet(0u), LocalGet(1u), I32_ADD, parameters = TWO_I32, results = ONE_I32)
        assertEquals(listOf("0: i32.add 2 0 1", "4: return_one 2"), code(module))
        assertEquals(listOf(i32(5)), run(module, i32(2), i32(3)))
    }

    @Test
    fun localSetIsFusedIntoTheInstructionBefore() {
        val module =
            mainFunction(
                LocalGet(0u),
                LocalGet(1u),
                I32_MUL,
                LocalSet(2u),
                LocalGet(2u),
                parameters = TWO_I32,
                results = ONE_I32,
                locals = ONE_I32_LOCAL,
            )
        assertEquals(listOf("0: i32.mul 2 0 1", "4: return_one 2"), code(module))
        assertEquals(listOf(i32(6)), run(module, i32(2), i32(3)))
    }

    @Test
    fun localTeeIsFusedAndTheLocalIsReadBack() {
        // (local 1 = local 0 + 1) + local 1; the constant 1 lives in register 2.
        val module =
            mainFunction(
                LocalGet(0u),
                I32Const(1),
                I32_ADD,
                LocalTee(1u),
                LocalGet(1u),
                I32_ADD,
                parameters = ONE_I32,
                results = ONE_I32,
                locals = ONE_I32_LOCAL,
            )
        assertEquals(listOf("0: i32.add_imm 1 0 1", "4: i32.add 3 1 1", "8: return_one 3"), code(module))
        assertEquals(listOf(i32(10)), run(module, i32(4)))
    }

    @Test
    fun aValueStillReadFromALocalIsSavedBeforeTheLocalChanges() {
        // old local 0 + (local 0 = 5)
        val module =
            mainFunction(
                LocalGet(0u),
                I32Const(5),
                LocalSet(0u),
                LocalGet(0u),
                I32_ADD,
                parameters = ONE_I32,
                results = ONE_I32,
            )
        assertEquals(listOf("0: move 2 0", "3: move 0 1", "6: i32.add 2 2 0", "10: return_one 2"), code(module))
        assertEquals(listOf(i32(8)), run(module, i32(3)))
    }

    @Test
    fun localSetIsNotFusedWhileTheLocalIsStillOnTheStack() {
        // old local 0 - (local 0 = local 0 + 1)
        val module =
            mainFunction(
                LocalGet(0u),
                LocalGet(0u),
                I32Const(1),
                I32_ADD,
                LocalSet(0u),
                LocalGet(0u),
                I32_SUB,
                parameters = ONE_I32,
                results = ONE_I32,
            )
        assertEquals(
            listOf("0: i32.add_imm 3 0 1", "4: move 2 0", "7: move 0 3", "10: i32.sub 2 2 0", "14: return_one 2"),
            code(module),
        )
        assertEquals(listOf(i32(-1)), run(module, i32(10)))
    }

    @Test
    fun constantsLiveInRegistersInitializedOnEntry() {
        val module = mainFunction(LocalGet(0u), I64Const(LARGE_I64), I64_ADD, parameters = listOf(I64), results = listOf(I64))
        val function = compiled(module)
        assertEquals(listOf("0: i64.add 2 0 1", "4: return_one 2"), disassemble(function))
        assertEquals(listOf(LARGE_I64), function.frameInit.toList())
        assertEquals(listOf(i64(LARGE_I64 + 1)), run(module, i64(1)))
    }

    @Test
    fun addingOrSubtractingASmallConstantUsesAnImmediate() {
        val subtract = mainFunction(LocalGet(0u), I32Const(3), I32_SUB, parameters = ONE_I32, results = ONE_I32)
        assertEquals(listOf("0: i32.add_imm 2 0 -3", "4: return_one 2"), code(subtract))
        assertEquals(listOf(i32(2)), run(subtract, i32(5)))

        // Subtracting the smallest i32 adds it: both wrap the same way.
        val subtractMin = mainFunction(LocalGet(0u), I32Const(Int.MIN_VALUE), I32_SUB, parameters = ONE_I32, results = ONE_I32)
        assertEquals(listOf(i32(5 - Int.MIN_VALUE)), run(subtractMin, i32(5)))

        val i64 = listOf(I64)
        val add64 = mainFunction(LocalGet(0u), I64Const(-7), I64_ADD, parameters = i64, results = i64)
        assertEquals("i64.add_imm", names(add64).first())
        assertEquals(listOf(i64(Long.MAX_VALUE - 7)), run(add64, i64(Long.MAX_VALUE)))

        // Constants that do not fit 32 bits once negated stay in registers.
        for (constant in listOf(Long.MIN_VALUE, LARGE_I64)) {
            val sub64 = mainFunction(LocalGet(0u), I64Const(constant), I64_SUB, parameters = i64, results = i64)
            assertEquals("i64.sub", names(sub64).first())
            assertEquals(listOf(i64(1L - constant)), run(sub64, i64(1)))
        }
    }

    @Test
    fun constantsBeyondTheRegisterLimitComeFromThePool() {
        val count = MAX_CONSTANT_REGISTERS + EXTRA_CONSTANTS
        val instructions = ArrayList<Instruction>()
        instructions += I32Const(CONSTANT_BASE)
        for (index in 1 until count) {
            instructions += I32Const(CONSTANT_BASE + index)
            instructions += I32_ADD
        }
        val module = mainFunction(*instructions.toTypedArray(), results = ONE_I32)
        val function = compiled(module)
        assertEquals(MAX_CONSTANT_REGISTERS, function.frameInit.size)
        assertEquals(EXTRA_CONSTANTS, function.constants.size)
        assertEquals(EXTRA_CONSTANTS, disassemble(function).count { "const" in it })
        assertEquals(listOf(i32((0 until count).sumOf { CONSTANT_BASE + it })), run(module))
    }

    @Test
    fun everyIntegerComparisonFusesWithIf() {
        for (op in integerComparisons()) {
            val type = op.operand
            val module =
                mainFunction(
                    LocalGet(0u),
                    LocalGet(1u),
                    numeric(op),
                    If(I32_RESULT),
                    I32Const(1),
                    Else,
                    I32Const(0),
                    End,
                    parameters = listOf(type, type),
                    results = ONE_I32,
                )
            // `if` skips to `else` on the negated comparison.
            val negated = NEGATED_COMPARISON[comparisonOf(op)]
            val prefix = if (type == ValueType.I64) "br_i64_" else "br_i32_"
            assertEquals(prefix + opcodeName(OP_I32_COMPARE + negated).substringAfter('.'), names(module).first(), op.mnemonic)
            assertComparison(module, op)
        }
    }

    @Test
    fun everyIntegerComparisonFusesWithBrIf() {
        for (op in integerComparisons()) {
            val type = op.operand
            // block { br_if 0 (a op b) with nothing to carry; return 0 }; 1
            val module =
                mainFunction(
                    Block(BlockType.Empty),
                    LocalGet(0u),
                    LocalGet(1u),
                    numeric(op),
                    BrIf(0u),
                    I32Const(0),
                    Return,
                    End,
                    I32Const(1),
                    parameters = listOf(type, type),
                    results = ONE_I32,
                )
            assertEquals(opcodeName(OP_BR_I32_COMPARE + comparisonOf(op)).replace("i32", type.toString().lowercase()), names(module).first())
            assertComparison(module, op)
        }
    }

    @Test
    fun aBrIfThatCarriesAValueBranchesAroundItsMoves() {
        for (op in integerComparisons()) {
            val type = op.operand
            // block (result i32) { 1; br_if 0 (a op b); drop; 0 }
            val module =
                mainFunction(
                    Block(I32_RESULT),
                    I32Const(1),
                    LocalGet(0u),
                    LocalGet(1u),
                    numeric(op),
                    BrIf(0u),
                    Drop,
                    I32Const(0),
                    End,
                    parameters = listOf(type, type),
                    results = ONE_I32,
                )
            assertTrue(names(module).contains("move"), op.mnemonic)
            assertComparison(module, op)
        }
    }

    private fun assertComparison(
        module: Module,
        op: NumericOp,
    ) {
        if (op.operand == ValueType.I64) {
            for ((a, b) in I64_SAMPLES) assertEquals(listOf(i32(expected(op, a, b))), run(module, i64(a), i64(b)), "${op.mnemonic} $a $b")
        } else {
            for ((a, b) in I32_SAMPLES) {
                assertEquals(listOf(i32(expected(op, a.toLong(), b.toLong()))), run(module, i32(a), i32(b)), "${op.mnemonic} $a $b")
            }
        }
    }

    @Test
    fun eqzFusesWithBranches() {
        val i32Module =
            mainFunction(LocalGet(0u), numeric(NumericOp.I32Eqz), If(I32_RESULT), I32Const(1), Else, I32Const(0), End, parameters = ONE_I32, results = ONE_I32)
        assertEquals("br_nez", names(i32Module).first())
        for (value in listOf(0, 1, -1, Int.MIN_VALUE)) assertEquals(listOf(i32(if (value == 0) 1 else 0)), run(i32Module, i32(value)))

        val i64Module =
            mainFunction(
                Block(BlockType.Empty),
                LocalGet(0u),
                numeric(NumericOp.I64Eqz),
                BrIf(0u),
                I32Const(0),
                Return,
                End,
                I32Const(1),
                parameters = listOf(I64),
                results = ONE_I32,
            )
        assertEquals("br_i64_eqz", names(i64Module).first())
        // A value whose low 32 bits are zero is not zero.
        for (value in listOf(0L, 1L, -1L, 1L shl 32)) assertEquals(listOf(i32(if (value == 0L) 1 else 0)), run(i64Module, i64(value)))
    }

    @Test
    fun theCountingLoopIsFourInstructionsPerIteration() {
        // The benchmark loop of docs/execution.md: while (n != 0) { sum += n; n -= 1 }
        val module =
            mainFunction(
                Block(BlockType.Empty),
                Loop(BlockType.Empty),
                LocalGet(0u),
                numeric(NumericOp.I32Eqz),
                BrIf(1u),
                LocalGet(1u),
                LocalGet(0u),
                I32_ADD,
                LocalSet(1u),
                LocalGet(0u),
                I32Const(1),
                I32_SUB,
                LocalSet(0u),
                Br(0u),
                End,
                End,
                LocalGet(1u),
                parameters = ONE_I32,
                results = ONE_I32,
                locals = ONE_I32_LOCAL,
            )
        assertEquals(
            listOf("0: br_eqz 0 13", "3: i32.add 1 1 0", "7: i32.add_imm 0 0 -1", "11: br 0", "13: return_one 1"),
            code(module),
        )
        assertEquals(listOf(i32(55)), run(module, i32(10)))
    }

    @Test
    fun aBranchCarriesSeveralValuesToTheBlockSlots() {
        // block (result i32 i32) { 1; a; b; br 0 } then subtract: the 1 is dropped by the branch.
        val module =
            mainFunction(
                Block(BLOCK_TYPE),
                I32Const(1),
                LocalGet(0u),
                LocalGet(1u),
                Br(0u),
                End,
                I32_SUB,
                parameters = TWO_I32,
                results = ONE_I32,
                around = testModule(types = listOf(FunctionType(emptyList(), TWO_I32))),
            )
        assertEquals(listOf(i32(4)), run(module, i32(7), i32(3)))
    }

    @Test
    fun loopParametersAreCarriedByTheBackEdge() {
        // n; loop (param i32) (result i32) { count += 1; n - 1; tee t; br_if 0 (t) }; + count
        val module =
            mainFunction(
                LocalGet(0u),
                Loop(BLOCK_TYPE),
                LocalGet(2u),
                I32Const(1),
                I32_ADD,
                LocalSet(2u),
                I32Const(1),
                I32_SUB,
                LocalTee(1u),
                LocalGet(1u),
                BrIf(0u),
                End,
                LocalGet(2u),
                I32_ADD,
                parameters = ONE_I32,
                results = ONE_I32,
                locals = listOf(LocalGroup(2u, I32)),
                around = testModule(types = listOf(FunctionType(ONE_I32, ONE_I32))),
            )
        assertEquals(listOf(i32(5)), run(module, i32(5)))
    }

    @Test
    fun anIfWithoutElsePassesItsParametersThrough() {
        // 5; if (param i32) (result i32) (local 0) { + 1 }
        val module =
            mainFunction(
                I32Const(5),
                LocalGet(0u),
                If(BLOCK_TYPE),
                I32Const(1),
                I32_ADD,
                End,
                parameters = ONE_I32,
                results = ONE_I32,
                around = testModule(types = listOf(FunctionType(ONE_I32, ONE_I32))),
            )
        assertEquals(listOf(i32(6)), run(module, i32(1)))
        assertEquals(listOf(i32(5)), run(module, i32(0)))
    }

    @Test
    fun unreachableCodeEmitsNothing() {
        val module =
            mainFunction(
                Block(I32_RESULT),
                I32Const(3),
                Br(0u),
                I32Const(4),
                Block(BlockType.Empty),
                Loop(BlockType.Empty),
                Br(0u),
                End,
                End,
                Drop,
                Unreachable,
                End,
                results = ONE_I32,
            )
        assertFalse("unreachable" in names(module))
        assertEquals(listOf(i32(3)), run(module))

        // A `then` that returns leaves an unreachable `else` entry, which still has to be patched.
        val earlyReturn =
            mainFunction(LocalGet(0u), If(I32_RESULT), I32Const(1), Return, Else, I32Const(2), End, parameters = ONE_I32, results = ONE_I32)
        assertEquals(listOf(i32(1)), run(earlyReturn, i32(1)))
        assertEquals(listOf(i32(2)), run(earlyReturn, i32(0)))
    }

    @Test
    fun brTableMovesTheValueForEachTarget() {
        // outer { inner { 10; br_table [inner outer] function (local 0) } + 100 } + 1000
        val module =
            mainFunction(
                Block(I32_RESULT),
                Block(I32_RESULT),
                I32Const(10),
                LocalGet(0u),
                BrTable(listOf(0u, 1u), 2u),
                End,
                I32Const(100),
                I32_ADD,
                End,
                I32Const(1000),
                I32_ADD,
                parameters = ONE_I32,
                results = ONE_I32,
            )
        assertEquals(listOf(i32(1110)), run(module, i32(0)))
        assertEquals(listOf(i32(1010)), run(module, i32(1)))
        assertEquals(listOf(i32(10)), run(module, i32(2)))
        assertEquals(listOf(i32(10)), run(module, i32(-1)))
    }

    @Test
    fun severalResultsAreReturnedFromConsecutiveRegisters() {
        val module = mainFunction(LocalGet(1u), LocalGet(0u), parameters = listOf(I32, I64), results = listOf(I64, I32))
        assertContains(names(module), "return_many")
        assertEquals(listOf(i64(LARGE_I64), i32(7)), run(module, i32(7), i64(LARGE_I64)))
    }

    @Test
    fun callsPassArgumentsInPlaceAndKeepTheValuesBelow() {
        // (x + 1) + sub(x, 3), where function 1 is sub
        val around =
            testModule(
                types = listOf(FunctionType(TWO_I32, ONE_I32)),
                functions = listOf(1u),
                code = listOf(body(LocalGet(0u), LocalGet(1u), I32_SUB)),
            )
        val module =
            mainFunction(
                LocalGet(0u),
                I32Const(1),
                I32_ADD,
                LocalGet(0u),
                I32Const(3),
                Call(1u),
                I32_ADD,
                parameters = ONE_I32,
                results = ONE_I32,
                around = around,
            )
        assertEquals(listOf(i32(18)), run(module, i32(10)))
    }

    @Test
    fun selectReadsItsOperandsFromRegisters() {
        val module = mainFunction(LocalGet(0u), LocalGet(1u), LocalGet(2u), Select, parameters = listOf(I32, I32, I32), results = ONE_I32)
        assertEquals(listOf("0: select 3 0 1 2", "5: return_one 3"), code(module))
        assertEquals(listOf(i32(1)), run(module, i32(1), i32(2), i32(-1)))
        assertEquals(listOf(i32(2)), run(module, i32(1), i32(2), i32(0)))
    }

    @Test
    fun memoryAccessesTakeRegistersAndAConstantOffset() {
        val around = testModule(memories = listOf(memory(min = 1u)))
        // store i32 b at a + 4, store8 at a + 9, then load i32 at a + 4 plus load8_u and load16_s at a + 8
        val module =
            mainFunction(
                LocalGet(0u),
                LocalGet(1u),
                Store(StoreOp.I32Store, 0u, 4u),
                LocalGet(0u),
                I32Const(-1),
                Store(StoreOp.I32Store8, 0u, 9u),
                LocalGet(0u),
                Load(LoadOp.I32Load, 0u, 4u),
                LocalGet(0u),
                Load(LoadOp.I32Load8U, 0u, 9u),
                I32_ADD,
                LocalGet(0u),
                Load(LoadOp.I32Load16S, 0u, 8u),
                I32_ADD,
                parameters = TWO_I32,
                results = ONE_I32,
                around = around,
            )
        assertEquals(
            listOf("i32.store", "i32.store8", "i32.load", "i32.load8_u", "i32.add", "i32.load16_s", "i32.add", "return_one"),
            names(module),
        )
        // 0x01020304 + 0xFF + 0xFF00 sign-extended as a 16-bit value
        assertEquals(listOf(i32(0x01020304 + 0xFF + 0xFF00.toShort())), run(module, i32(16), i32(0x01020304)))

        // The offset is unsigned and added without wrapping: address 1 plus offset 2^32 - 1 is out of bounds.
        val wraps = mainFunction(I32Const(1), Load(LoadOp.I32Load, 0u, UInt.MAX_VALUE), results = ONE_I32, around = around)
        assertTrap(TrapKind.MemoryOutOfBounds) { run(wraps) }
    }

    @Test
    fun unreachableTrapsThroughTheSingleTrapPath() {
        val module = mainFunction(Unreachable)
        assertEquals(listOf("0: unreachable"), code(module))
        assertTrap(TrapKind.Unreachable) { run(module) }
    }

    @Test
    fun aTryTableAddsHandlersAndNoCode() {
        fun around(vararg wrapped: Instruction) =
            mainFunction(
                Block(I32_RESULT),
                *wrapped,
                End,
                parameters = ONE_I32,
                results = ONE_I32,
                around = testModule(types = listOf(FunctionType(ONE_I32, emptyList())), tags = listOf(TagType(1u))),
            )
        val guarded = arrayOf(LocalGet(0u), Call(0u))
        val plain = around(*guarded)
        val clauses = listOf(CatchClause(0u, withReference = false, label = 0u))
        val covered = around(Instruction.TryTable(I32_RESULT, clauses), *guarded, End)
        assertEquals(code(plain), code(covered))
        assertTrue(compiled(plain).handlers.isEmpty())

        val handler = compiled(covered).handlers.single()
        val callAt = code(covered).single { " call " in it }.substringBefore(':').trim().toInt()
        assertTrue(callAt in handler.from until handler.to, "call at $callAt, handler ${handler.from}..${handler.to}")
        assertEquals(0, handler.tag)
        assertFalse(handler.withReference)
        // The code after the block follows the covered code directly.
        assertEquals(handler.to, handler.target)
    }
}
