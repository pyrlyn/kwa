package kwa.execution

import kwa.module.LaneOp
import kwa.module.LaneOperation
import kwa.module.NumericOp
import kwa.module.VectorLoadKind
import kwa.module.VectorLoadOp
import kwa.module.VectorOp
import kwa.module.VectorShape

// The vector instructions, lane by lane in plain Kotlin (decision 0010). A `v128` value is two
// 64-bit halves: lane 0 is in the low bits of the low half. Most operators treat the halves alike,
// so they are written for one half and run twice.

private const val HALF_BITS = Long.SIZE_BITS
private const val QUARTER_BITS = Int.SIZE_BITS
private const val HALF_BYTES = Long.SIZE_BYTES
private const val BYTE_BITS = 8
private const val BYTE_MASK = 0xFFL
private const val VECTOR_BYTES = 16
private const val ALL_ONES = -1L

/** Q15 numbers have 15 fraction bits; half of the last one rounds the product. */
private const val Q15_FRACTION_BITS = 15
private const val Q15_ROUNDING = 1L shl (Q15_FRACTION_BITS - 1)

private fun laneMask(bits: Int): Long = if (bits == HALF_BITS) ALL_ONES else (1L shl bits) - 1

/** The low [bits] bits of [lane], sign-extended. */
private fun signed(
    lane: Long,
    bits: Int,
): Long = (lane shl (HALF_BITS - bits)) shr (HALF_BITS - bits)

/** The low [bits] bits of [lane], zero-extended. */
private fun unsigned(
    lane: Long,
    bits: Int,
): Long = lane and laneMask(bits)

/** Applies [operation] to each pair of lanes of [a] and [b]; what is above the lane in a word is garbage on both sides. */
private inline fun mapLanes(
    bits: Int,
    a: Long,
    b: Long,
    operation: (Long, Long) -> Long,
): Long {
    val mask = laneMask(bits)
    var result = 0L
    var shift = 0
    while (shift < HALF_BITS) {
        result = result or ((operation(a ushr shift, b ushr shift) and mask) shl shift)
        shift += bits
    }
    return result
}

private inline fun mapSigned(
    bits: Int,
    a: Long,
    b: Long,
    operation: (Long, Long) -> Long,
): Long = mapLanes(bits, a, b) { x, y -> operation(signed(x, bits), signed(y, bits)) }

private inline fun mapUnsigned(
    bits: Int,
    a: Long,
    b: Long,
    operation: (Long, Long) -> Long,
): Long = mapLanes(bits, a, b) { x, y -> operation(unsigned(x, bits), unsigned(y, bits)) }

/** What a comparison leaves in a lane: every bit set, or none. */
private fun Boolean.lane(): Long = if (this) ALL_ONES else 0L

private fun clampSigned(
    value: Long,
    bits: Int,
): Long = value.coerceIn(-(1L shl (bits - 1)), (1L shl (bits - 1)) - 1)

private fun clampUnsigned(
    value: Long,
    bits: Int,
): Long = value.coerceIn(0L, laneMask(bits))

/** Widens the lanes of [bits] bits in the low 32 bits of [part] to twice their width. */
private fun widen(
    part: Long,
    bits: Int,
    signed: Boolean,
): Long {
    val mask = laneMask(bits * 2)
    var result = 0L
    var from = 0
    while (from < QUARTER_BITS) {
        val lane = if (signed) signed(part ushr from, bits) else unsigned(part ushr from, bits)
        result = result or ((lane and mask) shl (from * 2))
        from += bits
    }
    return result
}

/** Saturates the signed lanes of [half], twice as wide as [bits], into 32 bits. */
private inline fun narrow(
    half: Long,
    bits: Int,
    clamp: (Long, Int) -> Long,
): Long {
    var result = 0L
    var to = 0
    while (to < QUARTER_BITS) {
        result = result or ((clamp(signed(half ushr (to * 2), bits * 2), bits) and laneMask(bits)) shl to)
        to += bits
    }
    return result
}

