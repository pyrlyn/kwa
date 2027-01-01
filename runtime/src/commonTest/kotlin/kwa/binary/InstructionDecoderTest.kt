package kwa.binary

import kwa.module.BlockType
import kwa.module.Instruction
import kwa.module.LaneAccessOp
import kwa.module.LaneOp
import kwa.module.LoadOp
import kwa.module.NumericOp
import kwa.module.StoreOp
import kwa.module.ValueType
import kwa.module.VectorLoadOp
import kwa.module.VectorOp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val END = 0x0B
private const val BLOCK = 0x02
private const val EMPTY_BLOCK_TYPE = 0x40
private const val MISC_PREFIX = 0xFC
private const val VECTOR_PREFIX = 0xFD

private const val FIRST_LOAD = 0x28
private const val LAST_LOAD = 0x35
private const val FIRST_STORE = 0x36
private const val LAST_STORE = 0x3E
private const val FIRST_NUMERIC = 0x45
private const val LAST_NUMERIC = 0xC4
private const val LAST_SATURATING_TRUNCATION = 7

private const val DEEP_NESTING = 100_000

class InstructionDecoderTest {
    /** Decodes [code] followed by the `end` that closes the expression. */
    private fun decode(vararg code: Int): List<Instruction> = ByteReader(Wasm.bytes(*code, END)).readExpression()

    private fun assertMalformed(
        expected: DecodeError,
        vararg code: Int,
        offset: Int? = null,
    ) = assertDecodeError(expected, offset) { ByteReader(Wasm.bytes(*code)).readExpression() }

    @Test
    fun emptyExpression() {
        assertTrue(decode().isEmpty())
    }

    @Test
    fun readingStopsAfterTheClosingEnd() {
        val reader = ByteReader(Wasm.bytes(0x01, END, 0x01, 0x01))
        assertEquals(listOf<Instruction>(Instruction.Nop), reader.readExpression())
        assertEquals(2, reader.offset)
    }

    @Test
    fun controlInstructions() {
        assertEquals(
            listOf(
                Instruction.Unreachable,
                Instruction.Nop,
                Instruction.Block(BlockType.Empty),
                Instruction.Loop(BlockType.Value(ValueType.I32)),
                Instruction.If(BlockType.Function(3u)),
                Instruction.Else,
                Instruction.End,
                Instruction.End,
                Instruction.End,
                Instruction.Br(1u),
                Instruction.BrIf(0u),
                Instruction.BrTable(listOf(1u, 2u), 300u),
                Instruction.BrTable(emptyList(), 0u),
                Instruction.Return,
                Instruction.Call(5u),
                Instruction.CallIndirect(type = 2u, table = 1u),
            ),
            decode(
                0x00, // unreachable
                0x01, // nop
                BLOCK, EMPTY_BLOCK_TYPE,
                0x03, 0x7F, // loop (result i32)
                0x04, 0x03, // if (type 3)
                0x05, // else
                END, END, END,
                0x0C, 0x01, // br 1
                0x0D, 0x00, // br_if 0
                0x0E, 0x02, 0x01, 0x02, 0xAC, 0x02, // br_table 1 2 300
                0x0E, 0x00, 0x00, // br_table 0
                0x0F, // return
                0x10, 0x05, // call 5
                0x11, 0x02, 0x01, // call_indirect (type 2) table 1
            ),
        )
    }

    @Test
    fun blockTypes() {
        fun blockType(vararg encoding: Int): BlockType {
            val block = decode(BLOCK, *encoding, END).first()
            return (block as Instruction.Block).type
        }

        assertEquals(BlockType.Empty, blockType(EMPTY_BLOCK_TYPE))
        assertEquals(BlockType.Value(ValueType.I32), blockType(0x7F))
        assertEquals(BlockType.Value(ValueType.I64), blockType(0x7E))
        assertEquals(BlockType.Value(ValueType.F32), blockType(0x7D))
        assertEquals(BlockType.Value(ValueType.F64), blockType(0x7C))
        assertEquals(BlockType.Value(ValueType.V128), blockType(0x7B))
        assertEquals(BlockType.Value(ValueType.FuncRef), blockType(0x70))
        assertEquals(BlockType.Value(ValueType.ExternRef), blockType(0x6F))
        assertEquals(BlockType.Function(0u), blockType(0x00))
        assertEquals(BlockType.Function(63u), blockType(0x3F))
        // 64 needs two bytes: a single 0x40 is the empty block type.
        assertEquals(BlockType.Function(64u), blockType(0xC0, 0x00))
        assertEquals(BlockType.Function(UInt.MAX_VALUE), blockType(0xFF, 0xFF, 0xFF, 0xFF, 0x0F))
    }

