package kwa.wasi

/**
 * The metadata of a file, as `filestat` reports it. Times are nanoseconds since the Unix epoch.
 */
public data class FileStat(
    val device: Long,
    val inode: Long,
    val type: FileType,
    val links: Long,
    val size: Long,
    val accessed: Long,
    val modified: Long,
    val changed: Long,
)

/** One entry of a directory listing, without `.` and `..`, which the WASI layer adds. */
public data class DirectoryEntry(
    val name: String,
    val type: FileType,
    val inode: Long,
)

/** How a call changes one timestamp of a file. */
public sealed interface TimeChange {
    /** Leave the time as it is. */
    public data object Keep : TimeChange

    /** Set it to the current time of the file system. */
    public data object Now : TimeChange

    /** Set it to [nanoseconds] since the Unix epoch. */
    public data class At(
        val nanoseconds: Long,
    ) : TimeChange
}

/**
 * A tree of files a guest can reach through a preopened directory: the host's file system below
 * a directory ([HostFileSystem]) or one held in memory ([MemoryFileSystem]).
 *
 * Paths are lists of names relative to the root of the tree. The WASI layer resolves `.`, `..`
 * and symbolic links itself (see [resolvePath]) before it calls an implementation, so every
 * component of a path except the last one is a directory that exists, and no path leaves the
 * tree. An implementation never follows a symbolic link in the last component: it acts on the
 * link itself. Failures are reported by throwing [WasiException].
 */
public interface WasiFileSystem {
    /** The metadata of the file at [path], without following a link there (`lstat`). */
    public fun stat(path: List<String>): FileStat

    /** The target of the symbolic link at [path]. */
    public fun readLink(path: List<String>): String

    /**
     * Opens the regular file at [path] for reading, writing or both. With [create] a missing file
     * is created, and with [exclusive] too an existing one is an error. [truncate] empties the file.
     */
    public fun openFile(
        path: List<String>,
        read: Boolean,
        write: Boolean,
        create: Boolean,
        exclusive: Boolean,
        truncate: Boolean,
    ): WasiFile

    /** The entries of the directory at [path], in a stable order, without `.` and `..`. */
    public fun list(path: List<String>): List<DirectoryEntry>

    public fun createDirectory(path: List<String>)

    /** Removes the empty directory at [path]. */
    public fun removeDirectory(path: List<String>)

    /** Removes the file or symbolic link at [path]; a directory is an error. */
    public fun unlink(path: List<String>)

    /** Moves [from] to [to] with the semantics of POSIX `rename`. */
    public fun rename(
        from: List<String>,
        to: List<String>,
    )

    /** Creates a symbolic link at [path] whose content is [target]. */
    public fun symlink(
        target: String,
        path: List<String>,
    )

    /** Creates a hard link [to] the file at [from]. */
    public fun link(
        from: List<String>,
        to: List<String>,
    )

    public fun setTimes(
        path: List<String>,
        accessed: TimeChange,
        modified: TimeChange,
    )
}

/**
 * Optional backend hook for a stable guest directory descriptor. Returned paths are scoped to the
 * opened directory and the child owns its independent lifetime, not a reference to its parent's path.
 * A preopen containing this type is borrowed; only the result of [openDirectory] is guest-owned.
 */
internal interface RetainableDirectory : WasiFileSystem {
    /** Opens an existing directory without following a link in the final component. */
    fun openDirectory(path: List<String>): OwnedDirectory
}

internal interface OwnedDirectory : RetainableDirectory, AutoCloseable

/** An open regular file. Positions are byte offsets; the WASI layer keeps the descriptor's offset. */
public interface WasiFile {
    /** Reads up to [length] bytes at [position] into [buffer] at [offset]; returns how many were read, 0 at the end. */
    public fun read(
        position: Long,
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int

    /** Writes [length] bytes from [buffer] at [offset] to the file at [position]; returns how many were written. */
    public fun write(
        position: Long,
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int

    public fun stat(): FileStat

    public fun setSize(size: Long)

    public fun setTimes(
        accessed: TimeChange,
        modified: TimeChange,
    )

    /** Flushes the file to stable storage. A file in memory has nothing to do. */
    public fun sync()

    public fun close()
}
