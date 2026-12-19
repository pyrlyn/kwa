@file:OptIn(ExperimentalForeignApi::class)

package kwa.wasi

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.O_CLOEXEC
import platform.posix.O_CREAT
import platform.posix.O_EXCL
import platform.posix.O_NOFOLLOW
import platform.posix.O_RDONLY
import platform.posix.O_RDWR
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.close
import platform.posix.closedir
import platform.posix.errno
import platform.posix.fsync
import platform.posix.ftruncate
import platform.posix.open
import platform.posix.opendir
import platform.posix.pread
import platform.posix.pwrite
import platform.posix.readdir
import platform.posix.readlink
import platform.posix.rename
import platform.posix.rmdir
import platform.posix.symlink
import platform.posix.unlink

/** `rw-rw-rw-`, narrowed by the umask: the mode of a file a guest creates. */
private const val NEW_FILE_MODE = 0x1B6

/** `rwxrwxrwx`, narrowed by the umask: the mode of a directory a guest creates. */
private const val NEW_DIRECTORY_MODE = 0x1FF

/** The longest symbolic link target read in one call; longer ones are read again with more room. */
private const val INITIAL_LINK_BYTES = 256
private const val LINK_GROWTH_FACTOR = 2
private const val MAX_LINK_BYTES = 1 shl 20


/**
 * The host's file system below the directory [root]. A guest sees [root] as the top of its tree
 * and nothing above it: [resolvePath] walks every path component by component, expands symbolic
 * links itself and refuses absolute targets and `..` past the root, and the last component is
 * opened with `O_NOFOLLOW`.
 *
 * The walk checks each component and then opens the whole host path, so a process outside the
 * sandbox that swaps a directory for a symbolic link between the two can redirect one call. See
 * docs/wasi.md.
 */
public class HostFileSystem(
    root: String,
) : WasiFileSystem {
    private val root = if (root.length > 1) root.trimEnd('/') else root

    init {
        if (hostStat(this.root, follow = true)?.type != FileType.Directory) {
            throw WasiException(Errno.NotDirectory, "$root is not a directory")
        }
    }

    private fun host(path: List<String>): String = if (path.isEmpty()) root else root + "/" + path.joinToString("/")

    override fun stat(path: List<String>): FileStat = hostStat(host(path), follow = false) ?: throw lastError(path)

    override fun readLink(path: List<String>): String {
        var size = INITIAL_LINK_BYTES
        while (size <= MAX_LINK_BYTES) {
            val target =
                memScoped {
                    val buffer = allocArray<ByteVar>(size)
                    val length = readlink(host(path), buffer, size.convert()).toInt()
                    if (length < 0) throw lastError(path)
                    if (length < size) buffer.readBytes(length).decodeToString() else null
                }
            if (target != null) return target
            size *= LINK_GROWTH_FACTOR
        }
        throw WasiException(Errno.NameTooLong, "a symbolic link target")
    }

    override fun openFile(
        path: List<String>,
        read: Boolean,
        write: Boolean,
        create: Boolean,
        exclusive: Boolean,
        truncate: Boolean,
    ): WasiFile {
        var flags =
            O_NOFOLLOW or O_CLOEXEC or
                when {
                    read && write -> O_RDWR
                    write -> O_WRONLY
                    else -> O_RDONLY
                }
        if (create) flags = flags or O_CREAT
        if (create && exclusive) flags = flags or O_EXCL
        if (truncate) flags = flags or O_TRUNC
        val fd = open(host(path), flags, NEW_FILE_MODE)
        if (fd < 0) throw lastError(path)
        return HostFile(fd)
    }

    override fun list(path: List<String>): List<DirectoryEntry> {
        val directory = opendir(host(path)) ?: throw lastError(path)
        try {
            val entries = ArrayList<DirectoryEntry>()
            while (true) {
                val entry = readdir(directory)?.pointed ?: break
                val name = entry.d_name.toKString()
                if (name == "." || name == "..") continue
                val type = stat(path + name).type
                entries += DirectoryEntry(name, type, entry.d_ino.convert())
            }
            return entries.sortedBy { it.name }
        } finally {
            closedir(directory)
        }
    }

    override fun createDirectory(path: List<String>) {
        if (!hostMakeDirectory(host(path), NEW_DIRECTORY_MODE)) throw lastError(path)
    }

    override fun removeDirectory(path: List<String>) {
        if (rmdir(host(path)) != 0) throw lastError(path)
    }

    override fun unlink(path: List<String>) {
        if (unlink(host(path)) != 0) throw lastError(path)
    }

    override fun rename(
        from: List<String>,
        to: List<String>,
    ) {
        if (rename(host(from), host(to)) != 0) throw lastError(from)
    }

    override fun symlink(
        target: String,
        path: List<String>,
    ) {
        if (symlink(target, host(path)) != 0) throw lastError(path)
    }

    override fun link(
        from: List<String>,
        to: List<String>,
    ) {
        if (!hostLink(host(from), host(to))) throw lastError(from)
    }

    override fun setTimes(
        path: List<String>,
        accessed: TimeChange,
        modified: TimeChange,
    ) {
        if (!hostSetTimes(host(path), accessed, modified)) throw lastError(path)
    }

    private fun lastError(path: List<String>): WasiException = WasiException(posixErrno(errno), path.joinToString("/"))
}

