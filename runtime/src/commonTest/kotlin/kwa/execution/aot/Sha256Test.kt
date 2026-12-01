package kwa.execution.aot

import kotlin.test.Test
import kotlin.test.assertEquals

private const val HEX_RADIX = 16
private const val HEX_DIGITS_PER_BYTE = 2
private const val BYTE_MASK = 0xFF

private fun hexOf(bytes: ByteArray): String =
    bytes.joinToString("") { (it.toInt() and BYTE_MASK).toString(HEX_RADIX).padStart(HEX_DIGITS_PER_BYTE, '0') }

class Sha256Test {
    // The test vectors of FIPS 180-4 and NIST's examples.

    @Test
    fun emptyInput() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", hexOf(sha256(ByteArray(0))))
    }

    @Test
    fun oneBlock() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            hexOf(sha256("abc".encodeToByteArray())),
        )
    }

    @Test
    fun paddingSpillsIntoASecondBlock() {
        // 56 bytes: the length no longer fits into the first block.
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            hexOf(sha256("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray())),
        )
    }

    @Test
    fun manyBlocks() {
        assertEquals(
            "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0",
            hexOf(sha256(ByteArray(1_000_000) { 'a'.code.toByte() })),
        )
    }
}
