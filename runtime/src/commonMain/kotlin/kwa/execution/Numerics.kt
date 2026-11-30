package kwa.execution

import kwa.module.NumericOp
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.round
import kotlin.math.sqrt
import kotlin.math.truncate

// The numeric operators on slot values. An i32 or an f32 occupies a slot as its 32 bits,
// sign-extended (`Int.toLong()`); an i64 or an f64 as its 64 bits. Floats travel as raw bits, so
// the operators that only touch the sign (abs, neg, copysign) keep NaN payloads, as the
// specification requires.

private const val TRUE = 1L
private const val FALSE = 0L

private const val I32_SHIFT_MASK = 31
private const val I64_SHIFT_MASK = 63
private const val F32_SIGN_BIT = Int.MIN_VALUE
private const val F64_SIGN_BIT = Long.MIN_VALUE

// Bounds for the float-to-integer truncations: the first value past each end of the range. They
// are powers of two, so every float type holds them exactly.
private const val TWO_POW_31_F = 2147483648f
private const val TWO_POW_32_F = 4294967296f
private const val TWO_POW_63_F = 9.223372036854775808E18f
private const val TWO_POW_64_F = 1.8446744073709551616E19f
private const val TWO_POW_31_D = 2147483648.0
private const val TWO_POW_32_D = 4294967296.0
private const val TWO_POW_63_D = 9.223372036854775808E18
private const val TWO_POW_64_D = 1.8446744073709551616E19

/** -2^31 - 1, the first f64 below the i32 range (f64 represents it exactly). */
private const val I32_MIN_MINUS_ONE_D = -2147483649.0
private const val UNSIGNED_LOWER_EXCLUSIVE_F = -1f
private const val UNSIGNED_LOWER_EXCLUSIVE_D = -1.0

/** Undoes the halving of a u64 that does not fit in a signed conversion. */
private const val HALVING_UNDONE_F = 2f
private const val HALVING_UNDONE_D = 2.0

private fun Boolean.slot(): Long = if (this) TRUE else FALSE

private fun Long.i32(): Int = toInt()

private fun Long.f32(): Float = Float.fromBits(toInt())

private fun Long.f64(): Double = Double.fromBits(this)

private fun Int.slot(): Long = toLong()

private fun Float.slot(): Long = toRawBits().toLong()

private fun Double.slot(): Long = toRawBits()

private fun Long.u32(): Long = this and U32_MASK

/**
 * A rounding function applied the way the specification wants: a NaN operand gives a quiet NaN.
 * The library functions return a NaN operand as it is, signaling bit included; adding it to
 * itself quiets it and keeps the payload.
 */
private inline fun rounded(
    x: Float,
    round: (Float) -> Float,
): Float = if (x.isNaN()) x + x else round(x)

private inline fun rounded(
    x: Double,
    round: (Double) -> Double,
): Double = if (x.isNaN()) x + x else round(x)