private class HostFile(
    private val fd: Int,
) : WasiFile {
    override fun read(
        position: Long,
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (length == 0) return 0
        val count = buffer.usePinned { pread(fd, it.addressOf(offset), length.convert(), position.convert()) }.toInt()
        if (count < 0) throw WasiException(posixErrno(errno), "pread")
        return count
    }

    override fun write(
        position: Long,
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (length == 0) return 0
        val count = buffer.usePinned { pwrite(fd, it.addressOf(offset), length.convert(), position.convert()) }.toInt()
        if (count < 0) throw WasiException(posixErrno(errno), "pwrite")
        return count
    }

    override fun stat(): FileStat = hostFileStat(fd) ?: throw WasiException(posixErrno(errno), "fstat")

    override fun setSize(size: Long) {
        if (ftruncate(fd, size.convert()) != 0) throw WasiException(posixErrno(errno), "ftruncate")
    }

    override fun setTimes(
        accessed: TimeChange,
        modified: TimeChange,
    ) {
        if (!hostSetFileTimes(fd, accessed, modified)) throw WasiException(posixErrno(errno), "futimens")
    }

    override fun sync() {
        if (fsync(fd) != 0) throw WasiException(posixErrno(errno), "fsync")
    }

    override fun close() {
        close(fd)
    }
}

/** `lstat` (or `stat` with [follow]) of a host path; null with `errno` set if it fails. */
internal expect fun hostStat(
    path: String,
    follow: Boolean,
): FileStat?

/** `fstat` of a host descriptor; null with `errno` set if it fails. */
internal expect fun hostFileStat(fd: Int): FileStat?

/** `link` without following a symbolic link at [from]; false with `errno` set if it fails. */
internal expect fun hostLink(
    from: String,
    to: String,
): Boolean

/** Sets the times of [path] without following a symbolic link there; false with `errno` set if it fails. */
internal expect fun hostSetTimes(
    path: String,
    accessed: TimeChange,
    modified: TimeChange,
): Boolean

/** `futimens`; false with `errno` set if it fails. */
internal expect fun hostSetFileTimes(
    fd: Int,
    accessed: TimeChange,
    modified: TimeChange,
): Boolean

/**
 * `mkdir` of a host path with [mode] (narrowed by the umask); false with `errno` set if it fails.
 *
 * `mode_t` is 16 bits wide on macOS and 32 bits on Linux, so shared native code cannot convert to
 * it: the conversion lives in each platform source set.
 */
internal expect fun hostMakeDirectory(
    path: String,
    mode: Int,
): Boolean
