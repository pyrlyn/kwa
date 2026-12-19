package kwa.wasi

import platform.posix.E2BIG
import platform.posix.EACCES
import platform.posix.EAGAIN
import platform.posix.EBADF
import platform.posix.EBUSY
import platform.posix.EDQUOT
import platform.posix.EEXIST
import platform.posix.EFAULT
import platform.posix.EFBIG
import platform.posix.EINTR
import platform.posix.EINVAL
import platform.posix.EIO
import platform.posix.EISDIR
import platform.posix.ELOOP
import platform.posix.EMFILE
import platform.posix.EMLINK
import platform.posix.ENAMETOOLONG
import platform.posix.ENFILE
import platform.posix.ENOENT
import platform.posix.ENOMEM
import platform.posix.ENOSPC
import platform.posix.ENOSYS
import platform.posix.ENOTDIR
import platform.posix.ENOTEMPTY
import platform.posix.ENOTSUP
import platform.posix.ENXIO
import platform.posix.EOPNOTSUPP
import platform.posix.EOVERFLOW
import platform.posix.EPERM
import platform.posix.EPIPE
import platform.posix.EROFS
import platform.posix.ESPIPE
import platform.posix.ETXTBSY
import platform.posix.EXDEV

/** The WASI code for a host `errno`. One WASI has no name for becomes [Errno.Io]. */
internal fun posixErrno(code: Int): Errno =
    when (code) {
        E2BIG -> Errno.TooBig
        EACCES -> Errno.Access
        EAGAIN -> Errno.Again
        EBADF -> Errno.BadFd
        EBUSY -> Errno.Busy
        EDQUOT -> Errno.Quota
        EEXIST -> Errno.Exists
        EFAULT -> Errno.Fault
        EFBIG -> Errno.FileTooBig
        EINTR -> Errno.Interrupted
        EINVAL -> Errno.Invalid
        EIO -> Errno.Io
        EISDIR -> Errno.IsDirectory
        ELOOP -> Errno.Loop
        EMFILE -> Errno.TooManyFiles
        EMLINK -> Errno.TooManyLinks
        ENAMETOOLONG -> Errno.NameTooLong
        ENFILE -> Errno.TooManyFilesInSystem
        ENOENT -> Errno.NoEntry
        ENOMEM -> Errno.NoMemory
        ENOSPC -> Errno.NoSpace
        ENOSYS -> Errno.NoSys
        ENOTDIR -> Errno.NotDirectory
        ENOTEMPTY -> Errno.NotEmpty
        ENOTSUP, EOPNOTSUPP -> Errno.NotSupported
        ENXIO -> Errno.NoDeviceOrAddress
        EOVERFLOW -> Errno.Overflow
        EPERM -> Errno.Permission
        EPIPE -> Errno.Pipe
        EROFS -> Errno.ReadOnlyFileSystem
        ESPIPE -> Errno.InvalidSeek
        ETXTBSY -> Errno.TextBusy
        EXDEV -> Errno.CrossDevice
        else -> Errno.Io
    }