/** A unary operator: tests and conversions included. */
internal fun unary(
    op: NumericOp,
    x: Long,
): Long =
    when (op) {
        NumericOp.I32Eqz -> {
            (x.i32() == 0).slot()
        }

        NumericOp.I64Eqz -> {
            (x == 0L).slot()
        }

        NumericOp.I32Clz -> {
            x.i32().countLeadingZeroBits().slot()
        }

        NumericOp.I32Ctz -> {
            x.i32().countTrailingZeroBits().slot()
        }

        NumericOp.I32Popcnt -> {
            x.i32().countOneBits().slot()
        }

        NumericOp.I64Clz -> {
            x.countLeadingZeroBits().toLong()
        }

        NumericOp.I64Ctz -> {
            x.countTrailingZeroBits().toLong()
        }

        NumericOp.I64Popcnt -> {
            x.countOneBits().toLong()
        }

        NumericOp.F32Abs -> {
            (x.i32() and F32_SIGN_BIT.inv()).slot()
        }

        NumericOp.F32Neg -> {
            (x.i32() xor F32_SIGN_BIT).slot()
        }

        NumericOp.F32Ceil -> {
            rounded(x.f32(), ::ceil).slot()
        }

        NumericOp.F32Floor -> {
            rounded(x.f32(), ::floor).slot()
        }

        NumericOp.F32Trunc -> {
            rounded(x.f32(), ::truncate).slot()
        }

        NumericOp.F32Nearest -> {
            rounded(x.f32(), ::round).slot()
        }

        NumericOp.F32Sqrt -> {
            sqrt(x.f32()).slot()
        }

        NumericOp.F64Abs -> {
            x and F64_SIGN_BIT.inv()
        }

        NumericOp.F64Neg -> {
            x xor F64_SIGN_BIT
        }

        NumericOp.F64Ceil -> {
            rounded(x.f64(), ::ceil).slot()
        }

        NumericOp.F64Floor -> {
            rounded(x.f64(), ::floor).slot()
        }

        NumericOp.F64Trunc -> {
            rounded(x.f64(), ::truncate).slot()
        }

        NumericOp.F64Nearest -> {
            rounded(x.f64(), ::round).slot()
        }

        NumericOp.F64Sqrt -> {
            sqrt(x.f64()).slot()
        }

        NumericOp.I32WrapI64 -> {
            x.i32().slot()
        }

        NumericOp.I32TruncF32S -> {
            truncF32ToI32(x.f32(), signed = true).slot()
        }

        NumericOp.I32TruncF32U -> {
            truncF32ToI32(x.f32(), signed = false).slot()
        }

        NumericOp.I32TruncF64S -> {
            truncF64ToI32(x.f64(), signed = true).slot()
        }

        NumericOp.I32TruncF64U -> {
            truncF64ToI32(x.f64(), signed = false).slot()
        }

        NumericOp.I64ExtendI32S -> {
            x.i32().toLong()
        }

        NumericOp.I64ExtendI32U -> {
            x.u32()
        }

        NumericOp.I64TruncF32S -> {
            truncF32ToI64(x.f32(), signed = true)
        }

        NumericOp.I64TruncF32U -> {
            truncF32ToI64(x.f32(), signed = false)
        }

        NumericOp.I64TruncF64S -> {
            truncF64ToI64(x.f64(), signed = true)
        }

        NumericOp.I64TruncF64U -> {
            truncF64ToI64(x.f64(), signed = false)
        }

        NumericOp.F32ConvertI32S -> {
            x.i32().toFloat().slot()
        }

        NumericOp.F32ConvertI32U -> {
            x.u32().toFloat().slot()
        }

        NumericOp.F32ConvertI64S -> {
            x.toFloat().slot()
        }

        NumericOp.F32ConvertI64U -> {
            unsignedToFloat(x).slot()
        }

        NumericOp.F32DemoteF64 -> {
            x.f64().toFloat().slot()
        }

        NumericOp.F64ConvertI32S -> {
            x.i32().toDouble().slot()
        }

        NumericOp.F64ConvertI32U -> {
            x.u32().toDouble().slot()
        }

        NumericOp.F64ConvertI64S -> {
            x.toDouble().slot()
        }

        NumericOp.F64ConvertI64U -> {
            unsignedToDouble(x).slot()
        }

        NumericOp.F64PromoteF32 -> {
            x.f32().toDouble().slot()
        }

        // An f32 and an i32 occupy a slot the same way, and so do an f64 and an i64.
        NumericOp.I32ReinterpretF32, NumericOp.I64ReinterpretF64,
        NumericOp.F32ReinterpretI32, NumericOp.F64ReinterpretI64,
        -> {
            x
        }

        NumericOp.I32Extend8S -> {
            x
                .i32()
                .toByte()
                .toInt()
                .slot()
        }

        NumericOp.I32Extend16S -> {
            x
                .i32()
                .toShort()
                .toInt()
                .slot()
        }

        NumericOp.I64Extend8S -> {
            x.toByte().toLong()
        }

        NumericOp.I64Extend16S -> {
            x.toShort().toLong()
        }

        NumericOp.I64Extend32S -> {
            x.toInt().toLong()
        }

        NumericOp.I32TruncSatF32S -> {
            x.f32().toInt().slot()
        }

        NumericOp.I32TruncSatF32U -> {
            saturateF32ToU32(x.f32()).slot()
        }

        NumericOp.I32TruncSatF64S -> {
            x.f64().toInt().slot()
        }

        NumericOp.I32TruncSatF64U -> {
            saturateF64ToU32(x.f64()).slot()
        }

        NumericOp.I64TruncSatF32S -> {
            x.f32().toLong()
        }

        NumericOp.I64TruncSatF32U -> {
            saturateF32ToU64(x.f32())
        }

        NumericOp.I64TruncSatF64S -> {
            x.f64().toLong()
        }

        NumericOp.I64TruncSatF64U -> {
            saturateF64ToU64(x.f64())
        }

        else -> {
            throw IllegalArgumentException("${op.mnemonic} is not a unary operator")
        }
    }