private fun splat(
    value: Long,
    bits: Int,
): Long {
    var result = value and laneMask(bits)
    var filled = bits
    while (filled < HALF_BITS) {
        result = result or (result shl filled)
        filled *= 2
    }
    return result
}

/** Whether no lane of [half] is zero. */
private fun allLanesSet(
    half: Long,
    bits: Int,
): Boolean {
    var shift = 0
    while (shift < HALF_BITS) {
        if (unsigned(half ushr shift, bits) == 0L) return false
        shift += bits
    }
    return true
}

/** The top bit of each lane of [half], lane 0 first. */
private fun signBits(
    half: Long,
    bits: Int,
): Long {
    var result = 0L
    var lane = 0
    while (lane * bits < HALF_BITS) {
        result = result or (((half ushr (lane * bits + bits - 1)) and 1L) shl lane)
        lane++
    }
    return result
}

/** Byte [index] of a vector; an index past the last byte gives zero, as `i8x16.swizzle` asks. */
private fun byteAt(
    low: Long,
    high: Long,
    index: Int,
): Long =
    when {
        index < HALF_BYTES -> (low ushr (index * BYTE_BITS)) and BYTE_MASK
        index < VECTOR_BYTES -> (high ushr ((index - HALF_BYTES) * BYTE_BITS)) and BYTE_MASK
        else -> 0L
    }

/** Picks eight bytes of a vector by the indices in the bytes of [indices]. */
private fun swizzle(
    low: Long,
    high: Long,
    indices: Long,
): Long = mapUnsigned(BYTE_BITS, indices, 0L) { index, _ -> byteAt(low, high, index.toInt()) }

/** Picks eight bytes of the 32 of two vectors by the indices in the bytes of [indices]. */
private fun shuffle(
    firstLow: Long,
    firstHigh: Long,
    secondLow: Long,
    secondHigh: Long,
    indices: Long,
): Long =
    mapUnsigned(BYTE_BITS, indices, 0L) { index, _ ->
        val at = index.toInt()
        if (at < VECTOR_BYTES) byteAt(firstLow, firstHigh, at) else byteAt(secondLow, secondHigh, at - VECTOR_BYTES)
    }

private fun VectorOp.scalarOp(): NumericOp = checkNotNull(scalar) { "$mnemonic has no scalar operator" }

