package kwa.execution

import kwa.module.NumericOp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private fun f32(value: Float): Long = value.toRawBits().toLong()

private fun f64(value: Double): Long = value.toRawBits()

private fun asF32(slot: Long): Float = Float.fromBits(slot.toInt())

private fun asF64(slot: Long): Double = Double.fromBits(slot)

private const val F32_SIGNALING_NAN_WITH_PAYLOAD = 0x7FA0_0001
private const val F32_CANONICAL_NAN = 0x7FC0_0000

class NumericsTest {
    @Test
    fun integerDivisionTraps() {
        assertTrap(TrapKind.IntegerDivideByZero) { binary(NumericOp.I32DivS, 1, 0) }
        assertTrap(TrapKind.IntegerDivideByZero) { binary(NumericOp.I64RemU, 1, 0) }
        assertTrap(TrapKind.IntegerOverflow) { binary(NumericOp.I32DivS, Int.MIN_VALUE.toLong(), -1) }
        assertTrap(TrapKind.IntegerOverflow) { binary(NumericOp.I64DivS, Long.MIN_VALUE, -1) }
        // The remainder of the same division is defined: 0.
        assertEquals(0L, binary(NumericOp.I32RemS, Int.MIN_VALUE.toLong(), -1))
        assertEquals(0L, binary(NumericOp.I64RemS, Long.MIN_VALUE, -1))
    }

    @Test
    fun unsignedOperatorsReadTheBitsAsUnsigned() {
        assertEquals(Int.MAX_VALUE.toLong(), binary(NumericOp.I32DivU, -1, 2))
        assertEquals(1L, binary(NumericOp.I32LtU, 1, -1))
        assertEquals(0L, binary(NumericOp.I32LtS, 1, -1))
        assertEquals(1L, binary(NumericOp.I64GtU, -1, 1))
        assertEquals(Long.MAX_VALUE, binary(NumericOp.I64DivU, -1, 2))
    }

    @Test
    fun shiftCountsWrap() {
        assertEquals(2L, binary(NumericOp.I32Shl, 1, 33))
        assertEquals(2L, binary(NumericOp.I64Shl, 1, 65))
        assertEquals(Int.MIN_VALUE.toLong(), binary(NumericOp.I32Rotr, 1, 1))
        assertEquals(1L, binary(NumericOp.I32Rotl, Int.MIN_VALUE.toLong(), 1))
        assertEquals(32L, unary(NumericOp.I32Clz, 0))
        assertEquals(64L, unary(NumericOp.I64Ctz, 0))
    }

    @Test
    fun i32ResultsAreSignExtendedInTheirSlot() {
        assertEquals(-2L, binary(NumericOp.I32Add, Int.MAX_VALUE.toLong(), Int.MAX_VALUE.toLong()))
        assertEquals(-1L, unary(NumericOp.I32WrapI64, 0xFFFF_FFFFL))
        assertEquals(0xFFFF_FFFFL, unary(NumericOp.I64ExtendI32U, -1))
    }

    @Test
    fun signOperatorsKeepNanPayloads() {
        val nan = F32_SIGNALING_NAN_WITH_PAYLOAD.toLong()
        assertEquals((F32_SIGNALING_NAN_WITH_PAYLOAD or Int.MIN_VALUE).toLong(), unary(NumericOp.F32Neg, nan))
        assertEquals(nan, unary(NumericOp.F32Abs, (F32_SIGNALING_NAN_WITH_PAYLOAD or Int.MIN_VALUE).toLong()))
        assertEquals(f32(-1f), binary(NumericOp.F32Copysign, f32(1f), f32(-0f)))
    }

    @Test
    fun roundingQuietsASignalingNan() {
        // The library functions return a NaN unchanged; the specification wants it quiet.
        for (op in listOf(NumericOp.F32Trunc, NumericOp.F32Ceil, NumericOp.F32Floor, NumericOp.F32Nearest)) {
            val result = unary(op, F32_SIGNALING_NAN_WITH_PAYLOAD.toLong()).toInt()
            assertEquals(F32_CANONICAL_NAN, result and F32_CANONICAL_NAN, op.mnemonic)
        }
        val f64Quiet = 0x7FF8_0000_0000_0000L
        val result = unary(NumericOp.F64Trunc, 0x7FF0_0000_0000_0001L)
        assertEquals(f64Quiet, result and f64Quiet)
    }