/** A binary operator: comparisons included. [a] is the deeper operand. */
internal fun binary(
    op: NumericOp,
    a: Long,
    b: Long,
): Long =
    when (op) {
        NumericOp.I32Eq -> {
            (a.i32() == b.i32()).slot()
        }

        NumericOp.I32Ne -> {
            (a.i32() != b.i32()).slot()
        }

        NumericOp.I32LtS -> {
            (a.i32() < b.i32()).slot()
        }

        NumericOp.I32LtU -> {
            (a.u32() < b.u32()).slot()
        }

        NumericOp.I32GtS -> {
            (a.i32() > b.i32()).slot()
        }

        NumericOp.I32GtU -> {
            (a.u32() > b.u32()).slot()
        }

        NumericOp.I32LeS -> {
            (a.i32() <= b.i32()).slot()
        }

        NumericOp.I32LeU -> {
            (a.u32() <= b.u32()).slot()
        }

        NumericOp.I32GeS -> {
            (a.i32() >= b.i32()).slot()
        }

        NumericOp.I32GeU -> {
            (a.u32() >= b.u32()).slot()
        }

        NumericOp.I64Eq -> {
            (a == b).slot()
        }

        NumericOp.I64Ne -> {
            (a != b).slot()
        }

        NumericOp.I64LtS -> {
            (a < b).slot()
        }

        NumericOp.I64LtU -> {
            (a.toULong() < b.toULong()).slot()
        }

        NumericOp.I64GtS -> {
            (a > b).slot()
        }

        NumericOp.I64GtU -> {
            (a.toULong() > b.toULong()).slot()
        }

        NumericOp.I64LeS -> {
            (a <= b).slot()
        }

        NumericOp.I64LeU -> {
            (a.toULong() <= b.toULong()).slot()
        }

        NumericOp.I64GeS -> {
            (a >= b).slot()
        }

        NumericOp.I64GeU -> {
            (a.toULong() >= b.toULong()).slot()
        }

        NumericOp.F32Eq -> {
            (a.f32() == b.f32()).slot()
        }

        NumericOp.F32Ne -> {
            (a.f32() != b.f32()).slot()
        }

        NumericOp.F32Lt -> {
            (a.f32() < b.f32()).slot()
        }

        NumericOp.F32Gt -> {
            (a.f32() > b.f32()).slot()
        }

        NumericOp.F32Le -> {
            (a.f32() <= b.f32()).slot()
        }

        NumericOp.F32Ge -> {
            (a.f32() >= b.f32()).slot()
        }

        NumericOp.F64Eq -> {
            (a.f64() == b.f64()).slot()
        }

        NumericOp.F64Ne -> {
            (a.f64() != b.f64()).slot()
        }

        NumericOp.F64Lt -> {
            (a.f64() < b.f64()).slot()
        }

        NumericOp.F64Gt -> {
            (a.f64() > b.f64()).slot()
        }

        NumericOp.F64Le -> {
            (a.f64() <= b.f64()).slot()
        }

        NumericOp.F64Ge -> {
            (a.f64() >= b.f64()).slot()
        }

        NumericOp.I32Add -> {
            (a.i32() + b.i32()).slot()
        }

        NumericOp.I32Sub -> {
            (a.i32() - b.i32()).slot()
        }

        NumericOp.I32Mul -> {
            (a.i32() * b.i32()).slot()
        }

        NumericOp.I32DivS -> {
            val (x, y) = a.i32() to b.i32()
            if (y == 0) throw Trap(TrapKind.IntegerDivideByZero)
            if (x == Int.MIN_VALUE && y == -1) throw Trap(TrapKind.IntegerOverflow)
            (x / y).slot()
        }

        NumericOp.I32DivU -> {
            if (b.i32() == 0) throw Trap(TrapKind.IntegerDivideByZero)
            (a.u32() / b.u32()).toInt().slot()
        }

        NumericOp.I32RemS -> {
            val (x, y) = a.i32() to b.i32()
            if (y == 0) throw Trap(TrapKind.IntegerDivideByZero)
            if (y == -1) 0L else (x % y).slot()
        }

        NumericOp.I32RemU -> {
            if (b.i32() == 0) throw Trap(TrapKind.IntegerDivideByZero)
            (a.u32() % b.u32()).toInt().slot()
        }

        NumericOp.I32And -> {
            (a.i32() and b.i32()).slot()
        }

        NumericOp.I32Or -> {
            (a.i32() or b.i32()).slot()
        }

        NumericOp.I32Xor -> {
            (a.i32() xor b.i32()).slot()
        }

        NumericOp.I32Shl -> {
            (a.i32() shl (b.i32() and I32_SHIFT_MASK)).slot()
        }

        NumericOp.I32ShrS -> {
            (a.i32() shr (b.i32() and I32_SHIFT_MASK)).slot()
        }

        NumericOp.I32ShrU -> {
            (a.i32() ushr (b.i32() and I32_SHIFT_MASK)).slot()
        }

        NumericOp.I32Rotl -> {
            a.i32().rotateLeft(b.i32() and I32_SHIFT_MASK).slot()
        }

        NumericOp.I32Rotr -> {
            a.i32().rotateRight(b.i32() and I32_SHIFT_MASK).slot()
        }

        NumericOp.I64Add -> {
            a + b
        }

        NumericOp.I64Sub -> {
            a - b
        }

        NumericOp.I64Mul -> {
            a * b
        }

        NumericOp.I64DivS -> {
            if (b == 0L) throw Trap(TrapKind.IntegerDivideByZero)
            if (a == Long.MIN_VALUE && b == -1L) throw Trap(TrapKind.IntegerOverflow)
            a / b
        }

        NumericOp.I64DivU -> {
            if (b == 0L) throw Trap(TrapKind.IntegerDivideByZero)
            (a.toULong() / b.toULong()).toLong()
        }

        NumericOp.I64RemS -> {
            if (b == 0L) throw Trap(TrapKind.IntegerDivideByZero)
            if (b == -1L) 0L else a % b
        }

        NumericOp.I64RemU -> {
            if (b == 0L) throw Trap(TrapKind.IntegerDivideByZero)
            (a.toULong() % b.toULong()).toLong()
        }

        NumericOp.I64And -> {
            a and b
        }

        NumericOp.I64Or -> {
            a or b
        }

        NumericOp.I64Xor -> {
            a xor b
        }

        NumericOp.I64Shl -> {
            a shl (b.toInt() and I64_SHIFT_MASK)
        }

        NumericOp.I64ShrS -> {
            a shr (b.toInt() and I64_SHIFT_MASK)
        }

        NumericOp.I64ShrU -> {
            a ushr (b.toInt() and I64_SHIFT_MASK)
        }

        NumericOp.I64Rotl -> {
            a.rotateLeft(b.toInt() and I64_SHIFT_MASK)
        }

        NumericOp.I64Rotr -> {
            a.rotateRight(b.toInt() and I64_SHIFT_MASK)
        }

        NumericOp.F32Add -> {
            (a.f32() + b.f32()).slot()
        }

        NumericOp.F32Sub -> {
            (a.f32() - b.f32()).slot()
        }

        NumericOp.F32Mul -> {
            (a.f32() * b.f32()).slot()
        }

        NumericOp.F32Div -> {
            (a.f32() / b.f32()).slot()
        }

        NumericOp.F32Min -> {
            minF32(a.f32(), b.f32()).slot()
        }

        NumericOp.F32Max -> {
            maxF32(a.f32(), b.f32()).slot()
        }

        NumericOp.F32Copysign -> {
            ((a.i32() and F32_SIGN_BIT.inv()) or (b.i32() and F32_SIGN_BIT)).slot()
        }

        NumericOp.F64Add -> {
            (a.f64() + b.f64()).slot()
        }

        NumericOp.F64Sub -> {
            (a.f64() - b.f64()).slot()
        }

        NumericOp.F64Mul -> {
            (a.f64() * b.f64()).slot()
        }

        NumericOp.F64Div -> {
            (a.f64() / b.f64()).slot()
        }

        NumericOp.F64Min -> {
            minF64(a.f64(), b.f64()).slot()
        }

        NumericOp.F64Max -> {
            maxF64(a.f64(), b.f64()).slot()
        }

        NumericOp.F64Copysign -> {
            (a and F64_SIGN_BIT.inv()) or (b and F64_SIGN_BIT)
        }

        else -> {
            throw IllegalArgumentException("${op.mnemonic} is not a binary operator")
        }
    }