/** An operator that computes each half of its result from the same halves of its operands. */
@Suppress("CyclomaticComplexMethod")
private fun half(
    op: VectorOp,
    a: Long,
    b: Long,
): Long {
    val bits = op.laneBits
    val part = bits / 2
    return when (op.operation) {
        LaneOperation.NOT -> a.inv()
        LaneOperation.AND -> a and b
        LaneOperation.ANDNOT -> a and b.inv()
        LaneOperation.OR -> a or b
        LaneOperation.XOR -> a xor b
        LaneOperation.EQ -> mapUnsigned(bits, a, b) { x, y -> (x == y).lane() }
        LaneOperation.NE -> mapUnsigned(bits, a, b) { x, y -> (x != y).lane() }
        LaneOperation.LT_S -> mapSigned(bits, a, b) { x, y -> (x < y).lane() }
        LaneOperation.LT_U -> mapUnsigned(bits, a, b) { x, y -> (x < y).lane() }
        LaneOperation.GT_S -> mapSigned(bits, a, b) { x, y -> (x > y).lane() }
        LaneOperation.GT_U -> mapUnsigned(bits, a, b) { x, y -> (x > y).lane() }
        LaneOperation.LE_S -> mapSigned(bits, a, b) { x, y -> (x <= y).lane() }
        LaneOperation.LE_U -> mapUnsigned(bits, a, b) { x, y -> (x <= y).lane() }
        LaneOperation.GE_S -> mapSigned(bits, a, b) { x, y -> (x >= y).lane() }
        LaneOperation.GE_U -> mapUnsigned(bits, a, b) { x, y -> (x >= y).lane() }
        LaneOperation.ABS -> mapSigned(bits, a, a) { x, _ -> if (x < 0) -x else x }
        LaneOperation.NEG -> mapLanes(bits, a, a) { x, _ -> -x }
        LaneOperation.POPCNT -> mapUnsigned(bits, a, a) { x, _ -> x.countOneBits().toLong() }
        LaneOperation.SHL -> mapLanes(bits, a, a) { x, _ -> x shl (b.toInt() and (bits - 1)) }
        LaneOperation.SHR_S -> mapSigned(bits, a, a) { x, _ -> x shr (b.toInt() and (bits - 1)) }
        LaneOperation.SHR_U -> mapUnsigned(bits, a, a) { x, _ -> x ushr (b.toInt() and (bits - 1)) }
        LaneOperation.ADD -> mapLanes(bits, a, b) { x, y -> x + y }
        LaneOperation.ADD_SAT_S -> mapSigned(bits, a, b) { x, y -> clampSigned(x + y, bits) }
        LaneOperation.ADD_SAT_U -> mapUnsigned(bits, a, b) { x, y -> clampUnsigned(x + y, bits) }
        LaneOperation.SUB -> mapLanes(bits, a, b) { x, y -> x - y }
        LaneOperation.SUB_SAT_S -> mapSigned(bits, a, b) { x, y -> clampSigned(x - y, bits) }
        LaneOperation.SUB_SAT_U -> mapUnsigned(bits, a, b) { x, y -> clampUnsigned(x - y, bits) }
        LaneOperation.MUL -> mapLanes(bits, a, b) { x, y -> x * y }
        LaneOperation.MIN_S -> mapSigned(bits, a, b) { x, y -> minOf(x, y) }
        LaneOperation.MIN_U -> mapUnsigned(bits, a, b) { x, y -> minOf(x, y) }
        LaneOperation.MAX_S -> mapSigned(bits, a, b) { x, y -> maxOf(x, y) }
        LaneOperation.MAX_U -> mapUnsigned(bits, a, b) { x, y -> maxOf(x, y) }
        LaneOperation.AVGR_U -> mapUnsigned(bits, a, b) { x, y -> (x + y + 1) ushr 1 }
        LaneOperation.Q15MULR_SAT_S ->
            mapSigned(bits, a, b) { x, y -> clampSigned((x * y + Q15_ROUNDING) shr Q15_FRACTION_BITS, bits) }
        LaneOperation.EXTADD_S -> mapLanes(bits, a, a) { x, _ -> signed(x, part) + signed(x ushr part, part) }
        LaneOperation.EXTADD_U -> mapLanes(bits, a, a) { x, _ -> unsigned(x, part) + unsigned(x ushr part, part) }
        LaneOperation.DOT_S ->
            mapLanes(bits, a, b) { x, y ->
                signed(x, part) * signed(y, part) + signed(x ushr part, part) * signed(y ushr part, part)
            }
        LaneOperation.NUMERIC -> {
            val scalar = op.scalarOp()
            if (op.shape == VectorShape.UNARY) {
                mapUnsigned(bits, a, a) { x, _ -> unary(scalar, x) }
            } else {
                mapUnsigned(bits, a, b) { x, y -> binary(scalar, x, y) }
            }
        }
        LaneOperation.FLOAT_COMPARE -> {
            val scalar = op.scalarOp()
            mapUnsigned(bits, a, b) { x, y -> -binary(scalar, x, y) }
        }
        LaneOperation.PMIN -> {
            val less = op.scalarOp()
            mapUnsigned(bits, a, b) { x, y -> if (binary(less, y, x) != 0L) y else x }
        }
        LaneOperation.PMAX -> {
            val less = op.scalarOp()
            mapUnsigned(bits, a, b) { x, y -> if (binary(less, x, y) != 0L) y else x }
        }
        else -> throw IllegalStateException("${op.mnemonic} does not work on the halves separately")
    }
}

