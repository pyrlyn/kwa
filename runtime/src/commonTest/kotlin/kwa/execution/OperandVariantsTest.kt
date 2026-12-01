package kwa.execution

import kwa.module.BlockType
import kwa.module.Instruction
import kwa.module.Instruction.Block
import kwa.module.Instruction.BrIf
import kwa.module.Instruction.Else
import kwa.module.Instruction.End
import kwa.module.Instruction.I32Const
import kwa.module.Instruction.I64Const
import kwa.module.Instruction.If
import kwa.module.Instruction.Load
import kwa.module.Instruction.LocalGet
import kwa.module.Instruction.Return
import kwa.module.Instruction.Store
import kwa.module.LoadOp
import kwa.module.Module
import kwa.module.NumericOp
import kwa.module.StoreOp
import kwa.module.ValueType
import kwa.validation.I32
import kwa.validation.I64
import kwa.validation.memory
import kwa.validation.testModule
import kwa.validation.validateModule
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val I32_RESULT = BlockType.Value(I32)

/** Too large for a 32-bit immediate, so it stays in a register. */
private const val LARGE_I64 = 1L shl 40

private val I32_VALUES = listOf(0, 1, -1, 7, 33, Int.MIN_VALUE, Int.MAX_VALUE)
private val I64_VALUES = listOf(0L, 1L, -1L, 7L, 65L, Int.MIN_VALUE.toLong(), Long.MIN_VALUE, Long.MAX_VALUE)
private val I32_CONSTANTS = listOf(0, 1, -1, 5, 33, Int.MIN_VALUE, Int.MAX_VALUE)
private val I64_CONSTANTS = listOf(0L, 1L, -1L, 5L, 65L, Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())

private const val STORED_I32 = 0x1234_5678
private const val STORED_I64 = -2L
private const val STORE_ADDRESS = 8

private fun compiled(module: Module): CompiledFunction {
    validateModule(module)
    return compileFunction(module, module.types[0], module.code[0])
}

private fun names(module: Module): List<String> =
    disassemble(compiled(module)).map { it.substringAfter(": ").substringBefore(' ') }

private fun constant(
    type: ValueType,
    value: Long,
): Instruction = if (type == I64) I64Const(value) else I32Const(value.toInt())

private fun value(
    type: ValueType,
    value: Long,
): Value = if (type == I64) i64(value) else i32(value.toInt())

private fun samples(type: ValueType): List<Pair<Long, Long>> =
    if (type == I64) {
        I64_VALUES.flatMap { a -> I64_CONSTANTS.map { a to it } }
    } else {
        I32_VALUES.flatMap { a -> I32_CONSTANTS.map { a.toLong() to it.toLong() } }
    }

/** `local.get 0`, the constant and [op], with the constant on the right or, if [left], on the left. */
private fun withConstant(
    op: NumericOp,
    constant: Long,
    left: Boolean,
): Module {
    val get = LocalGet(0u)
    val const = constant(op.operand, constant)
    val operands = if (left) arrayOf(const, get) else arrayOf(get, const)
    return mainFunction(*operands, numeric(op), parameters = listOf(op.operand), results = listOf(op.result))
}

private fun integerComparisons(): List<NumericOp> = NumericOp.entries.filter { comparisonOf(it) >= 0 }

class OperandVariantsTest {
    @Test
    fun arithmeticWithAConstantUsesTheImmediateForm() {
        for (op in IMMEDIATE_BINARY) {
            for ((a, c) in samples(op.operand)) {
                val module = withConstant(op, c, left = false)
                assertEquals(op.mnemonic + "_imm", names(module).first(), "$op $c")
                assertEquals(listOf(value(op.result, binary(op, a, c))), run(module, value(op.operand, a)), "$op $a $c")
            }
        }
    }

    @Test
    fun aConstantOnTheLeftOfACommutativeOperatorSwaps() {
        for (op in listOf(NumericOp.I32Add, NumericOp.I32Mul, NumericOp.I32Xor, NumericOp.I64Add, NumericOp.I64And)) {
            for ((a, c) in samples(op.operand)) {
                val module = withConstant(op, c, left = true)
                assertTrue(names(module).first().endsWith("_imm"), "$op $c: ${names(module)}")
                assertEquals(listOf(value(op.result, binary(op, c, a))), run(module, value(op.operand, a)), "$op $c $a")
            }
        }
    }

    @Test
    fun aConstantOnTheLeftOfANonCommutativeOperatorStaysInARegister() {
        val module = withConstant(NumericOp.I32Shl, 1, left = true)
        assertEquals("i32.shl", names(module).first())
        assertEquals(listOf(i32(1 shl 3)), run(module, i32(3)))
    }

    @Test
    fun aLargeI64ConstantStaysInARegister() {
        val module = withConstant(NumericOp.I64Mul, LARGE_I64, left = false)
        assertEquals("i64.mul", names(module).first())
        assertEquals(listOf(i64(LARGE_I64 * 3)), run(module, i64(3)))
    }

    @Test
    fun shiftAmountsAreMaskedWhenCompiled() {
        val module = withConstant(NumericOp.I32Shl, 33, left = false)
        val line = disassemble(compiled(module)).first()
        assertTrue(line.contains("i32.shl_imm") && line.endsWith(" 1"), line)
        assertEquals(listOf(i32(2)), run(module, i32(1)))
    }