    @Test
    fun blockTypeMustBeAValueTypeOrATypeIndex() {
        // One-byte negative numbers that are not value types.
        assertMalformed(DecodeError.InvalidBlockType, BLOCK, 0x41, END, END, offset = 1)
        assertMalformed(DecodeError.InvalidBlockType, BLOCK, 0x7A, END, END)
        // -1 in two bytes: a type index cannot be negative.
        assertMalformed(DecodeError.InvalidBlockType, BLOCK, 0xFF, 0x7F, END, END)
        // 2^32 does not fit in the 33-bit signed encoding.
        assertMalformed(DecodeError.IntegerTooLarge, BLOCK, 0x80, 0x80, 0x80, 0x80, 0x10, END, END)
        assertMalformed(DecodeError.UnexpectedEnd, BLOCK)
    }

    @Test
    fun referenceInstructions() {
        assertEquals(
            listOf(
                Instruction.RefNull(ValueType.FuncRef),
                Instruction.RefNull(ValueType.ExternRef),
                Instruction.RefIsNull,
                Instruction.RefFunc(7u),
            ),
            decode(0xD0, 0x70, 0xD0, 0x6F, 0xD1, 0xD2, 0x07),
        )
        assertMalformed(DecodeError.InvalidReferenceType, 0xD0, 0x7F, END)
    }

    @Test
    fun parametricInstructions() {
        assertEquals(
            listOf(
                Instruction.Drop,
                Instruction.Select,
                Instruction.SelectTyped(listOf(ValueType.I32)),
                // Validation, not decoding, insists on exactly one type.
                Instruction.SelectTyped(listOf(ValueType.I64, ValueType.FuncRef)),
                Instruction.SelectTyped(emptyList()),
            ),
            decode(0x1A, 0x1B, 0x1C, 0x01, 0x7F, 0x1C, 0x02, 0x7E, 0x70, 0x1C, 0x00),
        )
        assertMalformed(DecodeError.InvalidValueType, 0x1C, 0x01, 0x40, END)
    }

    @Test
    fun variableInstructions() {
        assertEquals(
            listOf(
                Instruction.LocalGet(0u),
                Instruction.LocalSet(1u),
                Instruction.LocalTee(128u),
                Instruction.GlobalGet(3u),
                Instruction.GlobalSet(4u),
            ),
            decode(0x20, 0x00, 0x21, 0x01, 0x22, 0x80, 0x01, 0x23, 0x03, 0x24, 0x04),
        )
    }

    @Test
    fun tableInstructions() {
        assertEquals(
            listOf(
                Instruction.TableGet(1u),
                Instruction.TableSet(2u),
                Instruction.TableInit(element = 3u, table = 4u),
                Instruction.ElemDrop(5u),
                Instruction.TableCopy(destination = 6u, source = 7u),
                Instruction.TableGrow(8u),
                Instruction.TableSize(9u),
                Instruction.TableFill(10u),
            ),
            decode(
                0x25, 0x01,
                0x26, 0x02,
                MISC_PREFIX, 0x0C, 0x03, 0x04,
                MISC_PREFIX, 0x0D, 0x05,
                MISC_PREFIX, 0x0E, 0x06, 0x07,
                MISC_PREFIX, 0x0F, 0x08,
                MISC_PREFIX, 0x10, 0x09,
                MISC_PREFIX, 0x11, 0x0A,
            ),
        )
    }

