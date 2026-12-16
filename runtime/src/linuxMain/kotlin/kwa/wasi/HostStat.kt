@file:OptIn(ExperimentalForeignApi::class)

package kwa.wasi

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.cstr
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.linux.SYS_utimensat
import platform.posix.S_IFBLK
import platform.posix.S_IFCHR
import platform.posix.S_IFDIR
import platform.posix.S_IFLNK
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.S_IFSOCK
import platform.posix.fstat
import platform.posix.futimens
import platform.posix.link
import platform.posix.lstat
import platform.posix.mkdir
import platform.posix.stat
import platform.posix.syscall
import platform.posix.timespec

// Kotlin/Native's Linux bindings are built without _GNU_SOURCE, so they lack the *at calls and
// the UTIME_ constants. These are the values of the Linux ABI (include/uapi/linux/stat.h).
private const val LINUX_UTIME_NOW = (1L shl 30) - 1
private const val LINUX_UTIME_OMIT = (1L shl 30) - 2
private const val LINUX_AT_FDCWD = -100
private const val LINUX_AT_SYMLINK_NOFOLLOW = 0x100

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
 * `utimensat` through `syscall`, since the bindings lack the libc wrapper: nanoseconds for files,
 * directories and symbolic links alike, and no need to open the file.
 */
internal actual fun hostSetTimes(
    path: String,
    accessed: TimeChange,
    modified: TimeChange,
): Boolean =
    memScoped {
        val times = allocArray<timespec>(TIME_COUNT)
        times[0].set(accessed, LINUX_UTIME_NOW, LINUX_UTIME_OMIT)
        times[1].set(modified, LINUX_UTIME_NOW, LINUX_UTIME_OMIT)
        syscall(SYS_utimensat.convert(), LINUX_AT_FDCWD, path.cstr.ptr, times, LINUX_AT_SYMLINK_NOFOLLOW) == 0L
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

internal actual fun hostMakeDirectory(
    path: String,
    mode: Int,
): Boolean = mkdir(path, mode.convert()) == 0
