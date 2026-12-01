package kwa.wasi

/** Where a guest's standard input comes from. */
public fun interface WasiInput {
    /**
     * Reads up to [length] bytes into [buffer] at [offset]; returns how many were read, 0 at the
     * end of the input. May block.
     */
    public fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int

    public companion object {
        /** An input that is always at its end. */
        public val EMPTY: WasiInput = WasiInput { _, _, _ -> 0 }

        /** An input that yields [bytes] and then ends. */
        public fun of(bytes: ByteArray): WasiInput {
            var position = 0
            return WasiInput { buffer, offset, length ->
                val count = minOf(length, bytes.size - position)
                bytes.copyInto(buffer, offset, position, position + count)
                position += count
                count
            }
        }
    }
}

/** Where a guest's standard output or error goes. */
public fun interface WasiOutput {
    public fun write(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    )

    public companion object {
        /** An output that drops everything. */
        public val DISCARD: WasiOutput = WasiOutput { _, _, _ -> }
    }
}

/** An output that keeps everything written to it, for tests and embedders. */
public class CapturedOutput : WasiOutput {
    private var bytes = ByteArray(INITIAL_CAPTURE_BYTES)
    private var size = 0

    override fun write(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ) {
        if (size + length > bytes.size) {
            bytes = bytes.copyOf(maxOf(bytes.size * CAPTURE_GROWTH_FACTOR, size + length))
        }
        buffer.copyInto(bytes, size, offset, offset + length)
        size += length
    }

    public fun toByteArray(): ByteArray = bytes.copyOf(size)

    /** What was written, decoded as UTF-8. */
    public fun text(): String = bytes.decodeToString(0, size)
}

private const val INITIAL_CAPTURE_BYTES = 256
private const val CAPTURE_GROWTH_FACTOR = 2

/** The clocks a guest reads. Times are nanoseconds. */
public interface WasiClock {
    /**
     * The current value of [id], or null if the host does not have that clock. [ClockId.Realtime]
     * counts from the Unix epoch; the others from an arbitrary point.
     */
    public fun now(id: ClockId): Long?

    /** The resolution of [id] in nanoseconds, or null if the host does not have that clock. */
    public fun resolution(id: ClockId): Long?

    /** Blocks the calling thread for [nanoseconds]. */
    public fun sleep(nanoseconds: Long)
}

/** The source of `random_get`. A host implementation must be cryptographically secure. */
public fun interface WasiRandom {
    public fun fill(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    )
}

/**
 * A clock for tests: every clock reads [start] plus whatever [sleep] has added. It never moves on
 * its own, so outputs that depend on time are reproducible.
 */
public class ManualClock(
    start: Long = 0,
    private val resolutionNanoseconds: Long = 1,
) : WasiClock {
    public var nanoseconds: Long = start

    override fun now(id: ClockId): Long = nanoseconds

    override fun resolution(id: ClockId): Long = resolutionNanoseconds

    override fun sleep(nanoseconds: Long) {
        this.nanoseconds += nanoseconds
    }
}

/**
 * A reproducible, not secure, source of random bytes for tests, from Kotlin's seeded generator.
 */
public class SeededRandom(
    seed: Long,
) : WasiRandom {
    private val random = kotlin.random.Random(seed)

    override fun fill(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ) {
        random.nextBytes(buffer, offset, offset + length)
    }
}
