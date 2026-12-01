package kwa.wasi

import kwa.execution.FunctionInstance
import kwa.execution.MemoryInstance
import kwa.execution.Store
import kwa.execution.Value
import kwa.module.Limits
import kwa.module.MemoryType
import kotlin.test.assertEquals

// Guest addresses the tests put their arguments at, far enough apart not to overlap.
internal const val IOVECS = 0x100
internal const val RESULT = 0x200
internal const val SECOND_RESULT = 0x300
internal const val PATH = 0x400
internal const val SECOND_PATH = 0x800
internal const val BUFFER = 0x1000
internal const val BUFFER_SIZE = 0x1000

/** The seed of the reproducible random source the harness uses. */
internal const val SEED = 7L

/** The guest path of the in-memory directory every harness preopens as descriptor 3. */
internal const val SANDBOX = "/sandbox"
internal const val SANDBOX_FD = FIRST_PREOPEN_FD

/**
 * Calls WASI functions the way a guest does, without a guest: the harness owns a one-page memory,
 * binds it, and passes guest addresses into it. [files] is preopened as [SANDBOX].
 */
internal class Harness(
    files: MemoryFileSystem? = null,
    arguments: List<String> = emptyList(),
    environment: List<String> = emptyList(),
    input: ByteArray = ByteArray(0),
    extraPreopens: List<Preopen> = emptyList(),
) {
    val clock = ManualClock(start = 1_000)

    /** The sandbox; by default its times come from [clock]. */
    val files: MemoryFileSystem = files ?: MemoryFileSystem { clock.nanoseconds }
    val stdout = CapturedOutput()
    val stderr = CapturedOutput()
    val store = Store()
    val memory: MemoryInstance = store.memory(MemoryType(Limits(1u, null)))
    val wasi =
        Wasi(
            WasiConfig(
                clock = clock,
                random = SeededRandom(SEED),
                arguments = arguments,
                environment = environment,
                stdin = WasiInput.of(input),
                stdout = stdout,
                stderr = stderr,
                preopens = listOf(Preopen(SANDBOX, this.files)) + extraPreopens,
            ),
        )
    private val imports = wasi.imports(store)

    init {
        wasi.bind(memory)
    }

    fun function(name: String): FunctionInstance =
        imports.resolve(WASI_PREVIEW1_MODULE, name) as? FunctionInstance ?: error("no WASI function $name")

    /** Calls [name] with Int arguments as i32 and Long ones as i64; returns the results. */
    fun invoke(
        name: String,
        vararg arguments: Any,
    ): List<Value> =
        store.invoke(
            function(name),
            arguments.map {
                when (it) {
                    is Int -> Value.I32(it)
                    is Long -> Value.I64(it)
                    else -> error("an argument of type ${it::class}")
                }
            },
        )

    /** Calls [name] and returns its errno. */
    fun call(
        name: String,
        vararg arguments: Any,
    ): Errno {
        val code = (invoke(name, *arguments).single() as Value.I32).value
        return Errno.entries[code]
    }

    fun ok(
        name: String,
        vararg arguments: Any,
    ) = assertEquals(Errno.Success, call(name, *arguments), name)

    private val guest = GuestMemory(memory)

    fun i32(address: Int): Int = guest.i32(address)

    fun i64(address: Int): Long = guest.i64(address)

    fun u8(address: Int): Int = guest.u8(address)

    fun u16(address: Int): Int = guest.u16(address)

    fun setI32(
        address: Int,
        value: Int,
    ) = guest.setI32(address, value)

    fun setI64(
        address: Int,
        value: Long,
    ) = guest.setI64(address, value)

    fun bytes(
        address: Int,
        length: Int,
    ): ByteArray = memory.read(address, length)

    fun text(
        address: Int,
        length: Int,
    ): String = bytes(address, length).decodeToString()

    /** Writes [text] as UTF-8 at [address]; returns its length in bytes. */
    fun put(
        address: Int,
        text: String,
    ): Int {
        val bytes = text.encodeToByteArray()
        memory.write(address, bytes)
        return bytes.size
    }

    /** One iovec at [IOVECS] pointing at [address] with [length] bytes. */
    fun iovec(
        address: Int,
        length: Int,
        index: Int = 0,
    ) {
        setI32(IOVECS + index * IOVEC_SIZE, address)
        setI32(IOVECS + index * IOVEC_SIZE + IOVEC_LENGTH, length)
    }

    /** `path_open` of [path] in the sandbox; returns the new descriptor or fails the test. */
    fun open(
        path: String,
        oflags: Int = 0,
        rights: Long = READ_WRITE,
        fdflags: Int = 0,
        lookup: Int = 0,
        directory: Int = SANDBOX_FD,
    ): Int {
        val length = put(PATH, path)
        assertEquals(Errno.Success, call("path_open", directory, lookup, PATH, length, oflags, rights, 0L, fdflags, RESULT), "path_open $path")
        return i32(RESULT)
    }

    /** `path_open` that is expected to fail; returns the errno. */
    fun openError(
        path: String,
        oflags: Int = 0,
        rights: Long = READ_WRITE,
        lookup: Int = 0,
        directory: Int = SANDBOX_FD,
    ): Errno {
        val length = put(PATH, path)
        return call("path_open", directory, lookup, PATH, length, oflags, rights, 0L, 0, RESULT)
    }

    /** Writes [text] through [fd]; returns the count fd_write reports. */
    fun write(
        fd: Int,
        text: String,
    ): Int {
        val length = put(BUFFER, text)
        iovec(BUFFER, length)
        ok("fd_write", fd, IOVECS, 1, RESULT)
        return i32(RESULT)
    }

    /** Reads up to [length] bytes through [fd]. */
    fun read(
        fd: Int,
        length: Int = BUFFER_SIZE,
    ): String {
        iovec(BUFFER, length)
        ok("fd_read", fd, IOVECS, 1, RESULT)
        return text(BUFFER, i32(RESULT))
    }

    /** Calls a path function whose arguments are (fd, path, length). */
    fun pathCall(
        name: String,
        path: String,
        directory: Int = SANDBOX_FD,
    ): Errno = call(name, directory, PATH, put(PATH, path))

    companion object {
        val READ_WRITE: Long = READ_RIGHTS or WRITE_RIGHTS
        val READ_ONLY: Long = rights(Right.FdRead)
        val WRITE_ONLY: Long = rights(Right.FdWrite)
    }
}
