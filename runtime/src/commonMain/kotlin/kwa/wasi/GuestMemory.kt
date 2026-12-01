package kwa.wasi

import kwa.execution.MemoryInstance

private const val BYTE_MASK = 0xFF
private const val SHORT_BYTES = 2
private const val INT_BYTES = 4
private const val LONG_BYTES = 8
private const val BITS_PER_BYTE = 8
private const val ADDRESS_MASK = 0xFFFF_FFFFL

/**
 * Little-endian access to a guest's linear memory at guest addresses. An access outside the
 * memory throws [WasiException] with [Errno.Fault]: WASI reports a bad pointer as an error code,
 * it does not trap. The byte array is read on every access because `memory.grow` replaces it.
 */
internal class GuestMemory(
    private val memory: MemoryInstance,
) {
    val bytes: ByteArray get() = memory.bytes

    /** The start of the range [address] + [length] as an index into [bytes]. */
    fun check(
        address: Int,
        length: Int,
    ): Int {
        val start = address.toLong() and ADDRESS_MASK
        val size = length.toLong() and ADDRESS_MASK
        if (start + size > memory.bytes.size) throw WasiException(Errno.Fault, "address $start + $size")
        return start.toInt()
    }

    fun u8(address: Int): Int = bytes[check(address, 1)].toInt() and BYTE_MASK

    fun u16(address: Int): Int {
        val at = check(address, SHORT_BYTES)
        val bytes = bytes
        return (bytes[at].toInt() and BYTE_MASK) or ((bytes[at + 1].toInt() and BYTE_MASK) shl BITS_PER_BYTE)
    }

    fun i32(address: Int): Int {
        val at = check(address, INT_BYTES)
        val bytes = bytes
        var value = 0
        for (index in INT_BYTES - 1 downTo 0) value = (value shl BITS_PER_BYTE) or (bytes[at + index].toInt() and BYTE_MASK)
        return value
    }

    fun i64(address: Int): Long {
        val at = check(address, LONG_BYTES)
        val bytes = bytes
        var value = 0L
        for (index in LONG_BYTES - 1 downTo 0) {
            value = (value shl BITS_PER_BYTE) or (bytes[at + index].toLong() and BYTE_MASK.toLong())
        }
        return value
    }

    fun setU8(
        address: Int,
        value: Int,
    ) {
        bytes[check(address, 1)] = value.toByte()
    }

    fun setU16(
        address: Int,
        value: Int,
    ) = setLittleEndian(address, value.toLong(), SHORT_BYTES)

    fun setI32(
        address: Int,
        value: Int,
    ) = setLittleEndian(address, value.toLong(), INT_BYTES)

    fun setI64(
        address: Int,
        value: Long,
    ) = setLittleEndian(address, value, LONG_BYTES)

    private fun setLittleEndian(
        address: Int,
        value: Long,
        size: Int,
    ) {
        val at = check(address, size)
        val bytes = bytes
        for (index in 0 until size) bytes[at + index] = (value ushr (index * BITS_PER_BYTE)).toByte()
    }

    fun write(
        address: Int,
        data: ByteArray,
        length: Int = data.size,
    ) {
        data.copyInto(bytes, check(address, length), 0, length)
    }

    fun fill(
        address: Int,
        length: Int,
        value: Byte,
    ) {
        val at = check(address, length)
        bytes.fill(value, at, at + length)
    }

    /** A UTF-8 string; malformed UTF-8 fails with [Errno.IllegalSequence]. */
    fun string(
        address: Int,
        length: Int,
    ): String {
        val at = check(address, length)
        return try {
            bytes.decodeToString(at, at + length, throwOnInvalidSequence = true)
        } catch (malformed: CharacterCodingException) {
            throw WasiException(Errno.IllegalSequence, "a path that is not UTF-8")
        }
    }
}

/** A guest's list of buffers (`iovec` or `ciovec`): pairs of address and length. */
internal fun GuestMemory.buffers(
    address: Int,
    count: Int,
): List<Pair<Int, Int>> {
    val size = (count.toLong() and ADDRESS_MASK) * IOVEC_SIZE
    if (size > Int.MAX_VALUE) throw WasiException(Errno.Fault, "$count buffers")
    check(address, size.toInt())
    return List(size.toInt() / IOVEC_SIZE) {
        val entry = address + it * IOVEC_SIZE
        i32(entry) to i32(entry + IOVEC_LENGTH)
    }
}
