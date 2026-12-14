@file:OptIn(ExperimentalForeignApi::class)

package kwa.wasi

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.AT_FDCWD
import platform.posix.AT_SYMLINK_NOFOLLOW
import platform.posix.S_IFBLK
import platform.posix.S_IFCHR
import platform.posix.S_IFDIR
import platform.posix.S_IFLNK
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.S_IFSOCK
import platform.posix.UTIME_NOW
import platform.posix.UTIME_OMIT
import platform.posix.fstat
import platform.posix.futimens
import platform.posix.linkat
import platform.posix.lstat
import platform.posix.mkdir
import platform.posix.stat
import platform.posix.timespec
import platform.posix.utimensat

private fun nanoseconds(time: timespec): Long = time.tv_sec * NANOSECONDS_PER_SECOND + time.tv_nsec

private fun stat.toFileStat(): FileStat =
    FileStat(
        device = st_dev.convert(),
        inode = st_ino.convert(),
        type = fileType(st_mode.convert()),
        links = st_nlink.convert(),
        size = st_size,
        accessed = nanoseconds(st_atimespec),
        modified = nanoseconds(st_mtimespec),
        changed = nanoseconds(st_ctimespec),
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

internal actual fun hostLink(
    from: String,
    to: String,
): Boolean = linkat(AT_FDCWD, from, AT_FDCWD, to, 0) == 0

internal actual fun hostSetTimes(
    path: String,
    accessed: TimeChange,
    modified: TimeChange,
): Boolean =
    memScoped {
        val times = allocArray<timespec>(TIME_COUNT)
        times[0].set(accessed, UTIME_NOW.convert(), UTIME_OMIT.convert())
        times[1].set(modified, UTIME_NOW.convert(), UTIME_OMIT.convert())
        utimensat(AT_FDCWD, path, times, AT_SYMLINK_NOFOLLOW) == 0
    }

internal actual fun hostSetFileTimes(
    fd: Int,
    accessed: TimeChange,
    modified: TimeChange,
): Boolean =
    memScoped {
        val times = allocArray<timespec>(TIME_COUNT)
        times[0].set(accessed, UTIME_NOW.convert(), UTIME_OMIT.convert())
        times[1].set(modified, UTIME_NOW.convert(), UTIME_OMIT.convert())
        futimens(fd, times) == 0
    }

internal actual fun hostMakeDirectory(
    path: String,
    mode: Int,
): Boolean = mkdir(path, mode.convert()) == 0