    @Test
    fun memoryInstructions() {
        assertEquals(
            listOf(
                Instruction.Load(LoadOp.I32Load, align = 2u, offset = 16u),
                Instruction.Load(LoadOp.I64Load32U, align = 0u, offset = UInt.MAX_VALUE),
                Instruction.Store(StoreOp.I32Store, align = 2u, offset = 0u),
                Instruction.Store(StoreOp.I64Store32, align = 1u, offset = 200u),
                Instruction.MemorySize,
                Instruction.MemoryGrow,
                Instruction.MemoryInit(1u),
                Instruction.DataDrop(2u),
                Instruction.MemoryCopy,
                Instruction.MemoryFill,
            ),
            decode(
                0x28, 0x02, 0x10,
                0x35, 0x00, 0xFF, 0xFF, 0xFF, 0xFF, 0x0F,
                0x36, 0x02, 0x00,
                0x3E, 0x01, 0xC8, 0x01,
                0x3F, 0x00,
                0x40, 0x00,
                MISC_PREFIX, 0x08, 0x01, 0x00,
                MISC_PREFIX, 0x09, 0x02,
                MISC_PREFIX, 0x0A, 0x00, 0x00,
                MISC_PREFIX, 0x0B, 0x00,
            ),
        )
    }

    @Test
    fun everyLoadAndStoreOpcodeDecodes() {
        val loads =
            (FIRST_LOAD..LAST_LOAD).map { opcode ->
                val load = decode(opcode, 0x00, 0x00).single() as Instruction.Load
                assertEquals(opcode, load.op.opcode)
                load.op
            }
        assertEquals(LoadOp.entries, loads)

        val stores =
            (FIRST_STORE..LAST_STORE).map { opcode ->
                val store = decode(opcode, 0x00, 0x00).single() as Instruction.Store
                assertEquals(opcode, store.op.opcode)
                store.op
            }
        assertEquals(StoreOp.entries, stores)
    }

    @Test
    fun alignmentExponentMustBeBelowThirtyTwo() {
        // 2^31 is the largest alignment a 32-bit address space can express; whether it suits the
        // access is the validator's question.
        assertEquals(
            listOf<Instruction>(Instruction.Load(LoadOp.I32Load, align = 31u, offset = 0u)),
            decode(0x28, 0x1F, 0x00),
        )
        assertMalformed(DecodeError.InvalidAlignment, 0x28, 0x20, 0x00, END, offset = 1)
        assertMalformed(DecodeError.InvalidAlignment, 0x36, 0x20, 0x00, END, offset = 1)
        assertMalformed(DecodeError.InvalidAlignment, 0x3E, 0xFF, 0xFF, 0xFF, 0xFF, 0x0F, 0x00, END, offset = 1)
    }

    @Test
    fun reservedBytesMustBeZero() {
        assertMalformed(DecodeError.ZeroByteExpected, 0x3F, 0x01, END, offset = 1)
        assertMalformed(DecodeError.ZeroByteExpected, 0x40, 0x01, END)
        // A zero in two LEB bytes is not the single zero byte the format asks for.
        assertMalformed(DecodeError.ZeroByteExpected, 0x40, 0x80, 0x00, END)
        assertMalformed(DecodeError.ZeroByteExpected, MISC_PREFIX, 0x08, 0x00, 0x01, END)
        assertMalformed(DecodeError.ZeroByteExpected, MISC_PREFIX, 0x0A, 0x01, 0x00, END)
        assertMalformed(DecodeError.ZeroByteExpected, MISC_PREFIX, 0x0A, 0x00, 0x01, END)
        assertMalformed(DecodeError.ZeroByteExpected, MISC_PREFIX, 0x0B, 0x01, END)
    }

    @Test
    fun constants() {
        assertEquals(
            listOf(
                Instruction.I32Const(-1),
                Instruction.I32Const(Int.MIN_VALUE),
                Instruction.I64Const(42),
                Instruction.I64Const(Long.MIN_VALUE),
                Instruction.F32Const(1.5f.toRawBits()),
                // A NaN with a payload: the bits must survive as they are.
                Instruction.F32Const(0x7FA00001),
                Instruction.F64Const((-2.0).toRawBits()),
            ),
            decode(
                0x41, 0x7F,
                0x41, 0x80, 0x80, 0x80, 0x80, 0x78,
                0x42, 0x2A,
                0x42, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x7F,
                0x43, 0x00, 0x00, 0xC0, 0x3F,
                0x43, 0x01, 0x00, 0xA0, 0x7F,
                0x44, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xC0,
            ),
        )
        // 2^31 does not fit in a signed 32-bit constant.
        assertMalformed(DecodeError.IntegerTooLarge, 0x41, 0x80, 0x80, 0x80, 0x80, 0x08, END)
        assertMalformed(DecodeError.UnexpectedEnd, 0x43, 0x00, 0x00)
    }

