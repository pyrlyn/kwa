package kwa.binary

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

// Declared again rather than shared with the decoder: a wrong constant there must fail the tests.
private const val LEB_PAYLOAD_BITS = 7
private const val LEB_PAYLOAD_MASK = 0x7Fu
private const val LEB_CONTINUATION_BIT = 0x80
private const val HEX_RADIX = 16
private const val HEX_DIGITS_PER_BYTE = 2

/**
 * Test-side encoder. Tests build modules byte by byte so each one states exactly what it feeds
 * the decoder, including encodings no real toolchain would emit.
 */
internal object Wasm {
    const val CUSTOM = 0
    const val TYPE = 1
    const val IMPORT = 2
    const val FUNCTION = 3
    const val TABLE = 4
    const val MEMORY = 5
    const val GLOBAL = 6
    const val EXPORT = 7
    const val START = 8
    const val ELEMENT = 9
    const val CODE = 10
    const val DATA = 11
    const val DATA_COUNT = 12

    val HEADER: ByteArray = bytes(0x00, 0x61, 0x73, 0x6D, 0x01, 0x00, 0x00, 0x00)

    /** The smallest function body: no locals, then `end`. */
    val EMPTY_BODY: ByteArray = bytes(0x02, 0x00, 0x0B)

    fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    fun hex(text: String): ByteArray =
        text
            .filterNot { it.isWhitespace() }
            .chunked(HEX_DIGITS_PER_BYTE)
            .map { it.toInt(HEX_RADIX).toByte() }
            .toByteArray()

    /** Minimal unsigned LEB128. */
    fun u32(value: Int): ByteArray {
        val out = mutableListOf<Byte>()
        var rest = value.toUInt()
        do {
            val payload = (rest and LEB_PAYLOAD_MASK).toInt()
            rest = rest shr LEB_PAYLOAD_BITS
            out += (if (rest != 0u) payload or LEB_CONTINUATION_BIT else payload).toByte()
        } while (rest != 0u)
        return out.toByteArray()
    }

    fun name(text: String): ByteArray = text.encodeToByteArray().let { u32(it.size) + it }

    fun vec(vararg items: ByteArray): ByteArray = items.fold(u32(items.size)) { all, item -> all + item }

    fun section(
        id: Int,
        content: ByteArray,
    ): ByteArray = bytes(id) + u32(content.size) + content

    fun module(vararg sections: ByteArray): ByteArray = sections.fold(HEADER) { all, section -> all + section }
}

internal fun assertDecodeError(
    expected: DecodeError,
    offset: Int? = null,
    block: () -> Unit,
) {
    val failure = assertFailsWith<ModuleDecodeException> { block() }
    assertEquals(expected, failure.error, failure.message)
    if (offset != null) assertEquals(offset, failure.offset, failure.message)
}
