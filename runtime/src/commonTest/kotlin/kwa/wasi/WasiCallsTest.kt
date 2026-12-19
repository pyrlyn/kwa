package kwa.wasi

import kwa.execution.Value
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Every function of `wasi_snapshot_preview1`, from the witx file. */
private val PREVIEW1_FUNCTIONS =
    listOf(
        "args_get", "args_sizes_get", "environ_get", "environ_sizes_get", "clock_res_get", "clock_time_get",
        "fd_advise", "fd_allocate", "fd_close", "fd_datasync", "fd_fdstat_get", "fd_fdstat_set_flags",
        "fd_fdstat_set_rights", "fd_filestat_get", "fd_filestat_set_size", "fd_filestat_set_times", "fd_pread",
        "fd_prestat_get", "fd_prestat_dir_name", "fd_pwrite", "fd_read", "fd_readdir", "fd_renumber", "fd_seek",
        "fd_sync", "fd_tell", "fd_write", "path_create_directory", "path_filestat_get", "path_filestat_set_times",
        "path_link", "path_open", "path_readlink", "path_remove_directory", "path_rename", "path_symlink",
        "path_unlink_file", "poll_oneoff", "proc_exit", "proc_raise", "sched_yield", "random_get", "sock_accept",
        "sock_recv", "sock_send", "sock_shutdown",
    )

private const val CLOCK_TIMEOUT = 5_000L

class WasiCallsTest {
    @Test
    fun everyPreview1FunctionIsProvided() {
        val harness = Harness()
        for (name in PREVIEW1_FUNCTIONS) harness.function(name)
        assertEquals(46, PREVIEW1_FUNCTIONS.toSet().size)
    }

    @Test
    fun otherModulesGoToTheFallback() {
        val harness = Harness()
        val resolver = harness.wasi.imports(harness.store) { module, _ -> if (module == "env") harness.memory else null }
        assertEquals(harness.memory, resolver.resolve("env", "anything"))
        assertEquals(null, resolver.resolve("wasi_snapshot_preview1", "no_such_call"))
    }

    @Test
    fun argsSizesAndArgs() {
        val harness = Harness(arguments = listOf("prog", "π", ""))
        harness.ok("args_sizes_get", RESULT, SECOND_RESULT)
        assertEquals(3, harness.i32(RESULT))
        assertEquals("prog".length + 1 + "π".encodeToByteArray().size + 1 + 1, harness.i32(SECOND_RESULT))
        harness.ok("args_get", RESULT, BUFFER)
        val pointers = List(3) { harness.i32(RESULT + it * Int.SIZE_BYTES) }
        assertEquals(BUFFER, pointers[0])
        assertEquals("prog\u0000π\u0000\u0000", harness.text(BUFFER, harness.i32(SECOND_RESULT)))
        assertEquals("π", harness.text(pointers[1], 2))
        assertEquals(0, harness.u8(pointers[2]))
    }

    @Test
    fun noArguments() {
        val harness = Harness()
        harness.ok("args_sizes_get", RESULT, SECOND_RESULT)
        assertEquals(0, harness.i32(RESULT))
        assertEquals(0, harness.i32(SECOND_RESULT))
    }

    @Test
    fun environment() {
        val harness = Harness(environment = listOf("A=1", "EMPTY="))
        harness.ok("environ_sizes_get", RESULT, SECOND_RESULT)
        assertEquals(2, harness.i32(RESULT))
        assertEquals(11, harness.i32(SECOND_RESULT))
        harness.ok("environ_get", RESULT, BUFFER)
        assertEquals("A=1\u0000EMPTY=\u0000", harness.text(BUFFER, 11))
        assertEquals(BUFFER + 4, harness.i32(RESULT + Int.SIZE_BYTES))
    }

    @Test
    fun aPointerOutsideMemoryIsAFault() {
        val harness = Harness(arguments = listOf("x"))
        assertEquals(Errno.Fault, harness.call("args_sizes_get", -1, RESULT))
        assertEquals(Errno.Fault, harness.call("args_get", RESULT, 65535))
    }