/**
 * Runs [op] on the registers [a], [b] and [c] and writes its result to register [to]. The
 * registers are positions in [low] and [high], the two halves of the value stack; a scalar
 * lives in [low] alone. An operand the operator does not have may be any register.
 */
@Suppress("CyclomaticComplexMethod", "LongParameterList")
internal fun executeVector(
    op: VectorOp,
    low: LongArray,
    high: LongArray,
    to: Int,
    a: Int,
    b: Int,
    c: Int,
) {
    val bits = op.laneBits
    val aLow = low[a]
    val aHigh = high[a]
    val bLow = low[b]
    val bHigh = high[b]

    fun result(
        resultLow: Long,
        resultHigh: Long,
    ) {
        low[to] = resultLow
        high[to] = resultHigh
    }

    fun extend(
        half: Long,
        signed: Boolean,
    ) = result(widen(half, bits / 2, signed), widen(half ushr QUARTER_BITS, bits / 2, signed))

    fun multiplyExtended(
        x: Long,
        y: Long,
        signed: Boolean,
    ) {
        fun product(shift: Int) =
            mapLanes(bits, widen(x ushr shift, bits / 2, signed), widen(y ushr shift, bits / 2, signed)) { p, q -> p * q }
        result(product(0), product(QUARTER_BITS))
    }

    when (op.operation) {
        LaneOperation.SPLAT -> splat(aLow, bits).let { result(it, it) }
        LaneOperation.BITSELECT ->
            result((aLow and low[c]) or (bLow and low[c].inv()), (aHigh and high[c]) or (bHigh and high[c].inv()))
        LaneOperation.ANY_TRUE -> low[to] = if (aLow or aHigh != 0L) 1L else 0L
        LaneOperation.ALL_TRUE -> low[to] = if (allLanesSet(aLow, bits) && allLanesSet(aHigh, bits)) 1L else 0L
        LaneOperation.BITMASK -> low[to] = signBits(aLow, bits) or (signBits(aHigh, bits) shl (HALF_BITS / bits))
        LaneOperation.SWIZZLE -> result(swizzle(aLow, aHigh, bLow), swizzle(aLow, aHigh, bHigh))
        LaneOperation.NARROW_S ->
            result(
                narrow(aLow, bits, ::clampSigned) or (narrow(aHigh, bits, ::clampSigned) shl QUARTER_BITS),
                narrow(bLow, bits, ::clampSigned) or (narrow(bHigh, bits, ::clampSigned) shl QUARTER_BITS),
            )
        LaneOperation.NARROW_U ->
            result(
                narrow(aLow, bits, ::clampUnsigned) or (narrow(aHigh, bits, ::clampUnsigned) shl QUARTER_BITS),
                narrow(bLow, bits, ::clampUnsigned) or (narrow(bHigh, bits, ::clampUnsigned) shl QUARTER_BITS),
            )
        LaneOperation.EXTEND_LOW_S -> extend(aLow, signed = true)
        LaneOperation.EXTEND_LOW_U -> extend(aLow, signed = false)
        LaneOperation.EXTEND_HIGH_S -> extend(aHigh, signed = true)
        LaneOperation.EXTEND_HIGH_U -> extend(aHigh, signed = false)
        LaneOperation.EXTMUL_LOW_S -> multiplyExtended(aLow, bLow, signed = true)
        LaneOperation.EXTMUL_LOW_U -> multiplyExtended(aLow, bLow, signed = false)
        LaneOperation.EXTMUL_HIGH_S -> multiplyExtended(aHigh, bHigh, signed = true)
        LaneOperation.EXTMUL_HIGH_U -> multiplyExtended(aHigh, bHigh, signed = false)
        LaneOperation.NUMERIC_LOW -> {
            val scalar = op.scalarOp()
            result(unary(scalar, aLow and U32_MASK), unary(scalar, aLow ushr QUARTER_BITS))
        }
        LaneOperation.NUMERIC_ZERO -> {
            val scalar = op.scalarOp()
            result((unary(scalar, aLow) and U32_MASK) or (unary(scalar, aHigh) shl QUARTER_BITS), 0L)
        }
        // A shift amount is one scalar for both halves.
        LaneOperation.SHL, LaneOperation.SHR_S, LaneOperation.SHR_U -> result(half(op, aLow, bLow), half(op, aHigh, bLow))
        else -> result(half(op, aLow, bLow), half(op, aHigh, bHigh))
    }
}

