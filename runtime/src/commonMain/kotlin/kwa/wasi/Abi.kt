package kwa.wasi

// The constants of `wasi_snapshot_preview1`, in the order and with the values of the witx files of
// https://github.com/WebAssembly/WASI/tree/main/legacy/preview1/witx. They are the ABI guests are
// compiled against, so none of them may change.

/** The module name preview 1 guests import from. */
public const val WASI_PREVIEW1_MODULE: String = "wasi_snapshot_preview1"

/**
 * An error code. The [code] of each entry is its position in `errno`, which is what a guest sees.
 * [Success] is the zero every successful call returns.
 */
public enum class Errno {
    Success,
    TooBig,
    Access,
    AddressInUse,
    AddressNotAvailable,
    AddressFamilyNotSupported,
    Again,
    Already,
    BadFd,
    BadMessage,
    Busy,
    Canceled,
    Child,
    ConnectionAborted,
    ConnectionRefused,
    ConnectionReset,
    Deadlock,
    DestinationAddressRequired,
    Domain,
    Quota,
    Exists,
    Fault,
    FileTooBig,
    HostUnreachable,
    IdentifierRemoved,
    IllegalSequence,
    InProgress,
    Interrupted,
    Invalid,
    Io,
    IsConnected,
    IsDirectory,
    Loop,
    TooManyFiles,
    TooManyLinks,
    MessageSize,
    Multihop,
    NameTooLong,
    NetworkDown,
    NetworkReset,
    NetworkUnreachable,
    TooManyFilesInSystem,
    NoBuffers,
    NoDevice,
    NoEntry,
    NoExec,
    NoLock,
    NoLink,
    NoMemory,
    NoMessage,
    NoProtocolOption,
    NoSpace,
    NoSys,
    NotConnected,
    NotDirectory,
    NotEmpty,
    NotRecoverable,
    NotSocket,
    NotSupported,
    NotTty,
    NoDeviceOrAddress,
    Overflow,
    OwnerDead,
    Permission,
    Pipe,
    Protocol,
    ProtocolNotSupported,
    ProtocolType,
    Range,
    ReadOnlyFileSystem,
    InvalidSeek,
    NoProcess,
    Stale,
    TimedOut,
    TextBusy,
    CrossDevice,
    NotCapable,
    ;

    public val code: Int get() = ordinal
}

/** A WASI call failed with [errno]. File systems throw it; the host function returns the code. */
public class WasiException(
    public val errno: Errno,
    detail: String? = null,
) : Exception(if (detail == null) errno.name else "${errno.name}: $detail")

/** `filetype`: the [code] is the position in the witx enum. */
public enum class FileType {
    Unknown,
    BlockDevice,
    CharacterDevice,
    Directory,
    RegularFile,
    SocketDatagram,
    SocketStream,
    SymbolicLink,
    ;

    public val code: Int get() = ordinal
}

/** `clockid`. */
public enum class ClockId {
    Realtime,
    Monotonic,
    ProcessCpuTime,
    ThreadCpuTime,
}

/** `whence`. */
internal enum class Whence {
    Set,
    Current,
    End,
}

/** `eventtype`. */
internal enum class EventType {
    Clock,
    FdRead,
    FdWrite,
}

/** `advice`: fd_advise accepts these and ignores them. */
internal const val ADVICE_COUNT = 6

// fdflags
internal const val FDFLAG_APPEND = 1
internal const val FDFLAG_DSYNC = 2
internal const val FDFLAG_NONBLOCK = 4
internal const val FDFLAG_RSYNC = 8
internal const val FDFLAG_SYNC = 16

// oflags
internal const val OFLAG_CREATE = 1
internal const val OFLAG_DIRECTORY = 2
internal const val OFLAG_EXCLUSIVE = 4
internal const val OFLAG_TRUNCATE = 8

// lookupflags
internal const val LOOKUP_SYMLINK_FOLLOW = 1

// fstflags
internal const val FST_ACCESS = 1
internal const val FST_ACCESS_NOW = 2
internal const val FST_MODIFY = 4
internal const val FST_MODIFY_NOW = 8

// subclockflags
internal const val SUBSCRIPTION_CLOCK_ABSOLUTE = 1

/** `preopentype`: the only one is a directory. */
internal const val PREOPEN_TYPE_DIRECTORY = 0

/** The bits of `rights`, by position. */
internal enum class Right {
    FdDatasync,
    FdRead,
    FdSeek,
    FdFdstatSetFlags,
    FdSync,
    FdTell,
    FdWrite,
    FdAdvise,
    FdAllocate,
    PathCreateDirectory,
    PathCreateFile,
    PathLinkSource,
    PathLinkTarget,
    PathOpen,
    FdReaddir,
    PathReadlink,
    PathRenameSource,
    PathRenameTarget,
    PathFilestatGet,
    PathFilestatSetSize,
    PathFilestatSetTimes,
    FdFilestatGet,
    FdFilestatSetSize,
    FdFilestatSetTimes,
    PathSymlink,
    PathRemoveDirectory,
    PathUnlinkFile,
    PollFdReadwrite,
    SockShutdown,
    SockAccept,
    ;

    val bit: Long get() = 1L shl ordinal
}

internal fun rights(vararg rights: Right): Long = rights.fold(0L) { mask, right -> mask or right.bit }

/** Every right preview 1 defines. */
internal val ALL_RIGHTS: Long = rights(*Right.entries.toTypedArray())

/** What makes a descriptor opened by path_open readable, as in Wasmtime. */
internal val READ_RIGHTS: Long = rights(Right.FdRead, Right.FdReaddir)

/** What makes it writable. */
internal val WRITE_RIGHTS: Long =
    rights(Right.FdDatasync, Right.FdWrite, Right.FdAllocate, Right.FdFilestatSetSize)

// Sizes and field offsets of the structs guests pass by pointer, in bytes.
internal const val IOVEC_SIZE = 8
internal const val IOVEC_LENGTH = 4

internal const val FILESTAT_SIZE = 64
internal const val FILESTAT_INODE = 8
internal const val FILESTAT_TYPE = 16
internal const val FILESTAT_LINKS = 24
internal const val FILESTAT_FILE_SIZE = 32
internal const val FILESTAT_ACCESSED = 40
internal const val FILESTAT_MODIFIED = 48
internal const val FILESTAT_CHANGED = 56

internal const val FDSTAT_SIZE = 24
internal const val FDSTAT_FLAGS = 2
internal const val FDSTAT_RIGHTS_BASE = 8
internal const val FDSTAT_RIGHTS_INHERITING = 16

internal const val PRESTAT_SIZE = 8
internal const val PRESTAT_NAME_LENGTH = 4

internal const val DIRENT_SIZE = 24
internal const val DIRENT_INODE = 8
internal const val DIRENT_NAME_LENGTH = 16
internal const val DIRENT_TYPE = 20

internal const val SUBSCRIPTION_SIZE = 48
internal const val SUBSCRIPTION_TAG = 8
internal const val SUBSCRIPTION_CLOCK_ID = 16
internal const val SUBSCRIPTION_CLOCK_TIMEOUT = 24
internal const val SUBSCRIPTION_CLOCK_FLAGS = 40
internal const val SUBSCRIPTION_FD = 16

internal const val EVENT_SIZE = 32
internal const val EVENT_ERROR = 8
internal const val EVENT_TYPE = 10
internal const val EVENT_BYTES = 16

/** The first descriptor after standard input, output and error: where preopens start. */
internal const val FIRST_PREOPEN_FD = 3