    @Test
    fun everyNumericOpcodeDecodes() {
        val operators =
            (FIRST_NUMERIC..LAST_NUMERIC).map { opcode ->
                val op = (decode(opcode).single() as Instruction.Numeric).op
                assertEquals(opcode, op.opcode)
                assertFalse(op.prefixed)
                op
            }
        assertEquals(NumericOp.entries.filterNot { it.prefixed }, operators)

        assertEquals(NumericOp.I32Eqz, operators.first())
        assertEquals(listOf<Instruction>(Instruction.Numeric(NumericOp.I32Add)), decode(0x6A))
        assertEquals(listOf<Instruction>(Instruction.Numeric(NumericOp.F64Copysign)), decode(0xA6))
        assertEquals(listOf<Instruction>(Instruction.Numeric(NumericOp.I32WrapI64)), decode(0xA7))
        assertEquals(listOf<Instruction>(Instruction.Numeric(NumericOp.I64Extend32S)), decode(0xC4))
    }

    @Test
    fun saturatingTruncationsFollowThePrefix() {
        val operators =
            (0..LAST_SATURATING_TRUNCATION).map { code ->
                val op = (decode(MISC_PREFIX, code).single() as Instruction.Numeric).op
                assertEquals(code, op.opcode)
                assertTrue(op.prefixed)
                op
            }
        assertEquals(NumericOp.entries.filter { it.prefixed }, operators)
        assertEquals(NumericOp.I32TruncSatF32S, operators.first())
        assertEquals(NumericOp.I64TruncSatF64U, operators.last())
        // The code after the prefix is a LEB128 u32, so a padded encoding is the same instruction.
        assertEquals(
            listOf<Instruction>(Instruction.Numeric(NumericOp.I32TruncSatF64U)),
            decode(MISC_PREFIX, 0x83, 0x00),
        )
    }

    @Test
    fun unknownOpcodesAreRejected() {
        assertMalformed(DecodeError.InvalidOpcode, 0x01, 0x06, END, offset = 1)
        // call_ref belongs to the function references proposal.
        assertMalformed(DecodeError.InvalidOpcode, 0x14, 0x00, END)
        assertMalformed(DecodeError.InvalidOpcode, 0x1D, END)
        assertMalformed(DecodeError.InvalidOpcode, 0x27, END)
        assertMalformed(DecodeError.InvalidOpcode, 0xC5, END)
        assertMalformed(DecodeError.InvalidOpcode, 0xD3, END)
        assertMalformed(DecodeError.InvalidOpcode, 0xFF, END)
        assertMalformed(DecodeError.InvalidOpcode, MISC_PREFIX, 0x12, END, offset = 0)
        // 0x9A is the first gap in the vector instructions; relaxed SIMD starts at 0x100.
        assertMalformed(DecodeError.InvalidOpcode, VECTOR_PREFIX, 0x9A, 0x01, END, offset = 0)
        assertMalformed(DecodeError.InvalidOpcode, VECTOR_PREFIX, 0x80, 0x02, END)
        // Atomic instructions belong to the threads proposal.
        assertMalformed(DecodeError.InvalidOpcode, 0xFE, 0x00, END)
    }

    @Test
    fun vectorInstructions() {
        val counting = IntArray(16) { it }
        assertEquals(
            listOf(
                Instruction.V128Const(low = 0x0706050403020100, high = 0x0F0E0D0C0B0A0908),
                Instruction.Shuffle(low = 0x0706050403020100, high = 0x0F0E0D0C0B0A0908),
                Instruction.VectorLoad(VectorLoadOp.V128Load, align = 4u, offset = 1u),
                Instruction.VectorLoad(VectorLoadOp.V128Load64Zero, align = 3u, offset = 0u),
                Instruction.VectorStore(align = 4u, offset = 2u),
                Instruction.LaneAccess(LaneAccessOp.V128Load8Lane, align = 0u, offset = 3u, lane = 15),
                Instruction.Lane(LaneOp.I8x16ExtractLaneS, lane = 255),
                Instruction.Vector(VectorOp.I32x4Add),
                Instruction.Vector(VectorOp.F64x2ConvertLowI32x4U),
            ),
            decode(
                *intArrayOf(VECTOR_PREFIX, 0x0C), *counting,
                *intArrayOf(VECTOR_PREFIX, 0x0D), *counting,
                VECTOR_PREFIX, 0x00, 0x04, 0x01,
                VECTOR_PREFIX, 0x5D, 0x03, 0x00,
                VECTOR_PREFIX, 0x0B, 0x04, 0x02,
                VECTOR_PREFIX, 0x54, 0x00, 0x03, 0x0F,
                VECTOR_PREFIX, 0x15, 0xFF,
                VECTOR_PREFIX, 0xAE, 0x01,
                VECTOR_PREFIX, 0xFF, 0x01,
            ),
        )
        assertMalformed(DecodeError.UnexpectedEnd, VECTOR_PREFIX, 0x0C, 0x00)
    }