    @Test
    fun clocks() {
        val harness = Harness()
        harness.clock.nanoseconds = 123_456_789
        for (clock in ClockId.entries) {
            harness.ok("clock_time_get", clock.ordinal, 1L, RESULT)
            assertEquals(123_456_789, harness.i64(RESULT))
            harness.ok("clock_res_get", clock.ordinal, RESULT)
            assertEquals(1, harness.i64(RESULT))
        }
        assertEquals(Errno.Invalid, harness.call("clock_time_get", ClockId.entries.size, 0L, RESULT))
        assertEquals(Errno.Invalid, harness.call("clock_res_get", -1, RESULT))
    }

    @Test
    fun randomBytesComeFromTheConfiguredSource() {
        val harness = Harness()
        harness.ok("random_get", BUFFER, 16)
        val expected = ByteArray(16).also { SeededRandom(SEED).fill(it, 0, it.size) }
        assertContentEquals(expected, harness.bytes(BUFFER, 16))
        harness.ok("random_get", BUFFER, 0)
        assertEquals(Errno.Fault, harness.call("random_get", 65530, 16))
    }

    @Test
    fun writeToStandardOutputAndError() {
        val harness = Harness()
        harness.put(BUFFER, "hello, ")
        harness.put(BUFFER + 100, "world\n")
        harness.iovec(BUFFER, 7, 0)
        harness.iovec(BUFFER + 100, 6, 1)
        harness.iovec(BUFFER, 0, 2)
        harness.ok("fd_write", 1, IOVECS, 3, RESULT)
        assertEquals(13, harness.i32(RESULT))
        assertEquals("hello, world\n", harness.stdout.text())
        assertEquals(6, harness.write(2, "oops!\n"))
        assertEquals("oops!\n", harness.stderr.text())
    }

    @Test
    fun streamsGoOneWay() {
        val harness = Harness()
        harness.iovec(BUFFER, 4)
        assertEquals(Errno.BadFd, harness.call("fd_write", 0, IOVECS, 1, RESULT))
        assertEquals(Errno.BadFd, harness.call("fd_read", 1, IOVECS, 1, RESULT))
        assertEquals(Errno.BadFd, harness.call("fd_write", 99, IOVECS, 1, RESULT))
        assertEquals(Errno.InvalidSeek, harness.call("fd_seek", 1, 0L, 0, RESULT))
        assertEquals(Errno.InvalidSeek, harness.call("fd_pread", 0, IOVECS, 1, 0L, RESULT))
    }

    @Test
    fun readFromStandardInput() {
        val harness = Harness(input = "line one\nline two".encodeToByteArray())
        assertEquals("line", harness.read(0, 4))
        assertEquals(" one\nline two", harness.read(0))
        assertEquals("", harness.read(0))
    }

    @Test
    fun aBufferListOutsideMemoryIsAFault() {
        val harness = Harness()
        assertEquals(Errno.Fault, harness.call("fd_write", 1, 65532, 1, RESULT))
        harness.iovec(65530, 100)
        assertEquals(Errno.Fault, harness.call("fd_write", 1, IOVECS, 1, RESULT))
        assertEquals(Errno.Fault, harness.call("fd_write", 1, IOVECS, -1, RESULT))
    }

    @Test
    fun stdioDescriptors() {
        val harness = Harness()
        harness.ok("fd_fdstat_get", 1, RESULT)
        assertEquals(FileType.Unknown.code, harness.u8(RESULT))
        assertEquals(STDOUT_RIGHTS, harness.i64(RESULT + FDSTAT_RIGHTS_BASE))
        harness.ok("fd_filestat_get", 0, BUFFER)
        assertEquals(FileType.Unknown.code, harness.u8(BUFFER + FILESTAT_TYPE))
        assertEquals(Errno.BadFd, harness.call("fd_prestat_get", 1, RESULT))
    }