// min and max: a NaN operand gives a NaN (the sum propagates it as an arithmetic NaN), and -0 is
// below +0, which `<` does not see.

private fun minF32(
    a: Float,
    b: Float,
): Float =
    when {
        a.isNaN() || b.isNaN() -> a + b
        a == b -> Float.fromBits(a.toRawBits() or b.toRawBits())
        else -> if (a < b) a else b
    }

private fun maxF32(
    a: Float,
    b: Float,
): Float =
    when {
        a.isNaN() || b.isNaN() -> a + b
        a == b -> Float.fromBits(a.toRawBits() and b.toRawBits())
        else -> if (a > b) a else b
    }

private fun minF64(
    a: Double,
    b: Double,
): Double =
    when {
        a.isNaN() || b.isNaN() -> a + b
        a == b -> Double.fromBits(a.toRawBits() or b.toRawBits())
        else -> if (a < b) a else b
    }

private fun maxF64(
    a: Double,
    b: Double,
): Double =
    when {
        a.isNaN() || b.isNaN() -> a + b
        a == b -> Double.fromBits(a.toRawBits() and b.toRawBits())
        else -> if (a > b) a else b
    }

private fun checkConvertible(nan: Boolean) {
    if (nan) throw Trap(TrapKind.InvalidConversionToInteger)
}

