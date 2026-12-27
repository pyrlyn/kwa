@file:OptIn(ExperimentalForeignApi::class)

package kwa.wasi

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import platform.posix.CLOCK_MONOTONIC
import platform.posix.CLOCK_PROCESS_CPUTIME_ID
import platform.posix.CLOCK_REALTIME
import platform.posix.CLOCK_THREAD_CPUTIME_ID
import platform.posix.EINTR
import platform.posix.O_CLOEXEC
import platform.posix.O_RDONLY
import platform.posix.clock_getres
import platform.posix.clock_gettime
import platform.posix.errno
import platform.posix.isatty
import platform.posix.nanosleep
import platform.posix.open
import platform.posix.read
import platform.posix.timespec
import platform.posix.write


/** The host's clocks, through `clock_gettime`. */
public object HostClock : WasiClock {
    private fun id(clock: ClockId) =
        when (clock) {
            ClockId.Realtime -> CLOCK_REALTIME
            ClockId.Monotonic -> CLOCK_MONOTONIC
            ClockId.ProcessCpuTime -> CLOCK_PROCESS_CPUTIME_ID
            ClockId.ThreadCpuTime -> CLOCK_THREAD_CPUTIME_ID
        }

    override fun now(id: ClockId): Long? =
        memScoped {
            val time = alloc<timespec>()
            if (clock_gettime(id(id).convert(), time.ptr) != 0) return null
            time.tv_sec.convert<Long>() * NANOSECONDS_PER_SECOND + time.tv_nsec.convert<Long>()
        }

    override fun resolution(id: ClockId): Long? =
        memScoped {
            val time = alloc<timespec>()
            if (clock_getres(id(id).convert(), time.ptr) != 0) return null
            time.tv_sec.convert<Long>() * NANOSECONDS_PER_SECOND + time.tv_nsec.convert<Long>()
        }

    override fun sleep(nanoseconds: Long) {
        memScoped {
            val wanted = alloc<timespec>()
            val left = alloc<timespec>()
            wanted.tv_sec = (nanoseconds / NANOSECONDS_PER_SECOND).convert()
            wanted.tv_nsec = (nanoseconds % NANOSECONDS_PER_SECOND).convert()
            while (nanosleep(wanted.ptr, left.ptr) != 0 && errno == EINTR) {
                wanted.tv_sec = left.tv_sec
                wanted.tv_nsec = left.tv_nsec
            }
        }
    }
}

/** The kernel's random source, `/dev/urandom`, which never blocks once the system has booted. */
public object HostRandom : WasiRandom {
    private const val DEVICE = "/dev/urandom"

    private val fd: Int by lazy {
        open(DEVICE, O_RDONLY or O_CLOEXEC).also { if (it < 0) throw WasiException(posixErrno(errno), DEVICE) }
    }

    override fun fill(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ) {
        var done = 0
        while (done < length) {
            val count = buffer.usePinned { read(fd, it.addressOf(offset + done), (length - done).convert()) }.toInt()
            if (count < 0 && errno == EINTR) continue
            if (count <= 0) throw WasiException(Errno.Io, DEVICE)
            done += count
        }
    }
}

/** Standard input of the host process. */
public object HostStdin : WasiInput {
    private const val FD = 0

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (length == 0) return 0
        while (true) {
            val count = buffer.usePinned { read(FD, it.addressOf(offset), length.convert()) }.toInt()
            if (count >= 0) return count
            if (errno != EINTR) throw WasiException(posixErrno(errno), "standard input")
        }
    }
}

/** Standard output or error of the host process, by descriptor number [fd]. */
public class HostOutput(
    private val fd: Int,
) : WasiOutput {
    override fun write(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ) {
        var done = 0
        while (done < length) {
            val count = buffer.usePinned { write(fd, it.addressOf(offset + done), (length - done).convert()) }.toInt()
            if (count < 0 && errno == EINTR) continue
            if (count < 0) throw WasiException(posixErrno(errno), "descriptor $fd")
            done += count
        }
    }

    public companion object {
        private const val STDOUT = 1
        private const val STDERR = 2

        public val STANDARD_OUTPUT: HostOutput = HostOutput(STDOUT)
        public val STANDARD_ERROR: HostOutput = HostOutput(STDERR)
    }
}

/** Which of the host's descriptors 0, 1 and 2 are terminals, for [WasiConfig.terminals]. */
public fun hostTerminals(): Set<Int> = (0..2).filter { isatty(it) == 1 }.toSet()
