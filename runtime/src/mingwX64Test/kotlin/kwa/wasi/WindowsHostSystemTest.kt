@file:OptIn(kotlin.time.ExperimentalTime::class)

package kwa.wasi

import kwa.execution.FunctionInstance
import kwa.execution.Store
import kwa.execution.Value
import kwa.module.Limits
import kwa.module.MemoryType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock

private const val NANOS_PER_MILLISECOND = 1_000_000L
private const val CLOCK_TOLERANCE_MILLIS = 60_000L
private const val TIMER_DELAY_NANOS = 10_000_000L
private const val RANDOM_BYTES = 64
private const val SENTINEL = 0x5a

class WindowsHostSystemTest {
    @Test
    fun wasiUsesWindowsClockSourcesAndUnixEpoch() {
        val calls = WindowsWasiCalls()
        val before = Clock.System.now().toEpochMilliseconds()
        val realtime = calls.time(ClockId.Realtime) / NANOS_PER_MILLISECOND
        val after = Clock.System.now().toEpochMilliseconds()
        assertTrue(realtime in (before - CLOCK_TOLERANCE_MILLIS)..(after + CLOCK_TOLERANCE_MILLIS))
        for (clock in ClockId.entries) {
            assertEquals(Errno.Success, calls.call("clock_res_get", clock.ordinal, RESULT), clock.name)
            assertTrue(calls.guest.i64(RESULT) > 0, clock.name)
            assertTrue(calls.time(clock) >= 0, clock.name)
        }
    }

    @Test
    fun waitableTimerActuallyWaits() {
        val calls = WindowsWasiCalls()
        val before = calls.time(ClockId.Monotonic)
        HostClock.sleep(0)
        HostClock.sleep(TIMER_DELAY_NANOS)
        val elapsed = calls.time(ClockId.Monotonic) - before
        // Leave margin for the OS timer granularity without accepting a no-op.
        assertTrue(elapsed >= TIMER_DELAY_NANOS / 2, "Windows timer returned after only $elapsed ns")
    }

    @Test
    fun wasiRandomWritesOnlyTheRequestedBytes() {
        val calls = WindowsWasiCalls()
        calls.guest.fill(BUFFER, RANDOM_BYTES + 2, SENTINEL.toByte())
        assertEquals(Errno.Success, calls.call("random_get", BUFFER + 1, RANDOM_BYTES))
        assertEquals(SENTINEL, calls.guest.u8(BUFFER))
        assertEquals(SENTINEL, calls.guest.u8(BUFFER + RANDOM_BYTES + 1))
        // Observes that the selected slice was written, not a statistical test of the system RNG.
        assertTrue((1..RANDOM_BYTES).any { calls.guest.u8(BUFFER + it) != SENTINEL })
        val end = calls.guest.bytes.size
        assertEquals(Errno.Success, calls.call("random_get", end, 0))
        assertEquals(Errno.Fault, calls.call("random_get", end - 1, 2))
    }
}

private class WindowsWasiCalls {
    private val store = Store()
    private val memory = store.memory(MemoryType(Limits(1u, null)))
    private val wasi = Wasi(WasiConfig(clock = HostClock, random = HostRandom))
    private val imports = wasi.imports(store)
    val guest = GuestMemory(memory)

    init {
        wasi.bind(memory)
    }

    fun call(name: String, vararg arguments: Any): Errno {
        val values = arguments.map {
            when (it) {
                is Int -> Value.I32(it)
                is Long -> Value.I64(it)
                else -> error("expected a WASI integer")
            }
        }
        val function = imports.resolve(WASI_PREVIEW1_MODULE, name) as FunctionInstance
        val status = (store.invoke(function, values).single() as Value.I32).value
        return Errno.entries[status]
    }

    fun time(clock: ClockId): Long {
        assertEquals(Errno.Success, call("clock_time_get", clock.ordinal, 0L, RESULT), clock.name)
        return guest.i64(RESULT)
    }
}