/** `i8x16.shuffle` of the registers [a] and [b], with the sixteen indices in [indicesLow] and [indicesHigh]. */
@Suppress("LongParameterList")
internal fun executeShuffle(
    low: LongArray,
    high: LongArray,
    to: Int,
    a: Int,
    b: Int,
    indicesLow: Long,
    indicesHigh: Long,
) {
    val resultLow = shuffle(low[a], high[a], low[b], high[b], indicesLow)
    val resultHigh = shuffle(low[a], high[a], low[b], high[b], indicesHigh)
    low[to] = resultLow
    high[to] = resultHigh
}

/** Lane [lane] of [bits] bits of the vector ([low], [high]), zero-extended. */
internal fun extractLane(
    low: Long,
    high: Long,
    bits: Int,
    lane: Int,
): Long {
    val at = lane * bits
    return unsigned(if (at < HALF_BITS) low ushr at else high ushr (at - HALF_BITS), bits)
}

/** [half] with the [bits] bits at [at] replaced by the low bits of [value]. */
private fun replaceBits(
    half: Long,
    bits: Int,
    at: Int,
    value: Long,
): Long = (half and (laneMask(bits) shl at).inv()) or ((value and laneMask(bits)) shl at)

/** Writes the vector in register [source] to register [to] with lane [lane] of [bits] bits replaced by [value]. */
@Suppress("LongParameterList")
internal fun replaceLane(
    low: LongArray,
    high: LongArray,
    to: Int,
    source: Int,
    bits: Int,
    lane: Int,
    value: Long,
) {
    val at = lane * bits
    val inLow = at < HALF_BITS
    val resultLow = if (inLow) replaceBits(low[source], bits, at, value) else low[source]
    val resultHigh = if (inLow) high[source] else replaceBits(high[source], bits, at - HALF_BITS, value)
    low[to] = resultLow
    high[to] = resultHigh
}

/** The slot value of an extracted lane. */
internal fun laneSlot(
    op: LaneOp,
    lane: Long,
): Long =
    when {
        op.signed -> signed(lane, op.laneBits)
        op.laneBits == Int.SIZE_BITS -> lane.toInt().toLong()
        else -> lane
    }

/** Fills register [to] from the up to eight bytes [raw] that [op] read; not for a full 16-byte load. */
internal fun executeVectorLoad(
    op: VectorLoadOp,
    low: LongArray,
    high: LongArray,
    to: Int,
    raw: Long,
) {
    when (op.kind) {
        VectorLoadKind.EXTEND_S, VectorLoadKind.EXTEND_U -> {
            val signed = op.kind == VectorLoadKind.EXTEND_S
            low[to] = widen(raw, op.laneBits, signed)
            high[to] = widen(raw ushr QUARTER_BITS, op.laneBits, signed)
        }
        VectorLoadKind.SPLAT -> {
            low[to] = splat(raw, op.laneBits)
            high[to] = low[to]
        }
        VectorLoadKind.ZERO -> {
            low[to] = raw
            high[to] = 0L
        }
        VectorLoadKind.FULL -> throw IllegalStateException("a full load reads both halves")
    }
}
