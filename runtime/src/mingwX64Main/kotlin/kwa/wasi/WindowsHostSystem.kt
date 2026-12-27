@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package kwa.wasi

import kotlinx.cinterop.ULongVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kwa.windows.wasi.kwa_windows_wasi_cpu_ticks
import kwa.windows.wasi.kwa_windows_wasi_monotonic_nanoseconds
import kwa.windows.wasi.kwa_windows_wasi_performance_frequency
import kwa.windows.wasi.kwa_windows_wasi_random
import kwa.windows.wasi.kwa_windows_wasi_realtime_ticks
import kwa.windows.wasi.kwa_windows_wasi_sleep

private const val NANOS_PER_WINDOWS_TICK = 100L
private const val WINDOWS_NANOS_PER_SECOND = 1_000_000_000UL
private const val WINDOWS_TICKS_AT_UNIX_EPOCH = 116_444_736_000_000_000UL
private val MAX_SIGNED_NANOS_IN_TICKS = (Long.MAX_VALUE / NANOS_PER_WINDOWS_TICK).toULong()

/** Windows host clocks: UTC time, the performance counter, and CPU times. */
public object HostClock : WasiClock {
    // The performance counter frequency is fixed at boot.
    private val counterFrequency: ULong by lazy { kwa_windows_wasi_performance_frequency() }

    override fun now(id: ClockId): Long? =
        when (id) {
            ClockId.Realtime -> {
                val ticks = kwa_windows_wasi_realtime_ticks()
                if (ticks < WINDOWS_TICKS_AT_UNIX_EPOCH) null else toNanoseconds(ticks - WINDOWS_TICKS_AT_UNIX_EPOCH)
            }
            ClockId.Monotonic ->
                kwa_windows_wasi_monotonic_nanoseconds(counterFrequency).takeIf { it <= Long.MAX_VALUE.toULong() }?.toLong()
            ClockId.ProcessCpuTime -> cpuNanoseconds(thread = false)
            ClockId.ThreadCpuTime -> cpuNanoseconds(thread = true)
        }

    override fun resolution(id: ClockId): Long? =
        if (id == ClockId.Monotonic) {
            counterFrequency.takeIf { it != 0UL }?.let { ((WINDOWS_NANOS_PER_SECOND - 1UL) / it + 1UL).toLong() }
        } else {
            // The FILETIME unit is not a guarantee of hardware precision or CPU accounting cadence.
            NANOS_PER_WINDOWS_TICK
        }

    override fun sleep(nanoseconds: Long) {
        if (nanoseconds <= 0) return
        val ticks = (nanoseconds - 1) / NANOS_PER_WINDOWS_TICK + 1
        if (kwa_windows_wasi_sleep(-ticks) == 0) throw WasiException(Errno.Io, "Windows waitable timer")
    }

    private fun cpuNanoseconds(thread: Boolean): Long? =
        memScoped {
            val kernel = alloc<ULongVar>()
            val user = alloc<ULongVar>()
            if (kwa_windows_wasi_cpu_ticks(if (thread) 1 else 0, kernel.ptr, user.ptr) == 0) return null
            val kernelNanos = toNanoseconds(kernel.value) ?: return null
            val userNanos = toNanoseconds(user.value) ?: return null
            if (kernelNanos > Long.MAX_VALUE - userNanos) null else kernelNanos + userNanos
        }

    private fun toNanoseconds(ticks: ULong): Long? =
        if (ticks > MAX_SIGNED_NANOS_IN_TICKS) null else ticks.toLong() * NANOS_PER_WINDOWS_TICK
}

/** Windows CNG's system-preferred random source; errors never fall back to a software PRNG. */
public object HostRandom : WasiRandom {
    override fun fill(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ) {
        require(offset in 0..buffer.size && length in 0..(buffer.size - offset)) { "invalid random buffer range" }
        if (length == 0) return
        val ok = buffer.usePinned { kwa_windows_wasi_random(it.addressOf(offset).reinterpret(), length.toUInt()) }
        if (ok == 0) throw WasiException(Errno.Io, "BCryptGenRandom")
    }
}