    @Test
    fun minAndMaxOrderTheZerosAndPropagateNan() {
        assertEquals(f32(-0f), binary(NumericOp.F32Min, f32(0f), f32(-0f)))
        assertEquals(f32(0f), binary(NumericOp.F32Max, f32(-0f), f32(0f)))
        assertEquals(f64(-0.0), binary(NumericOp.F64Min, f64(-0.0), f64(0.0)))
        assertTrue(asF32(binary(NumericOp.F32Min, F32_CANONICAL_NAN.toLong(), f32(1f))).isNaN())
        assertTrue(asF64(binary(NumericOp.F64Max, f64(1.0), f64(Double.NaN))).isNaN())
    }

    @Test
    fun nearestRoundsTiesToEven() {
        assertEquals(f32(2f), unary(NumericOp.F32Nearest, f32(2.5f)))
        assertEquals(f64(-4.0), unary(NumericOp.F64Nearest, f64(-3.5)))
        assertEquals(f64(-0.0), unary(NumericOp.F64Nearest, f64(-0.5)))
    }

    @Test
    fun truncationTrapsOnNanAndOverflow() {
        assertTrap(TrapKind.InvalidConversionToInteger) { unary(NumericOp.I32TruncF32S, f32(Float.NaN)) }
        assertTrap(TrapKind.IntegerOverflow) { unary(NumericOp.I32TruncF32S, f32(2147483648f)) }
        assertEquals(Int.MIN_VALUE.toLong(), unary(NumericOp.I32TruncF32S, f32(-2147483648f)))
        assertTrap(TrapKind.IntegerOverflow) { unary(NumericOp.I32TruncF64S, f64(-2147483649.0)) }
        assertEquals(Int.MIN_VALUE.toLong(), unary(NumericOp.I32TruncF64S, f64(-2147483648.9)))
        assertEquals(0L, unary(NumericOp.I32TruncF64U, f64(-0.9)))
        assertTrap(TrapKind.IntegerOverflow) { unary(NumericOp.I32TruncF64U, f64(-1.0)) }
        assertEquals(-1L, unary(NumericOp.I32TruncF64U, f64(4294967295.0)))
        assertEquals(Long.MIN_VALUE, unary(NumericOp.I64TruncF64U, f64(9.223372036854775808E18)))
        assertTrap(TrapKind.IntegerOverflow) { unary(NumericOp.I64TruncF32U, f32(1.8446744073709551616E19f)) }
    }

    @Test
    fun saturatingTruncationClamps() {
        assertEquals(0L, unary(NumericOp.I32TruncSatF32S, f32(Float.NaN)))
        assertEquals(Int.MAX_VALUE.toLong(), unary(NumericOp.I32TruncSatF64S, f64(1e20)))
        assertEquals(-1L, unary(NumericOp.I32TruncSatF32U, f32(1e20f)))
        assertEquals(0L, unary(NumericOp.I64TruncSatF64U, f64(-5.0)))
        assertEquals(-1L, unary(NumericOp.I64TruncSatF64U, f64(Double.POSITIVE_INFINITY)))
        assertEquals(Long.MIN_VALUE, unary(NumericOp.I64TruncSatF32S, f32(Float.NEGATIVE_INFINITY)))
    }

    @Test
    fun unsignedConversionRoundsOnce() {
        // 2^63 + 2^39 + 1 lies just above the midpoint between two f32 values: rounding it to f64
        // first would land exactly on the midpoint and round down. The official test expects up.
        assertEquals(f32(9.223373136366404E18f), unary(NumericOp.F32ConvertI64U, -0x7FFF_FF7F_FFFF_FFFFL))
        assertEquals(f32(1.8446744073709551616E19f), unary(NumericOp.F32ConvertI64U, -1))
        assertEquals(f64(1.8446744073709551616E19), unary(NumericOp.F64ConvertI64U, -1))
        assertEquals(f32(4294967295f), unary(NumericOp.F32ConvertI32U, -1))
    }

    @Test
    fun reinterpretationKeepsTheBits() {
        assertEquals(F32_CANONICAL_NAN.toLong(), unary(NumericOp.I32ReinterpretF32, F32_CANONICAL_NAN.toLong()))
        assertEquals(-1L, unary(NumericOp.F64ReinterpretI64, -1))
    }
}
