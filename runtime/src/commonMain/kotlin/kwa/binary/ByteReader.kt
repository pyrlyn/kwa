package kwa.binary

private const val BYTE_MASK = 0xFF

// LEB128: each byte carries seven payload bits; the top bit says another byte follows.
private const val LEB_PAYLOAD_BITS = 7
private const val LEB_PAYLOAD_MASK = 0x7F
private const val LEB_CONTINUATION_BIT = 0x80

private const val S33_BITS = 33

private const val HEX_RADIX = 16
private const val HEX_BYTE_DIGITS = 2

internal fun hex(byte: Int): String = "0x" + byte.toString(HEX_RADIX).padStart(HEX_BYTE_DIGITS, '0')

/**
 * A cursor over `bytes[position, limit)`. Every read is bounds-checked against [limit], so a
 * reader made by [slice] cannot leave its section even when the enclosing input is longer.
 */
internal class ByteReader(
    private val bytes: ByteArray,
    private var position: Int = 0,
    private val limit: Int = bytes.size,
) {
    val offset: Int get() = position
    val remaining: Int get() = limit - position
    val isAtEnd: Boolean get() = position == limit

    fun fail(
        error: DecodeError,
        detail: String,
        at: Int = position,
    ): Nothing = throw ModuleDecodeException(error, at, detail)

    private fun need(
        count: Int,
        what: String,
    ) {
        if (count > remaining) {
            fail(DecodeError.UnexpectedEnd, "unexpected end: $what needs $count bytes, $remaining left", limit)
        }
    }

    /** The next byte as an unsigned value. */
    fun readByte(): Int {
        need(1, "a byte")
        return bytes[position++].toInt() and BYTE_MASK
    }

    /** The next byte as an unsigned value, without moving past it. */
    fun peekByte(): Int {
        need(1, "a byte")
        return bytes[position].toInt() and BYTE_MASK
    }

    fun readBytes(count: Int): ByteArray {
        need(count, "a byte sequence")
        return bytes.copyOfRange(position, position + count).also { position += count }
    }

    /** A reader over the next [length] bytes; this reader moves past them. */
    fun slice(length: Int): ByteReader {
        need(length, "a nested block")
        return ByteReader(bytes, position, position + length).also { position += length }
    }

    fun readU32(): UInt = readUnsignedLeb(UInt.SIZE_BITS).toUInt()

    fun readS32(): Int = readSignedLeb(Int.SIZE_BITS).toInt()

    fun readS64(): Long = readSignedLeb(Long.SIZE_BITS)

    /** A block type's type index: a u32 stored as a signed number so it cannot collide with a value type byte. */
    fun readS33(): Long = readSignedLeb(S33_BITS)

    /**
     * A u32 that counts items or bytes still to be read from this reader. Every item takes at
     * least one byte, so a count above [remaining] is malformed; rejecting it here keeps a hostile
     * count from driving an allocation.
     */
    fun readCount(what: String): Int {
        val start = position
        val count = readU32()
        if (count > remaining.toUInt()) {
            val detail = "unexpected end: $what is $count, but only $remaining bytes are left"
            fail(DecodeError.UnexpectedEnd, detail, start)
        }
        return count.toInt()
    }

    fun readFixedU32(): UInt = readLittleEndian(UInt.SIZE_BYTES).toUInt()

    fun readF32Bits(): Int = readLittleEndian(Float.SIZE_BYTES).toInt()

    fun readF64Bits(): Long = readLittleEndian(Double.SIZE_BYTES)

    /** A length-prefixed name. The format requires well-formed UTF-8. */
    fun readName(): String {
        val length = readCount("name length")
        val start = position
        val encoded = readBytes(length)
        return try {
            encoded.decodeToString(throwOnInvalidSequence = true)
        } catch (malformed: CharacterCodingException) {
            fail(DecodeError.InvalidUtf8, "malformed UTF-8 in a name: ${malformed.message}", start)
        }
    }

    private fun readLittleEndian(byteCount: Int): Long {
        need(byteCount, "a fixed-width value")
        var value = 0L
        for (index in 0 until byteCount) {
            value = value or (readByte().toLong() shl (index * Byte.SIZE_BITS))
        }
        return value
    }

    private fun readUnsignedLeb(bits: Int): ULong {
        val start = position
        var result = 0UL
        var shift = 0
        while (true) {
            val byte = readByte()
            val payload = byte and LEB_PAYLOAD_MASK
            val more = byte and LEB_CONTINUATION_BIT != 0
            val bitsLeft = bits - shift
            if (more && bitsLeft <= LEB_PAYLOAD_BITS) {
                fail(DecodeError.IntegerTooLong, "integer representation too long for $bits bits", start)
            }
            if (bitsLeft < LEB_PAYLOAD_BITS && payload ushr bitsLeft != 0) {
                fail(DecodeError.IntegerTooLarge, "integer too large for $bits bits", start)
            }
            result = result or (payload.toULong() shl shift)
            if (!more) return result
            shift += LEB_PAYLOAD_BITS
        }
    }

    private fun readSignedLeb(bits: Int): Long {
        val start = position
        var result = 0L
        var shift = 0
        while (true) {
            val byte = readByte()
            val payload = byte and LEB_PAYLOAD_MASK
            val more = byte and LEB_CONTINUATION_BIT != 0
            val bitsLeft = bits - shift
            if (more && bitsLeft <= LEB_PAYLOAD_BITS) {
                fail(DecodeError.IntegerTooLong, "integer representation too long for $bits bits", start)
            }
            if (bitsLeft < LEB_PAYLOAD_BITS) {
                // The last byte holds the sign bit and bits the type has no room for; those must repeat the sign.
                val negative = (payload ushr (bitsLeft - 1)) and 1 == 1
                val unused = payload ushr bitsLeft
                val expected = if (negative) LEB_PAYLOAD_MASK ushr bitsLeft else 0
                if (unused != expected) fail(DecodeError.IntegerTooLarge, "integer too large for $bits bits", start)
            }
            result = result or (payload.toLong() shl shift)
            shift += LEB_PAYLOAD_BITS
            if (!more) {
                val negative = (payload ushr (LEB_PAYLOAD_BITS - 1)) and 1 == 1
                return if (negative && shift < Long.SIZE_BITS) result or (-1L shl shift) else result
            }
        }
    }
}
