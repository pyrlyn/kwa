package kwa.execution.aot

// The artifact `kwa compile` writes (`.cwasm`): a header that pins it to one module, one engine
// version and one target, then the module's own bytes and the native library with its compiled
// functions. All numbers are little-endian u32; a string is its UTF-8 length, then the bytes.
//
//   magic             8 bytes, ARTIFACT_MAGIC
//   format version    u32, AOT_ABI_VERSION
//   engine version    string
//   target triple     string
//   module hash       32 bytes, SHA-256 of the module bytes
//   compiled          u32 count, then that many u32 function indexes
//   module            u32 length, then the .wasm bytes
//   native library    u32 length, then the shared library (Mach-O dylib or ELF .so)

/** The first eight bytes of every artifact: "\0kwaaot" and a format generation byte. */
internal val ARTIFACT_MAGIC: ByteArray = byteArrayOf(0, 'k'.code.toByte(), 'w'.code.toByte(), 'a'.code.toByte(), 'a'.code.toByte(), 'o'.code.toByte(), 't'.code.toByte(), 1)

private const val U32_BYTES = 4
private const val BYTE_MASK = 0xFF
private const val BITS_PER_BYTE = 8
internal const val MODULE_HASH_BYTES = 32

/** Why an artifact was refused, or why compiling one failed. */
public enum class AotError(
    public val message: String,
) {
    Malformed("malformed artifact"),
    FormatVersionMismatch("artifact format version mismatch"),
    EngineVersionMismatch("engine version mismatch"),
    TargetMismatch("target mismatch"),
    ModuleHashMismatch("module hash mismatch"),
    Toolchain("native toolchain failed"),
    Load("cannot load the native library"),
}

public class AotException(
    public val error: AotError,
    detail: String,
) : Exception("${error.message}: $detail")

/** What an artifact says about itself, before anything in it is trusted. */
public class ArtifactHeader(
    public val formatVersion: Int,
    public val engineVersion: String,
    public val targetTriple: String,
    public val moduleHash: ByteArray,
)

/** An artifact split into its parts; [decodeArtifact] checks only its shape. */
internal class ArtifactParts(
    val header: ArtifactHeader,
    val compiled: List<Int>,
    val module: ByteArray,
    val library: ByteArray,
)

internal fun encodeArtifact(
    targetTriple: String,
    compiled: List<Int>,
    module: ByteArray,
    library: ByteArray,
): ByteArray {
    val out = ArtifactWriter()
    out.bytes(ARTIFACT_MAGIC)
    out.u32(AOT_ABI_VERSION)
    out.string(ENGINE_VERSION)
    out.string(targetTriple)
    out.bytes(sha256(module))
    out.u32(compiled.size)
    compiled.forEach(out::u32)
    out.u32(module.size)
    out.bytes(module)
    out.u32(library.size)
    out.bytes(library)
    return out.toByteArray()
}

/** Splits an artifact into its parts; throws [AotException] with [AotError.Malformed] if it is cut short or garbled. */
internal fun decodeArtifact(bytes: ByteArray): ArtifactParts {
    val reader = ArtifactReader(bytes)
    if (!reader.bytes(ARTIFACT_MAGIC.size).contentEquals(ARTIFACT_MAGIC)) {
        throw AotException(AotError.Malformed, "not a KWA artifact")
    }
    val header = ArtifactHeader(reader.u32(), reader.string(), reader.string(), reader.bytes(MODULE_HASH_BYTES))
    val compiled = List(reader.count(U32_BYTES)) { reader.u32() }
    val module = reader.bytes(reader.count(1))
    val library = reader.bytes(reader.count(1))
    if (!reader.atEnd) throw AotException(AotError.Malformed, "trailing bytes")
    return ArtifactParts(header, compiled, module, library)
}

/**
 * Checks that the artifact [parts] was written by this engine version for [hostTriple] and that
 * its module is the one it was compiled from. Throws [AotException] naming the first mismatch.
 */
internal fun checkArtifact(
    parts: ArtifactParts,
    hostTriple: String,
) {
    val header = parts.header
    if (header.formatVersion != AOT_ABI_VERSION) {
        throw AotException(AotError.FormatVersionMismatch, "the artifact has ${header.formatVersion}, this engine reads $AOT_ABI_VERSION")
    }
    if (header.engineVersion != ENGINE_VERSION) {
        throw AotException(AotError.EngineVersionMismatch, "compiled by ${header.engineVersion}, this is $ENGINE_VERSION")
    }
    if (header.targetTriple != hostTriple) {
        throw AotException(AotError.TargetMismatch, "compiled for ${header.targetTriple}, this host is $hostTriple")
    }
    if (!sha256(parts.module).contentEquals(header.moduleHash)) {
        throw AotException(AotError.ModuleHashMismatch, "the embedded module does not match the header")
    }
}

private class ArtifactWriter {
    private var buffer = ByteArray(INITIAL_BYTES)
    private var size = 0

    fun bytes(data: ByteArray) {
        if (size + data.size > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * GROWTH_FACTOR, size + data.size))
        data.copyInto(buffer, size)
        size += data.size
    }

    fun u32(value: Int) = bytes(ByteArray(U32_BYTES) { (value ushr (it * BITS_PER_BYTE)).toByte() })

    fun string(value: String) {
        val utf8 = value.encodeToByteArray()
        u32(utf8.size)
        bytes(utf8)
    }

    fun toByteArray(): ByteArray = buffer.copyOf(size)

    private companion object {
        const val INITIAL_BYTES = 4096
        const val GROWTH_FACTOR = 2
    }
}

private class ArtifactReader(
    private val data: ByteArray,
) {
    private var position = 0

    val atEnd: Boolean get() = position == data.size

    fun bytes(count: Int): ByteArray {
        if (count < 0 || count > data.size - position) throw AotException(AotError.Malformed, "cut short at byte $position")
        return data.copyOfRange(position, position + count).also { position += count }
    }

    fun u32(): Int {
        val raw = bytes(U32_BYTES)
        var value = 0
        for (at in U32_BYTES - 1 downTo 0) value = (value shl BITS_PER_BYTE) or (raw[at].toInt() and BYTE_MASK)
        return value
    }

    /** A u32 count of items of [itemBytes] bytes each, checked against what is left. */
    fun count(itemBytes: Int): Int {
        val count = u32()
        if (count < 0 || count.toLong() * itemBytes > data.size - position) {
            throw AotException(AotError.Malformed, "a count of $count at byte ${position - U32_BYTES} is past the end")
        }
        return count
    }

    fun string(): String = bytes(count(1)).decodeToString()
}