private fun truncF32ToI32(
    x: Float,
    signed: Boolean,
): Int {
    checkConvertible(x.isNaN())
    val inRange =
        if (signed) {
            x >= -TWO_POW_31_F && x < TWO_POW_31_F
        } else {
            x > UNSIGNED_LOWER_EXCLUSIVE_F &&
                x < TWO_POW_32_F
        }
    if (!inRange) throw Trap(TrapKind.IntegerOverflow)
    return if (signed) x.toInt() else x.toLong().toInt()
}

private fun truncF64ToI32(
    x: Double,
    signed: Boolean,
): Int {
    checkConvertible(x.isNaN())
    val inRange =
        if (signed) {
            x > I32_MIN_MINUS_ONE_D && x < TWO_POW_31_D
        } else {
            x > UNSIGNED_LOWER_EXCLUSIVE_D &&
                x < TWO_POW_32_D
        }
    if (!inRange) throw Trap(TrapKind.IntegerOverflow)
    return if (signed) x.toInt() else x.toLong().toInt()
}

private fun truncF32ToI64(
    x: Float,
    signed: Boolean,
): Long {
    checkConvertible(x.isNaN())
    val inRange =
        if (signed) {
            x >= -TWO_POW_63_F && x < TWO_POW_63_F
        } else {
            x > UNSIGNED_LOWER_EXCLUSIVE_F &&
                x < TWO_POW_64_F
        }
    if (!inRange) throw Trap(TrapKind.IntegerOverflow)
    return if (signed) x.toLong() else f32ToU64(x)
}

private fun truncF64ToI64(
    x: Double,
    signed: Boolean,
): Long {
    checkConvertible(x.isNaN())
    val inRange =
        if (signed) {
            x >= -TWO_POW_63_D && x < TWO_POW_63_D
        } else {
            x > UNSIGNED_LOWER_EXCLUSIVE_D &&
                x < TWO_POW_64_D
        }
    if (!inRange) throw Trap(TrapKind.IntegerOverflow)
    return if (signed) x.toLong() else f64ToU64(x)
}

/** An in-range f32 (0 ≤ x < 2^64) to the bits of a u64. */
private fun f32ToU64(x: Float): Long =
    if (x <
        TWO_POW_63_F
    ) {
        x.toLong()
    } else {
        (x - TWO_POW_63_F).toLong() xor Long.MIN_VALUE
    }

private fun f64ToU64(x: Double): Long =
    if (x <
        TWO_POW_63_D
    ) {
        x.toLong()
    } else {
        (x - TWO_POW_63_D).toLong() xor Long.MIN_VALUE
    }

private fun saturateF32ToU32(x: Float): Int =
    when {
        x.isNaN() || x <= UNSIGNED_LOWER_EXCLUSIVE_F -> 0
        x >= TWO_POW_32_F -> -1
        else -> x.toLong().toInt()
    }

private fun saturateF64ToU32(x: Double): Int =
    when {
        x.isNaN() || x <= UNSIGNED_LOWER_EXCLUSIVE_D -> 0
        x >= TWO_POW_32_D -> -1
        else -> x.toLong().toInt()
    }

private fun saturateF32ToU64(x: Float): Long =
    when {
        x.isNaN() || x <= UNSIGNED_LOWER_EXCLUSIVE_F -> 0L
        x >= TWO_POW_64_F -> -1L
        else -> f32ToU64(x)
    }

private fun saturateF64ToU64(x: Double): Long =
    when {
        x.isNaN() || x <= UNSIGNED_LOWER_EXCLUSIVE_D -> 0L
        x >= TWO_POW_64_D -> -1L
        else -> f64ToU64(x)
    }

/**
 * A u64 to the nearest f32. Halving with the lost bit folded into the lowest one (round to odd)
 * keeps the single rounding of the final conversion correct.
 */
private fun unsignedToFloat(x: Long): Float =
    if (x >=
        0
    ) {
        x.toFloat()
    } else {
        ((x ushr 1) or (x and 1L)).toFloat() * HALVING_UNDONE_F
    }

private fun unsignedToDouble(x: Long): Double =
    if (x >=
        0
    ) {
        x.toDouble()
    } else {
        ((x ushr 1) or (x and 1L)).toDouble() * HALVING_UNDONE_D
    }
