package kwa.binary

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ByteReaderTest {
    private fun reader(vararg values: Int) = ByteReader(Wasm.bytes(*values))

    @Test
    fun u32DecodesEveryLength() {
        assertEquals(0u, reader(0x00).readU32())
        assertEquals(127u, reader(0x7F).readU32())
        assertEquals(128u, reader(0x80, 0x01).readU32())
        assertEquals(624485u, reader(0xE5, 0x8E, 0x26).readU32())
        assertEquals(UInt.MAX_VALUE, reader(0xFF, 0xFF, 0xFF, 0xFF, 0x0F).readU32())
    }

    @Test
    fun u32AcceptsPaddedEncodings() {
        // The spec allows trailing zero groups as long as the byte limit holds.
        assertEquals(0u, reader(0x80, 0x00).readU32())
        assertEquals(3u, reader(0x83, 0x80, 0x80, 0x80, 0x00).readU32())
    }

    @Test
    fun u32RejectsSixBytes() {
        assertDecodeError(DecodeError.IntegerTooLong, offset = 0) {
            reader(0x80, 0x80, 0x80, 0x80, 0x80, 0x00).readU32()
        }
    }

    @Test
    fun u32RejectsBitsAbove32() {
        assertDecodeError(DecodeError.IntegerTooLarge, offset = 0) { reader(0xFF, 0xFF, 0xFF, 0xFF, 0x1F).readU32() }
    }

    @Test
    fun u32RejectsTruncatedInput() {
        assertDecodeError(DecodeError.UnexpectedEnd, offset = 1) { reader(0x80).readU32() }
        assertDecodeError(DecodeError.UnexpectedEnd, offset = 0) { reader().readU32() }
    }

    @Test
    fun s32DecodesBothSigns() {
        assertEquals(0, reader(0x00).readS32())
        assertEquals(-1, reader(0x7F).readS32())
        assertEquals(63, reader(0x3F).readS32())
        assertEquals(-64, reader(0x40).readS32())
        assertEquals(64, reader(0xC0, 0x00).readS32())
        assertEquals(-123456, reader(0xC0, 0xBB, 0x78).readS32())
        assertEquals(Int.MAX_VALUE, reader(0xFF, 0xFF, 0xFF, 0xFF, 0x07).readS32())
        assertEquals(Int.MIN_VALUE, reader(0x80, 0x80, 0x80, 0x80, 0x78).readS32())
    }

    @Test
    fun s32RejectsUnusedBitsThatAreNotSignExtension() {
        assertDecodeError(DecodeError.IntegerTooLarge) { reader(0xFF, 0xFF, 0xFF, 0xFF, 0x0F).readS32() }
        assertDecodeError(DecodeError.IntegerTooLarge) { reader(0x80, 0x80, 0x80, 0x80, 0x70).readS32() }
        assertDecodeError(DecodeError.IntegerTooLong) { reader(0x80, 0x80, 0x80, 0x80, 0x80, 0x00).readS32() }
    }

    @Test
    fun s64DecodesTheFullRange() {
        assertEquals(42L, reader(0x2A).readS64())
        assertEquals(-1L, reader(0x7F).readS64())
        assertEquals(
            Long.MAX_VALUE,
            reader(0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x00).readS64(),
        )
        assertEquals(
            Long.MIN_VALUE,
            reader(0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x7F).readS64(),
        )
    }

    @Test
    fun s64RejectsOverflow() {
        assertDecodeError(DecodeError.IntegerTooLarge) {
            reader(0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x01).readS64()
        }
        assertDecodeError(DecodeError.IntegerTooLong) {
            reader(0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x00).readS64()
        }
    }

    @Test
    fun fixedWidthValuesAreLittleEndian() {
        assertEquals(1.5f.toRawBits(), reader(0x00, 0x00, 0xC0, 0x3F).readF32Bits())
        assertEquals((-2.0).toRawBits(), reader(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xC0).readF64Bits())
        assertDecodeError(DecodeError.UnexpectedEnd) { reader(0x00, 0x00, 0xC0).readF32Bits() }
    }

    @Test
    fun nameDecodesUtf8() {
        val text = "héllo ✓ 😀"
        assertEquals(text, ByteReader(Wasm.name(text)).readName())
        assertEquals("", reader(0x00).readName())
    }

    @Test
    fun nameRejectsMalformedUtf8() {
        val malformed =
            listOf(
                Wasm.bytes(0x80), // lone continuation byte
                Wasm.bytes(0xC3), // truncated two-byte sequence
                Wasm.bytes(0xC0, 0x80), // overlong encoding of U+0000
                Wasm.bytes(0xE0, 0x80, 0x80), // overlong three-byte sequence
                Wasm.bytes(0xED, 0xA0, 0x80), // UTF-16 surrogate U+D800
                Wasm.bytes(0xF4, 0x90, 0x80, 0x80), // above U+10FFFF
                Wasm.bytes(0xFF),
            )
        for (sequence in malformed) {
            assertDecodeError(DecodeError.InvalidUtf8, offset = 1) {
                ByteReader(Wasm.u32(sequence.size) + sequence).readName()
            }
        }
    }

    @Test
    fun nameLongerThanTheInputIsRejectedBeforeAllocating() {
        assertDecodeError(DecodeError.UnexpectedEnd) { reader(0xFF, 0xFF, 0xFF, 0xFF, 0x0F, 0x61).readName() }
    }

    @Test
    fun sliceIsBoundedAndAdvancesTheParent() {
        val parent = reader(0x01, 0x02, 0x03)
        val slice = parent.slice(2)
        assertEquals(0x01, slice.readByte())
        assertEquals(0x02, slice.readByte())
        assertTrue(slice.isAtEnd)
        assertDecodeError(DecodeError.UnexpectedEnd, offset = 2) { slice.readByte() }
        assertEquals(0x03, parent.readByte())
        assertTrue(parent.isAtEnd)
    }
}