    @Test
    fun terminalsAreCharacterDevices() {
        val harness = Harness()
        val wasi = Wasi(WasiConfig(harness.clock, SeededRandom(SEED), terminals = setOf(2)))
        val functions = wasi.imports(harness.store)
        wasi.bind(harness.memory)
        val fdstat = functions.resolve(WASI_PREVIEW1_MODULE, "fd_fdstat_get") as kwa.execution.FunctionInstance
        harness.store.invoke(fdstat, listOf(Value.I32(2), Value.I32(RESULT)))
        assertEquals(FileType.CharacterDevice.code, harness.u8(RESULT))
    }

    @Test
    fun procExitUnwindsWithTheCode() {
        val harness = Harness()
        val exit = assertFailsWith<WasiExit> { harness.invoke("proc_exit", 42) }
        assertEquals(42, exit.code)
    }

    @Test
    fun schedYieldAndUnsupportedCalls() {
        val harness = Harness()
        harness.ok("sched_yield")
        assertEquals(Errno.NoSys, harness.call("proc_raise", 1))
        assertEquals(Errno.NotSocket, harness.call("sock_shutdown", 1, 0))
        assertEquals(Errno.BadFd, harness.call("sock_shutdown", 99, 0))
        assertEquals(Errno.NotSocket, harness.call("sock_accept", SANDBOX_FD, 0, RESULT))
        assertEquals(Errno.NotSocket, harness.call("sock_recv", 0, IOVECS, 1, 0, RESULT, SECOND_RESULT))
        assertEquals(Errno.NotSocket, harness.call("sock_send", 1, IOVECS, 1, 0, RESULT))
    }

    /** One subscription at [BUFFER] + [index] * the subscription size. */
    private fun Harness.subscribe(
        index: Int,
        userdata: Long,
        type: EventType,
        fdOrClock: Int,
        timeout: Long = 0,
        absolute: Boolean = false,
    ) {
        val at = BUFFER + index * SUBSCRIPTION_SIZE
        memory.write(at, ByteArray(SUBSCRIPTION_SIZE))
        setI64(at, userdata)
        memory.write(at + SUBSCRIPTION_TAG, byteArrayOf(type.ordinal.toByte()))
        setI32(at + SUBSCRIPTION_CLOCK_ID, fdOrClock)
        setI64(at + SUBSCRIPTION_CLOCK_TIMEOUT, timeout)
        if (absolute) memory.write(at + SUBSCRIPTION_CLOCK_FLAGS, byteArrayOf(SUBSCRIPTION_CLOCK_ABSOLUTE.toByte()))
    }

    @Test
    fun pollSleepsUntilTheEarliestClock() {
        val harness = Harness()
        val start = harness.clock.nanoseconds
        harness.subscribe(0, 11, EventType.Clock, ClockId.Monotonic.ordinal, timeout = CLOCK_TIMEOUT * 2)
        harness.subscribe(1, 22, EventType.Clock, ClockId.Monotonic.ordinal, timeout = CLOCK_TIMEOUT)
        val events = BUFFER + 2 * SUBSCRIPTION_SIZE
        harness.ok("poll_oneoff", BUFFER, events, 2, RESULT)
        assertEquals(1, harness.i32(RESULT))
        assertEquals(22, harness.i64(events))
        assertEquals(EventType.Clock.ordinal, harness.u8(events + EVENT_TYPE))
        assertEquals(start + CLOCK_TIMEOUT, harness.clock.nanoseconds)
    }

    @Test
    fun pollWithAnAbsoluteDeadlineInThePastDoesNotSleep() {
        val harness = Harness()
        val start = harness.clock.nanoseconds
        harness.subscribe(0, 1, EventType.Clock, ClockId.Realtime.ordinal, timeout = start - 1, absolute = true)
        harness.ok("poll_oneoff", BUFFER, BUFFER + SUBSCRIPTION_SIZE, 1, RESULT)
        assertEquals(1, harness.i32(RESULT))
        assertEquals(start, harness.clock.nanoseconds)
    }