    @Test
    fun comparisonsWithAConstantOnEitherSide() {
        for (op in integerComparisons()) {
            for (left in listOf(false, true)) {
                for ((a, c) in samples(op.operand)) {
                    val module = withConstant(op, c, left)
                    assertTrue(names(module).first().endsWith("_imm"), "$op: ${names(module)}")
                    val expected = if (left) binary(op, c, a) else binary(op, a, c)
                    assertEquals(listOf(i32(expected.toInt())), run(module, value(op.operand, a)), "$op $a $c left=$left")
                }
            }
        }
    }

    @Test
    fun compareAndBranchWithAConstant() {
        for (op in integerComparisons()) {
            for (left in listOf(false, true)) {
                for ((a, c) in samples(op.operand)) {
                    val get = LocalGet(0u)
                    val const = constant(op.operand, c)
                    val operands = if (left) arrayOf(const, get) else arrayOf(get, const)
                    val module =
                        mainFunction(
                            Block(BlockType.Empty),
                            *operands,
                            numeric(op),
                            BrIf(0u),
                            I32Const(0),
                            Return,
                            End,
                            I32Const(1),
                            parameters = listOf(op.operand),
                            results = listOf(I32),
                        )
                    val branch = names(module).first()
                    assertTrue(branch.startsWith("br_") && branch.endsWith("_imm"), "$op: ${names(module)}")
                    val expected = if (left) binary(op, c, a) else binary(op, a, c)
                    assertEquals(listOf(i32(expected.toInt())), run(module, value(op.operand, a)), "$op $a $c left=$left")
                }
            }
        }
    }

    @Test
    fun ifOnAComparisonWithAConstantBranchesOnTheNegation() {
        for (op in integerComparisons()) {
            for ((a, c) in samples(op.operand)) {
                val module =
                    mainFunction(
                        LocalGet(0u),
                        constant(op.operand, c),
                        numeric(op),
                        If(I32_RESULT),
                        I32Const(1),
                        Else,
                        I32Const(0),
                        End,
                        parameters = listOf(op.operand),
                        results = listOf(I32),
                    )
                assertTrue(names(module).first().endsWith("_imm"), "$op: ${names(module)}")
                assertEquals(listOf(i32(binary(op, a, c).toInt())), run(module, value(op.operand, a)), "$op $a $c")
            }
        }
    }

    @Test
    fun storingAConstantUsesTheImmediateForm() {
        val around = testModule(memories = listOf(memory(min = 1u)))
        val i32Module =
            mainFunction(
                I32Const(0),
                I32Const(STORED_I32),
                Store(StoreOp.I32Store, 0u, STORE_ADDRESS.toUInt()),
                I32Const(0),
                Load(LoadOp.I32Load, 0u, STORE_ADDRESS.toUInt()),
                results = listOf(I32),
                around = around,
            )
        assertContains(names(i32Module), "i32.store_imm")
        assertEquals(listOf(i32(STORED_I32)), run(i32Module))
        val i64Module =
            mainFunction(
                I32Const(0),
                I64Const(STORED_I64),
                Store(StoreOp.I64Store, 0u, STORE_ADDRESS.toUInt()),
                I32Const(0),
                Load(LoadOp.I64Load, 0u, STORE_ADDRESS.toUInt()),
                results = listOf(I64),
                around = around,
            )
        assertContains(names(i64Module), "i64.store_imm")
        assertEquals(listOf(i64(STORED_I64)), run(i64Module))
    }

    @Test
    fun storingAConstantOutOfBoundsTraps() {
        val module =
            mainFunction(
                I32Const(PAGE_SIZE - 2),
                I32Const(STORED_I32),
                Store(StoreOp.I32Store, 0u, 0u),
                around = testModule(memories = listOf(memory(min = 1u))),
            )
        assertTrap(TrapKind.MemoryOutOfBounds) { run(module) }
    }

    @Test
    fun theOpcodeTablesAgree() {
        assertEquals(OP_I32_COMPARE_IMM - OP_FIRST_IMMEDIATE_BINARY, IMMEDIATE_BINARY.size)
        assertEquals(IMMEDIATE_BINARY.size, IMMEDIATE_BINARY.toSet().size)
        for (index in IMMEDIATE_BINARY.indices) {
            assertEquals(IMMEDIATE_BINARY[index].mnemonic + "_imm", opcodeName(OP_FIRST_IMMEDIATE_BINARY + index))
        }
        val names = (0 until OPCODE_COUNT).map(::opcodeName)
        assertEquals(names.size, names.toSet().size, "opcode names are unique")
        for (comparison in 0 until COMPARISONS) {
            assertEquals(comparison, SWAPPED_COMPARISON[SWAPPED_COMPARISON[comparison]])
            for (base in listOf(OP_BR_I32_COMPARE_IMM, OP_BR_I64_COMPARE_IMM)) {
                assertEquals(base + comparison, negatedBranch(negatedBranch(base + comparison)))
                assertFalse(negatedBranch(base + comparison) == base + comparison)
            }
        }
    }
}