    @Test
    fun elseBelongsToAnIfWithoutOne() {
        assertMalformed(DecodeError.MisplacedElse, 0x05, END, offset = 0)
        assertMalformed(DecodeError.MisplacedElse, BLOCK, EMPTY_BLOCK_TYPE, 0x05, END, END)
        assertMalformed(DecodeError.MisplacedElse, 0x03, EMPTY_BLOCK_TYPE, 0x05, END, END)
        assertMalformed(DecodeError.MisplacedElse, 0x04, EMPTY_BLOCK_TYPE, 0x05, 0x05, END, END, offset = 3)
        // The else of an outer if does not serve a block nested in it.
        assertMalformed(DecodeError.MisplacedElse, 0x04, EMPTY_BLOCK_TYPE, BLOCK, EMPTY_BLOCK_TYPE, 0x05, END, END, END)
        // After the nested if is closed, the outer one may still take its else.
        assertEquals(
            listOf(
                Instruction.If(BlockType.Empty),
                Instruction.If(BlockType.Empty),
                Instruction.Else,
                Instruction.End,
                Instruction.Else,
                Instruction.End,
            ),
            decode(0x04, EMPTY_BLOCK_TYPE, 0x04, EMPTY_BLOCK_TYPE, 0x05, END, 0x05, END),
        )
    }

    @Test
    fun expressionMustBeClosed() {
        assertMalformed(DecodeError.MissingEnd)
        assertMalformed(DecodeError.MissingEnd, 0x01, 0x01)
        // The `end` closes the block, not the expression.
        assertMalformed(DecodeError.MissingEnd, BLOCK, EMPTY_BLOCK_TYPE, END, offset = 3)
        // An immediate is cut short.
        assertMalformed(DecodeError.UnexpectedEnd, 0x41)
        assertMalformed(DecodeError.UnexpectedEnd, 0x0E, 0x05, 0x00)
    }

    @Test
    fun dataSegmentInstructionsNeedADataCount() {
        fun withoutDataCount(vararg code: Int) =
            ByteReader(Wasm.bytes(*code, END)).readExpression(dataCountKnown = false)

        assertDecodeError(DecodeError.DataCountRequired, offset = 0) { withoutDataCount(MISC_PREFIX, 0x08, 0x00, 0x00) }
        assertDecodeError(DecodeError.DataCountRequired) { withoutDataCount(0x01, MISC_PREFIX, 0x09, 0x00) }
        // Instructions that name no data segment are unaffected.
        assertEquals(
            listOf(Instruction.MemoryCopy, Instruction.MemoryFill),
            withoutDataCount(MISC_PREFIX, 0x0A, 0x00, 0x00, MISC_PREFIX, 0x0B, 0x00),
        )
    }

    @Test
    fun deepNestingIsDecodedWithoutRecursion() {
        val code = ByteArray(DEEP_NESTING * 2 + DEEP_NESTING + 1)
        for (level in 0 until DEEP_NESTING) {
            code[level * 2] = BLOCK.toByte()
            code[level * 2 + 1] = EMPTY_BLOCK_TYPE.toByte()
        }
        code.fill(END.toByte(), fromIndex = DEEP_NESTING * 2)
        val instructions = ByteReader(code).readExpression()
        assertEquals(DEEP_NESTING * 2, instructions.size)
        assertEquals(Instruction.Block(BlockType.Empty), instructions.first())
        assertEquals(Instruction.End, instructions.last())
    }
}
