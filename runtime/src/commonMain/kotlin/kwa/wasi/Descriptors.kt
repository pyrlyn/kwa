package kwa.wasi

/** What a file descriptor of the guest refers to. */
internal sealed class Descriptor(
    var rightsBase: Long,
    var rightsInheriting: Long,
) {
    /** `fdflags`. */
    var flags: Int = 0

    abstract val type: FileType

    open fun release() {}

    fun has(right: Right): Boolean = rightsBase and right.bit != 0L

    /** Fails with [Errno.NotCapable] unless the descriptor holds [right]. */
    fun require(right: Right) {
        if (!has(right)) throw WasiException(Errno.NotCapable, "the descriptor lacks ${right.name}")
    }
}

/** Standard input, output or error. */
internal class StreamDescriptor(
    val input: WasiInput?,
    val output: WasiOutput?,
    val terminal: Boolean,
    rights: Long,
) : Descriptor(rights, 0) {
    override val type: FileType get() = if (terminal) FileType.CharacterDevice else FileType.Unknown
}

internal class FileDescriptor(
    val file: WasiFile,
    val readable: Boolean,
    val writable: Boolean,
    rights: Long,
) : Descriptor(rights, 0) {
    /** The offset fd_read, fd_write and fd_seek use. */
    var position: Long = 0

    override val type: FileType get() = FileType.RegularFile

    override fun release() = file.close()
}

/**
 * A directory: [path] inside [fileSystem]. [preopenName] is the guest path of a preopened
 * directory and null for one the guest opened itself.
 */
internal class DirectoryDescriptor(
    val fileSystem: WasiFileSystem,
    val path: List<String>,
    val preopenName: String?,
    rightsBase: Long,
    rightsInheriting: Long,
    private val owned: OwnedDirectory? = null,
) : Descriptor(rightsBase, rightsInheriting) {
    override val type: FileType get() = FileType.Directory

    override fun release() {
        owned?.close()
    }
}

/** The rights a regular file can hold. */
internal val FILE_RIGHTS: Long =
    rights(
        Right.FdDatasync,
        Right.FdRead,
        Right.FdSeek,
        Right.FdFdstatSetFlags,
        Right.FdSync,
        Right.FdTell,
        Right.FdWrite,
        Right.FdAdvise,
        Right.FdAllocate,
        Right.FdFilestatGet,
        Right.FdFilestatSetSize,
        Right.FdFilestatSetTimes,
        Right.PollFdReadwrite,
    )

/** The rights that need a file opened for reading, and for writing. */
internal val FILE_READ_RIGHTS: Long = rights(Right.FdRead)
internal val FILE_WRITE_RIGHTS: Long =
    rights(Right.FdDatasync, Right.FdWrite, Right.FdAllocate, Right.FdFilestatSetSize)

/** The rights a directory can hold. */
internal val DIRECTORY_RIGHTS: Long =
    rights(
        Right.FdFdstatSetFlags,
        Right.FdSync,
        Right.FdAdvise,
        Right.PathCreateDirectory,
        Right.PathCreateFile,
        Right.PathLinkSource,
        Right.PathLinkTarget,
        Right.PathOpen,
        Right.FdReaddir,
        Right.PathReadlink,
        Right.PathRenameSource,
        Right.PathRenameTarget,
        Right.PathFilestatGet,
        Right.PathFilestatSetSize,
        Right.PathFilestatSetTimes,
        Right.FdFilestatGet,
        Right.FdFilestatSetTimes,
        Right.PathSymlink,
        Right.PathRemoveDirectory,
        Right.PathUnlinkFile,
        Right.PollFdReadwrite,
    )

internal val STDIN_RIGHTS: Long =
    rights(Right.FdRead, Right.FdFdstatSetFlags, Right.FdFilestatGet, Right.PollFdReadwrite)
internal val STDOUT_RIGHTS: Long =
    rights(Right.FdWrite, Right.FdFdstatSetFlags, Right.FdFilestatGet, Right.PollFdReadwrite)