    @Test
    fun pollReadsTheTimeoutAsUnsigned() {
        // Regression: a timeout above 2^63 - 1 was read as negative and the poll returned at once.
        val harness = Harness()
        val start = harness.clock.nanoseconds
        harness.subscribe(0, 1, EventType.Clock, ClockId.Monotonic.ordinal, timeout = -1)
        harness.ok("poll_oneoff", BUFFER, BUFFER + SUBSCRIPTION_SIZE, 1, RESULT)
        assertEquals(1, harness.i32(RESULT))
        assertEquals(Long.MAX_VALUE, harness.clock.nanoseconds - start)
    }

    @Test
    fun pollReportsDescriptorsReadyAtOnce() {
        val harness = Harness()
        val start = harness.clock.nanoseconds
        harness.subscribe(0, 1, EventType.FdWrite, 1)
        harness.subscribe(1, 2, EventType.FdRead, 99)
        harness.subscribe(2, 3, EventType.Clock, ClockId.Monotonic.ordinal, timeout = CLOCK_TIMEOUT)
        val events = BUFFER + 3 * SUBSCRIPTION_SIZE
        harness.ok("poll_oneoff", BUFFER, events, 3, RESULT)
        assertEquals(2, harness.i32(RESULT))
        assertEquals(Errno.Success.code, harness.u16(events + EVENT_ERROR))
        assertEquals(EventType.FdWrite.ordinal, harness.u8(events + EVENT_TYPE))
        assertEquals(Errno.BadFd.code, harness.u16(events + EVENT_SIZE + EVENT_ERROR))
        assertEquals(start, harness.clock.nanoseconds)
        assertEquals(Errno.Invalid, harness.call("poll_oneoff", BUFFER, events, 0, RESULT))
    }

    @Test
    fun aCallWithoutMemoryIsAFault() {
        val harness = Harness()
        val unbound = Wasi(WasiConfig(harness.clock, SeededRandom(SEED)))
        val function = unbound.imports(harness.store).resolve(WASI_PREVIEW1_MODULE, "args_sizes_get") as kwa.execution.FunctionInstance
        val result = harness.store.invoke(function, listOf(Value.I32(0), Value.I32(4)))
        assertEquals(listOf<Value>(Value.I32(Errno.Fault.code)), result)
        assertTrue(Errno.Fault.code == 21)
    }

    @Test
    fun pollTreatsUnsignedTimeoutAboveSignedMaxAsFuture() {
        val harness = Harness()
        val start = harness.clock.nanoseconds
        val events = BUFFER + 2 * SUBSCRIPTION_SIZE
        harness.subscribe(0, 1, EventType.Clock, ClockId.Monotonic.ordinal, timeout = -1L, absolute = false)
        harness.subscribe(1, 2, EventType.Clock, ClockId.Monotonic.ordinal, timeout = CLOCK_TIMEOUT, absolute = false)
        harness.ok("poll_oneoff", BUFFER, events, 2, RESULT)
        assertEquals(1, harness.i32(RESULT))
        assertEquals(2L, harness.i64(events))
        assertEquals(start + CLOCK_TIMEOUT, harness.clock.nanoseconds)

        val secondStart = harness.clock.nanoseconds
        harness.subscribe(0, 10, EventType.Clock, ClockId.Realtime.ordinal, timeout = -1L, absolute = true)
        harness.subscribe(
            1,
            20,
            EventType.Clock,
            ClockId.Realtime.ordinal,
            timeout = secondStart + CLOCK_TIMEOUT,
            absolute = true,
        )
        harness.ok("poll_oneoff", BUFFER, events, 2, RESULT)
        assertEquals(1, harness.i32(RESULT))
        assertEquals(20L, harness.i64(events))
        assertEquals(secondStart + CLOCK_TIMEOUT, harness.clock.nanoseconds)
    }
}
