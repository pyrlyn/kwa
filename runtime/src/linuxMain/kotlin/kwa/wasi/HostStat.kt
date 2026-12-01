@file:OptIn(ExperimentalForeignApi::class)

package kwa.wasi

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.O_CLOEXEC
import platform.posix.O_NOFOLLOW
import platform.posix.O_RDONLY
import platform.posix.S_IFBLK
import platform.posix.S_IFCHR
import platform.posix.S_IFDIR
import platform.posix.S_IFLNK
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.S_IFSOCK
import platform.posix.close
import platform.posix.fstat
import platform.posix.futimens
import platform.posix.link
import platform.posix.lstat
import platform.posix.lutimes
import platform.posix.open
import platform.posix.stat
import platform.posix.timespec
import platform.posix.timeval

// Kotlin/Native's Linux bindings are built without _GNU_SOURCE, so they lack the *at calls and
// the UTIME_ constants. These are the values of the Linux ABI (include/uapi/linux/stat.h).
private const val LINUX_UTIME_NOW = (1L shl 30) - 1
private const val LINUX_UTIME_OMIT = (1L shl 30) - 2

private const val NANOSECONDS_PER_MICROSECOND = 1_000L

private fun nanoseconds(time: timespec): Long = time.tv_sec * NANOSECONDS_PER_SECOND + time.tv_nsec

private fun stat.toFileStat(): FileStat =
    FileStat(
        device = st_dev.convert(),
        inode = st_ino.convert(),
        type = fileType(st_mode.convert()),
        links = st_nlink.convert(),
        size = st_size,
        accessed = nanoseconds(st_atim),
        modified = nanoseconds(st_mtim),
        changed = nanoseconds(st_ctim),
    )

internal fun fileType(mode: Int): FileType =
    when (mode and S_IFMT) {
        S_IFREG -> FileType.RegularFile
        S_IFDIR -> FileType.Directory
        S_IFLNK -> FileType.SymbolicLink
        S_IFCHR -> FileType.CharacterDevice
        S_IFBLK -> FileType.BlockDevice
        S_IFSOCK -> FileType.SocketStream
        else -> FileType.Unknown
    }

internal actual fun hostStat(
    path: String,
    follow: Boolean,
): FileStat? =
    memScoped {
        val result = alloc<stat>()
        val status = if (follow) stat(path, result.ptr) else lstat(path, result.ptr)
        if (status != 0) null else result.toFileStat()
    }

internal actual fun hostFileStat(fd: Int): FileStat? =
    memScoped {
        val result = alloc<stat>()
        if (fstat(fd, result.ptr) != 0) null else result.toFileStat()
    }

/** Linux `link` does not follow a symbolic link at [from]. */
internal actual fun hostLink(
    from: String,
    to: String,
): Boolean = link(from, to) == 0

/**
 * Without `utimensat`: a file or directory is opened and set with `futimens`, which keeps
 * nanoseconds; a symbolic link is set with `lutimes`, which keeps microseconds.
 */
internal actual fun hostSetTimes(
    path: String,
    accessed: TimeChange,
    modified: TimeChange,
): Boolean {
    val current = hostStat(path, follow = false) ?: return false
    if (current.type == FileType.SymbolicLink) {
        return memScoped {
            val times = allocArray<timeval>(TIME_COUNT)
            val now = HostClock.now(ClockId.Realtime) ?: 0L
            for ((index, pair) in listOf(accessed to current.accessed, modified to current.modified).withIndex()) {
                val nanoseconds =
                    when (val change = pair.first) {
                        TimeChange.Keep -> pair.second
                        TimeChange.Now -> now
                        is TimeChange.At -> change.nanoseconds
                    }
                times[index].tv_sec = (nanoseconds / NANOSECONDS_PER_SECOND).convert()
                times[index].tv_usec = (nanoseconds % NANOSECONDS_PER_SECOND / NANOSECONDS_PER_MICROSECOND).convert()
            }
            lutimes(path, times) == 0
        }
    }
    val fd = open(path, O_RDONLY or O_NOFOLLOW or O_CLOEXEC)
    if (fd < 0) return false
    try {
        return hostSetFileTimes(fd, accessed, modified)
    } finally {
        close(fd)
    }
}

internal actual fun hostSetFileTimes(
    fd: Int,
    accessed: TimeChange,
    modified: TimeChange,
): Boolean =
    memScoped {
        val times = allocArray<timespec>(TIME_COUNT)
        times[0].set(accessed, LINUX_UTIME_NOW, LINUX_UTIME_OMIT)
        times[1].set(modified, LINUX_UTIME_NOW, LINUX_UTIME_OMIT)
        futimens(fd, times) == 0
    }
