package kwa.wasi

import kwa.execution.Value
import kwa.module.ValueType

private val I32 = ValueType.I32
private val I64 = ValueType.I64

private const val OFLAGS_KNOWN = OFLAG_CREATE or OFLAG_DIRECTORY or OFLAG_EXCLUSIVE or OFLAG_TRUNCATE
private const val SYNC_FLAGS = FDFLAG_DSYNC or FDFLAG_RSYNC or FDFLAG_SYNC
private const val FDFLAGS_KNOWN = FDFLAG_APPEND or FDFLAG_NONBLOCK or SYNC_FLAGS
private const val FSTFLAGS_KNOWN = FST_ACCESS or FST_ACCESS_NOW or FST_MODIFY or FST_MODIFY_NOW
private const val U32_MASK = 0xFFFF_FFFFL

/** The arguments of one call, by position. */
private class Arguments(
    val values: List<Value>,
) {
    fun int(index: Int): Int = (values[index] as Value.I32).value

    fun long(index: Int): Long = (values[index] as Value.I64).value
}

/**
 * The preview 1 functions. Each one returns an [Errno]; a [WasiException] thrown anywhere inside
 * becomes its code. Pointers are guest addresses, checked by [GuestMemory].
 */
internal class WasiCalls(
    private val wasi: Wasi,
) {
    private val memory: GuestMemory get() = wasi.guest
    private val table: HashMap<Int, Descriptor> get() = wasi.table

    private fun call(
        name: String,
        vararg parameters: ValueType,
        body: Arguments.() -> Unit,
    ): Definition =
        Definition(name, parameters.toList(), ERRNO_RESULT) { values ->
            val errno =
                try {
                    Arguments(values).body()
                    Errno.Success
                } catch (failure: WasiException) {
                    failure.errno
                }
            listOf(Value.I32(errno.code))
        }

    fun definitions(): List<Definition> =
        listOf(
            call("args_get", I32, I32) { writeStrings(wasi.argumentBytes, int(0), int(1)) },
            call("args_sizes_get", I32, I32) { writeSizes(wasi.argumentBytes, int(0), int(1)) },
            call("environ_get", I32, I32) { writeStrings(wasi.environmentBytes, int(0), int(1)) },
            call("environ_sizes_get", I32, I32) { writeSizes(wasi.environmentBytes, int(0), int(1)) },
            call("clock_res_get", I32, I32) {
                val clock = clockId(int(0))
                memory.setI64(int(1), wasi.clock.resolution(clock) ?: throw WasiException(Errno.NotSupported))
            },
            call("clock_time_get", I32, I64, I32) {
                val clock = clockId(int(0))
                memory.setI64(int(2), wasi.clock.now(clock) ?: throw WasiException(Errno.NotSupported))
            },
            call("fd_advise", I32, I64, I64, I32) { advise(int(0), long(1), long(2), int(3)) },
            call("fd_allocate", I32, I64, I64) { allocate(int(0), long(1), long(2)) },
            call("fd_close", I32) { close(int(0)) },
            call("fd_datasync", I32) { sync(int(0), Right.FdDatasync) },
            call("fd_fdstat_get", I32, I32) { fdstat(int(0), int(1)) },
            call("fd_fdstat_set_flags", I32, I32) { setFlags(int(0), int(1)) },
            call("fd_fdstat_set_rights", I32, I64, I64) { setRights(int(0), long(1), long(2)) },
            call("fd_filestat_get", I32, I32) { writeFileStat(int(1), fileStat(int(0))) },
            call("fd_filestat_set_size", I32, I64) { setSize(int(0), long(1)) },
            call("fd_filestat_set_times", I32, I64, I64, I32) { setFdTimes(int(0), long(1), long(2), int(3)) },
            call("fd_pread", I32, I32, I32, I64, I32) { memory.setI32(int(4), pread(int(0), int(1), int(2), long(3), int(4))) },
            call("fd_prestat_get", I32, I32) { prestat(int(0), int(1)) },
            call("fd_prestat_dir_name", I32, I32, I32) { prestatName(int(0), int(1), int(2)) },
            call("fd_pwrite", I32, I32, I32, I64, I32) { memory.setI32(int(4), pwrite(int(0), int(1), int(2), long(3), int(4))) },
            call("fd_read", I32, I32, I32, I32) { memory.setI32(int(3), read(int(0), int(1), int(2), int(3))) },
            call("fd_readdir", I32, I32, I32, I64, I32) { memory.setI32(int(4), readDirectory(int(0), int(1), int(2), long(3))) },
            call("fd_renumber", I32, I32) { renumber(int(0), int(1)) },
            call("fd_seek", I32, I64, I32, I32) { memory.setI64(int(3), seek(int(0), long(1), int(2), int(3))) },
            call("fd_sync", I32) { sync(int(0), Right.FdSync) },
            call("fd_tell", I32, I32) { memory.setI64(int(1), seek(int(0), 0, Whence.Current.ordinal, int(1))) },
            call("fd_write", I32, I32, I32, I32) { memory.setI32(int(3), write(int(0), int(1), int(2), int(3))) },
            call("path_create_directory", I32, I32, I32) { createDirectory(int(0), path(int(1), int(2))) },
            call("path_filestat_get", I32, I32, I32, I32, I32) {
                writeFileStat(int(4), pathStat(int(0), int(1), path(int(2), int(3))))
            },
            call("path_filestat_set_times", I32, I32, I32, I32, I64, I64, I32) {
                setPathTimes(int(0), int(1), path(int(2), int(3)), long(4), long(5), int(6))
            },
            call("path_link", I32, I32, I32, I32, I32, I32, I32) {
                link(int(0), int(1), path(int(2), int(3)), int(4), path(int(5), int(6)))
            },
            call("path_open", I32, I32, I32, I32, I32, I64, I64, I32, I32) {
                memory.setI32(int(8), open(int(0), int(1), path(int(2), int(3)), int(4), long(5), int(7), int(8)))
            },
            call("path_readlink", I32, I32, I32, I32, I32, I32) {
                memory.setI32(int(5), readLink(int(0), path(int(1), int(2)), int(3), int(4)))
            },
            call("path_remove_directory", I32, I32, I32) { removeDirectory(int(0), path(int(1), int(2))) },
            call("path_rename", I32, I32, I32, I32, I32, I32) {
                rename(int(0), path(int(1), int(2)), int(3), path(int(4), int(5)))
            },
            call("path_symlink", I32, I32, I32, I32, I32) { symlink(path(int(0), int(1)), int(2), path(int(3), int(4))) },
            call("path_unlink_file", I32, I32, I32) { unlink(int(0), path(int(1), int(2))) },
            call("poll_oneoff", I32, I32, I32, I32) { memory.setI32(int(3), poll(int(0), int(1), int(2))) },
            Definition("proc_exit", listOf(I32), emptyList()) { values -> throw WasiExit(Arguments(values).int(0)) },
            call("proc_raise", I32) { throw WasiException(Errno.NoSys, "signals") },
            call("sched_yield") {},
            call("random_get", I32, I32) {
                val start = memory.check(int(0), int(1))
                wasi.random.fill(memory.bytes, start, int(1))
            },
            call("sock_accept", I32, I32, I32) { notSocket(int(0)) },
            call("sock_recv", I32, I32, I32, I32, I32, I32) { notSocket(int(0)) },
            call("sock_send", I32, I32, I32, I32, I32) { notSocket(int(0)) },
            call("sock_shutdown", I32, I32) { notSocket(int(0)) },
        )

    // Arguments and environment.

    /** `args_get`/`environ_get`: an array of pointers at [pointers], NUL-terminated strings at [buffer]. */
    private fun writeStrings(
        strings: List<ByteArray>,
        pointers: Int,
        buffer: Int,
    ) {
        var at = buffer
        for ((index, bytes) in strings.withIndex()) {
            memory.setI32(pointers + index * Int.SIZE_BYTES, at)
            memory.write(at, bytes)
            memory.setU8(at + bytes.size, 0)
            at += bytes.size + 1
        }
    }

    private fun writeSizes(
        strings: List<ByteArray>,
        count: Int,
        size: Int,
    ) {
        memory.setI32(count, strings.size)
        memory.setI32(size, strings.sumOf { it.size + 1 })
    }

    private fun clockId(id: Int): ClockId = ClockId.entries.getOrNull(id) ?: throw WasiException(Errno.Invalid, "clock $id")

    // Descriptors.

    private fun descriptor(fd: Int): Descriptor = table[fd] ?: throw WasiException(Errno.BadFd, "descriptor $fd")

    private fun directory(fd: Int): DirectoryDescriptor =
        descriptor(fd) as? DirectoryDescriptor ?: throw WasiException(Errno.NotDirectory, "descriptor $fd")

    /** The regular file behind [fd]; a directory fails with [onDirectory], a stream with [onStream]. */
    private fun file(
        fd: Int,
        onDirectory: Errno = Errno.BadFd,
        onStream: Errno = Errno.BadFd,
    ): FileDescriptor =
        when (val descriptor = descriptor(fd)) {
            is FileDescriptor -> descriptor
            is DirectoryDescriptor -> throw WasiException(onDirectory, "descriptor $fd is a directory")
            is StreamDescriptor -> throw WasiException(onStream, "descriptor $fd is a stream")
        }

    private fun close(fd: Int) {
        val descriptor = table.remove(fd) ?: throw WasiException(Errno.BadFd, "descriptor $fd")
        descriptor.release()
    }

    private fun renumber(
        from: Int,
        to: Int,
    ) {
        val moving = descriptor(from)
        descriptor(to)
        if (from == to) return
        close(to)
        table.remove(from)
        table[to] = moving
    }

    private fun fdstat(
        fd: Int,
        address: Int,
    ) {
        val descriptor = descriptor(fd)
        memory.fill(address, FDSTAT_SIZE, 0)
        memory.setU8(address, descriptor.type.code)
        memory.setU16(address + FDSTAT_FLAGS, descriptor.flags)
        memory.setI64(address + FDSTAT_RIGHTS_BASE, descriptor.rightsBase)
        memory.setI64(address + FDSTAT_RIGHTS_INHERITING, descriptor.rightsInheriting)
    }

    private fun setFlags(
        fd: Int,
        flags: Int,
    ) {
        val descriptor = descriptor(fd)
        descriptor.require(Right.FdFdstatSetFlags)
        if (flags and FDFLAGS_KNOWN.inv() != 0) throw WasiException(Errno.Invalid, "fdflags $flags")
        if (descriptor !is FileDescriptor && flags and (FDFLAG_APPEND or SYNC_FLAGS) != 0) {
            throw WasiException(Errno.NotSupported, "fdflags $flags on a ${descriptor.type.name}")
        }
        descriptor.flags = flags
    }

    private fun setRights(
        fd: Int,
        base: Long,
        inheriting: Long,
    ) {
        val descriptor = descriptor(fd)
        if (base and descriptor.rightsBase.inv() != 0L || inheriting and descriptor.rightsInheriting.inv() != 0L) {
            throw WasiException(Errno.NotCapable, "a descriptor cannot gain rights")
        }
        descriptor.rightsBase = base
        descriptor.rightsInheriting = inheriting
    }

    private fun prestat(
        fd: Int,
        address: Int,
    ) {
        val name = preopenName(fd)
        memory.fill(address, PRESTAT_SIZE, 0)
        memory.setU8(address, PREOPEN_TYPE_DIRECTORY)
        memory.setI32(address + PRESTAT_NAME_LENGTH, name.size)
    }

    private fun prestatName(
        fd: Int,
        address: Int,
        length: Int,
    ) {
        val name = preopenName(fd)
        if ((length.toLong() and U32_MASK) < name.size) throw WasiException(Errno.NameTooLong, "the buffer is too small")
        memory.write(address, name)
    }

    private fun preopenName(fd: Int): ByteArray {
        val descriptor = descriptor(fd) as? DirectoryDescriptor
        return descriptor?.preopenName?.encodeToByteArray() ?: throw WasiException(Errno.BadFd, "descriptor $fd is not preopened")
    }

    // Reading and writing.

    /** Validates every non-empty iovec before any I/O so a bad buffer never leaves partial side effects. */
    private fun checkedBuffers(
        buffers: Int,
        count: Int,
    ): List<Pair<Int, Int>> =
        memory.buffers(buffers, count).mapNotNull { (address, length) ->
            if (length == 0) null else memory.check(address, length) to length
        }

    private fun read(
        fd: Int,
        buffers: Int,
        count: Int,
        resultAddress: Int,
    ): Int =
        when (val descriptor = descriptor(fd)) {
            is StreamDescriptor -> {
                val input = descriptor.input ?: throw WasiException(Errno.BadFd, "descriptor $fd is not readable")
                descriptor.require(Right.FdRead)
                memory.check(resultAddress, Int.SIZE_BYTES)
                val spans = checkedBuffers(buffers, count)
                var total = 0
                for ((start, length) in spans) {
                    val read = input.read(memory.bytes, start, length)
                    total += read
                    if (read < length) break
                }
                total
            }

            is FileDescriptor -> {
                val read = readFile(descriptor, descriptor.position, buffers, count, resultAddress)
                descriptor.position += read
                read
            }

            is DirectoryDescriptor -> {
                throw WasiException(Errno.IsDirectory, "descriptor $fd is a directory")
            }
        }

    private fun pread(
        fd: Int,
        buffers: Int,
        count: Int,
        offset: Long,
        resultAddress: Int,
    ): Int {
        val descriptor = file(fd, onDirectory = Errno.IsDirectory, onStream = Errno.InvalidSeek)
        if (offset < 0) throw WasiException(Errno.Invalid, "a negative offset")
        return readFile(descriptor, offset, buffers, count, resultAddress)
    }

    private fun readFile(
        descriptor: FileDescriptor,
        position: Long,
        buffers: Int,
        count: Int,
        resultAddress: Int,
    ): Int {
        if (!descriptor.readable) throw WasiException(Errno.BadFd, "the file is not open for reading")
        descriptor.require(Right.FdRead)
        memory.check(resultAddress, Int.SIZE_BYTES)
        val spans = checkedBuffers(buffers, count)
        var total = 0
        for ((start, length) in spans) {
            val read = descriptor.file.read(position + total, memory.bytes, start, length)
            total += read
            if (read < length) break
        }
        return total
    }

    private fun write(
        fd: Int,
        buffers: Int,
        count: Int,
        resultAddress: Int,
    ): Int =
        when (val descriptor = descriptor(fd)) {
            is StreamDescriptor -> {
                val output = descriptor.output ?: throw WasiException(Errno.BadFd, "descriptor $fd is not writable")
                descriptor.require(Right.FdWrite)
                memory.check(resultAddress, Int.SIZE_BYTES)
                val spans = checkedBuffers(buffers, count)
                var total = 0
                for ((start, length) in spans) {
                    output.write(memory.bytes, start, length)
                    total += length
                }
                total
            }

            is FileDescriptor -> {
                val position = if (descriptor.flags and FDFLAG_APPEND != 0) descriptor.file.stat().size else descriptor.position
                val written = writeFile(descriptor, position, buffers, count, resultAddress)
                descriptor.position = position + written
                written
            }

            is DirectoryDescriptor -> {
                throw WasiException(Errno.IsDirectory, "descriptor $fd is a directory")
            }
        }

    private fun pwrite(
        fd: Int,
        buffers: Int,
        count: Int,
        offset: Long,
        resultAddress: Int,
    ): Int {
        val descriptor = file(fd, onDirectory = Errno.IsDirectory, onStream = Errno.InvalidSeek)
        if (offset < 0) throw WasiException(Errno.Invalid, "a negative offset")
        return writeFile(descriptor, offset, buffers, count, resultAddress)
    }

    private fun writeFile(
        descriptor: FileDescriptor,
        position: Long,
        buffers: Int,
        count: Int,
        resultAddress: Int,
    ): Int {
        if (!descriptor.writable) throw WasiException(Errno.BadFd, "the file is not open for writing")
        descriptor.require(Right.FdWrite)
        memory.check(resultAddress, Int.SIZE_BYTES)
        val spans = checkedBuffers(buffers, count)
        var total = 0
        for ((start, length) in spans) {
            total += descriptor.file.write(position + total, memory.bytes, start, length)
        }
        if (descriptor.flags and SYNC_FLAGS != 0) descriptor.file.sync()
        return total
    }

    private fun seek(
        fd: Int,
        offset: Long,
        whence: Int,
        resultAddress: Int,
    ): Long {
        val descriptor = file(fd, onDirectory = Errno.BadFd, onStream = Errno.InvalidSeek)
        val origin = Whence.entries.getOrNull(whence) ?: throw WasiException(Errno.Invalid, "whence $whence")
        descriptor.require(if (origin == Whence.Current && offset == 0L) Right.FdTell else Right.FdSeek)
        memory.check(resultAddress, Long.SIZE_BYTES)
        val position =
            when (origin) {
                Whence.Set -> offset
                Whence.Current -> descriptor.position + offset
                Whence.End -> descriptor.file.stat().size + offset
            }
        if (position < 0) throw WasiException(Errno.Invalid, "a negative position")
        descriptor.position = position
        return position
    }

    private fun advise(
        fd: Int,
        offset: Long,
        length: Long,
        advice: Int,
    ) {
        val descriptor = file(fd, onStream = Errno.InvalidSeek)
        descriptor.require(Right.FdAdvise)
        if (advice !in 0 until ADVICE_COUNT || offset < 0 || length < 0) throw WasiException(Errno.Invalid, "advice $advice")
    }

    private fun allocate(
        fd: Int,
        offset: Long,
        length: Long,
    ) {
        val descriptor = file(fd)
        if (!descriptor.writable) throw WasiException(Errno.BadFd, "the file is not open for writing")
        descriptor.require(Right.FdAllocate)
        if (offset < 0 || length < 0 || offset > Long.MAX_VALUE - length) throw WasiException(Errno.Invalid, "a bad range")
        if (offset + length > descriptor.file.stat().size) descriptor.file.setSize(offset + length)
    }

    private fun sync(
        fd: Int,
        right: Right,
    ) {
        when (val descriptor = descriptor(fd)) {
            is FileDescriptor -> {
                descriptor.require(right)
                descriptor.file.sync()
            }

            is DirectoryDescriptor -> {}

            is StreamDescriptor -> {
                throw WasiException(Errno.Invalid, "descriptor $fd is a stream")
            }
        }
    }

    // Metadata.

    private fun fileStat(fd: Int): FileStat =
        when (val descriptor = descriptor(fd)) {
            is FileDescriptor -> {
                descriptor.require(Right.FdFilestatGet)
                descriptor.file.stat()
            }

            is DirectoryDescriptor -> {
                descriptor.require(Right.FdFilestatGet)
                descriptor.fileSystem.stat(descriptor.path)
            }

            is StreamDescriptor -> {
                FileStat(0, 0, descriptor.type, 1, 0, 0, 0, 0)
            }
        }

    private fun writeFileStat(
        address: Int,
        stat: FileStat,
    ) {
        memory.fill(address, FILESTAT_SIZE, 0)
        memory.setI64(address, stat.device)
        memory.setI64(address + FILESTAT_INODE, stat.inode)
        memory.setU8(address + FILESTAT_TYPE, stat.type.code)
        memory.setI64(address + FILESTAT_LINKS, stat.links)
        memory.setI64(address + FILESTAT_FILE_SIZE, stat.size)
        memory.setI64(address + FILESTAT_ACCESSED, stat.accessed)
        memory.setI64(address + FILESTAT_MODIFIED, stat.modified)
        memory.setI64(address + FILESTAT_CHANGED, stat.changed)
    }

    private fun setSize(
        fd: Int,
        size: Long,
    ) {
        val descriptor = file(fd, onDirectory = Errno.IsDirectory, onStream = Errno.Invalid)
        if (!descriptor.writable) throw WasiException(Errno.BadFd, "the file is not open for writing")
        descriptor.require(Right.FdFilestatSetSize)
        if (size < 0) throw WasiException(Errno.Invalid, "a negative size")
        descriptor.file.setSize(size)
    }

    private fun timeChanges(
        accessed: Long,
        modified: Long,
        flags: Int,
    ): Pair<TimeChange, TimeChange> {
        if (flags and FSTFLAGS_KNOWN.inv() != 0) throw WasiException(Errno.Invalid, "fstflags $flags")
        fun change(
            time: Long,
            set: Int,
            now: Int,
        ): TimeChange {
            val setting = flags and set != 0
            val current = flags and now != 0
            if (setting && current) throw WasiException(Errno.Invalid, "fstflags $flags")
            return when {
                current -> TimeChange.Now
                setting -> TimeChange.At(time)
                else -> TimeChange.Keep
            }
        }
        return change(accessed, FST_ACCESS, FST_ACCESS_NOW) to change(modified, FST_MODIFY, FST_MODIFY_NOW)
    }

    private fun setFdTimes(
        fd: Int,
        accessed: Long,
        modified: Long,
        flags: Int,
    ) {
        val (access, modify) = timeChanges(accessed, modified, flags)
        when (val descriptor = descriptor(fd)) {
            is FileDescriptor -> {
                descriptor.require(Right.FdFilestatSetTimes)
                descriptor.file.setTimes(access, modify)
            }

            is DirectoryDescriptor -> {
                descriptor.require(Right.FdFilestatSetTimes)
                descriptor.fileSystem.setTimes(descriptor.path, access, modify)
            }

            is StreamDescriptor -> {
                throw WasiException(Errno.Invalid, "descriptor $fd is a stream")
            }
        }
    }

    private fun readDirectory(
        fd: Int,
        buffer: Int,
        length: Int,
        cookie: Long,
    ): Int {
        val directory = descriptor(fd) as? DirectoryDescriptor ?: throw WasiException(Errno.NotDirectory, "descriptor $fd")
        directory.require(Right.FdReaddir)
        val fileSystem = directory.fileSystem
        val self = fileSystem.stat(directory.path).inode
        val parent = if (directory.path.isEmpty()) self else fileSystem.stat(directory.path.dropLast(1)).inode
        val entries =
            listOf(DirectoryEntry(".", FileType.Directory, self), DirectoryEntry("..", FileType.Directory, parent)) +
                fileSystem.list(directory.path)
        val capacity = length.toLong() and U32_MASK
        memory.check(buffer, length)
        var used = 0L
        if (cookie < 0 || cookie >= entries.size) return 0
        val header = ByteArray(DIRENT_SIZE)
        for (index in cookie.toInt() until entries.size) {
            val entry = entries[index]
            val name = entry.name.encodeToByteArray()
            header.fill(0)
            putLong(header, 0, index + 1L)
            putLong(header, DIRENT_INODE, entry.inode)
            putLong(header, DIRENT_NAME_LENGTH, name.size.toLong(), Int.SIZE_BYTES)
            header[DIRENT_TYPE] = entry.type.code.toByte()
            for (part in listOf(header, name)) {
                val room = minOf(capacity - used, part.size.toLong()).toInt()
                memory.write(buffer + used.toInt(), part, room)
                used += room
                if (used == capacity) return used.toInt()
            }
        }
        return used.toInt()
    }

    private fun putLong(
        target: ByteArray,
        offset: Int,
        value: Long,
        size: Int = Long.SIZE_BYTES,
    ) {
        for (index in 0 until size) target[offset + index] = (value ushr (index * Byte.SIZE_BITS)).toByte()
    }

    // Paths.

    private fun path(
        address: Int,
        length: Int,
    ): String = memory.string(address, length)

    private fun stat(
        fileSystem: WasiFileSystem,
        path: List<String>,
    ): FileStat? =
        try {
            fileSystem.stat(path)
        } catch (missing: WasiException) {
            if (missing.errno == Errno.NoEntry) null else throw missing
        }

    private fun open(
        fd: Int,
        lookup: Int,
        path: String,
        oflags: Int,
        requested: Long,
        fdflags: Int,
        resultAddress: Int,
    ): Int {
        val directory = directory(fd)
        directory.require(Right.PathOpen)
        if (oflags and OFLAGS_KNOWN.inv() != 0) throw WasiException(Errno.Invalid, "oflags $oflags")
        if (fdflags and FDFLAGS_KNOWN.inv() != 0) throw WasiException(Errno.Invalid, "fdflags $fdflags")
        memory.check(resultAddress, Int.SIZE_BYTES)
        val create = oflags and OFLAG_CREATE != 0
        val exclusive = oflags and OFLAG_EXCLUSIVE != 0
        val truncate = oflags and OFLAG_TRUNCATE != 0
        val directoryOnly = oflags and OFLAG_DIRECTORY != 0
        if (create) directory.require(Right.PathCreateFile)
        if (truncate) directory.require(Right.PathFilestatSetSize)
        val fileSystem = directory.fileSystem
        val resolved = resolvePath(fileSystem, directory.path, path, lookup and LOOKUP_SYMLINK_FOLLOW != 0)
        val existing = stat(fileSystem, resolved.components)
        val writable = requested and WRITE_RIGHTS != 0L || fdflags and FDFLAG_APPEND != 0
        val readable = requested and READ_RIGHTS != 0L || !writable
        val opened: Descriptor =
            when {
                existing?.type == FileType.Directory -> {
                    if (create && exclusive) throw WasiException(Errno.Exists, path)
                    if (writable || truncate) throw WasiException(Errno.IsDirectory, path)
                    val owned = (fileSystem as? RetainableDirectory)?.openDirectory(resolved.components)
                    DirectoryDescriptor(
                        owned ?: fileSystem,
                        if (owned == null) resolved.components else emptyList(),
                        null,
                        DIRECTORY_RIGHTS and directory.rightsInheriting,
                        directory.rightsInheriting,
                        owned,
                    )
                }

                existing?.type == FileType.SymbolicLink -> {
                    throw WasiException(if (create && exclusive) Errno.Exists else Errno.Loop, path)
                }

                existing != null && create && exclusive -> {
                    throw WasiException(Errno.Exists, path)
                }

                directoryOnly || resolved.trailingSlash -> {
                    throw WasiException(
                        when {
                            existing != null -> Errno.NotDirectory
                            create && !directoryOnly -> Errno.IsDirectory
                            else -> Errno.NoEntry
                        },
                        path,
                    )
                }

                else -> {
                    val mode = (if (readable) FILE_READ_RIGHTS else 0L) or (if (writable) FILE_WRITE_RIGHTS else 0L)
                    if (mode and directory.rightsInheriting != mode) {
                        throw WasiException(Errno.NotCapable, "the directory does not pass on the rights to open $path")
                    }
                    val file = fileSystem.openFile(resolved.components, readable, writable, create, exclusive, truncate)
                    val other = FILE_RIGHTS and (FILE_READ_RIGHTS or FILE_WRITE_RIGHTS).inv()
                    FileDescriptor(file, readable, writable, (other or mode) and directory.rightsInheriting)
                }
            }
        opened.flags = if (opened is FileDescriptor) fdflags else fdflags and FDFLAG_NONBLOCK
        return wasi.allocate(opened)
    }

    private fun pathStat(
        fd: Int,
        lookup: Int,
        path: String,
    ): FileStat {
        val directory = directory(fd)
        directory.require(Right.PathFilestatGet)
        val resolved = resolvePath(directory.fileSystem, directory.path, path, lookup and LOOKUP_SYMLINK_FOLLOW != 0)
        val stat = directory.fileSystem.stat(resolved.components)
        if (resolved.trailingSlash && stat.type != FileType.Directory) throw WasiException(Errno.NotDirectory, path)
        return stat
    }

    private fun setPathTimes(
        fd: Int,
        lookup: Int,
        path: String,
        accessed: Long,
        modified: Long,
        flags: Int,
    ) {
        val (access, modify) = timeChanges(accessed, modified, flags)
        val directory = directory(fd)
        directory.require(Right.PathFilestatSetTimes)
        val resolved = resolvePath(directory.fileSystem, directory.path, path, lookup and LOOKUP_SYMLINK_FOLLOW != 0)
        val stat = directory.fileSystem.stat(resolved.components)
        if (resolved.trailingSlash && stat.type != FileType.Directory) throw WasiException(Errno.NotDirectory, path)
        directory.fileSystem.setTimes(resolved.components, access, modify)
    }

    private fun createDirectory(
        fd: Int,
        path: String,
    ) {
        val directory = directory(fd)
        directory.require(Right.PathCreateDirectory)
        val resolved = resolvePath(directory.fileSystem, directory.path, path, followLast = false)
        if (stat(directory.fileSystem, resolved.components) != null) throw WasiException(Errno.Exists, path)
        directory.fileSystem.createDirectory(resolved.components)
    }

    private fun removeDirectory(
        fd: Int,
        path: String,
    ) {
        val directory = directory(fd)
        directory.require(Right.PathRemoveDirectory)
        val resolved = resolvePath(directory.fileSystem, directory.path, path, followLast = false)
        if (resolved.components.size <= directory.path.size) throw WasiException(Errno.Invalid, "cannot remove $path")
        val stat = directory.fileSystem.stat(resolved.components)
        if (stat.type != FileType.Directory) throw WasiException(Errno.NotDirectory, path)
        directory.fileSystem.removeDirectory(resolved.components)
    }

    private fun unlink(
        fd: Int,
        path: String,
    ) {
        val directory = directory(fd)
        directory.require(Right.PathUnlinkFile)
        val resolved = resolvePath(directory.fileSystem, directory.path, path, followLast = false)
        val stat = directory.fileSystem.stat(resolved.components)
        if (stat.type == FileType.Directory) throw WasiException(Errno.IsDirectory, path)
        if (resolved.trailingSlash) throw WasiException(Errno.NotDirectory, path)
        directory.fileSystem.unlink(resolved.components)
    }

    private fun rename(
        fromFd: Int,
        from: String,
        toFd: Int,
        to: String,
    ) {
        val source = directory(fromFd)
        val target = directory(toFd)
        source.require(Right.PathRenameSource)
        target.require(Right.PathRenameTarget)
        if (source.fileSystem !== target.fileSystem) throw WasiException(Errno.CrossDevice, "a rename across preopens")
        val old = resolvePath(source.fileSystem, source.path, from, followLast = false)
        val new = resolvePath(target.fileSystem, target.path, to, followLast = false)
        val stat = source.fileSystem.stat(old.components)
        if (old.components.size <= source.path.size || new.components.size <= target.path.size) {
            throw WasiException(Errno.Busy, "cannot rename a directory descriptor's own directory")
        }
        if ((old.trailingSlash || new.trailingSlash) && stat.type != FileType.Directory) {
            throw WasiException(Errno.NotDirectory, from)
        }
        source.fileSystem.rename(old.components, new.components)
    }

    private fun link(
        fromFd: Int,
        lookup: Int,
        from: String,
        toFd: Int,
        to: String,
    ) {
        val source = directory(fromFd)
        val target = directory(toFd)
        source.require(Right.PathLinkSource)
        target.require(Right.PathLinkTarget)
        if (source.fileSystem !== target.fileSystem) throw WasiException(Errno.CrossDevice, "a link across preopens")
        val old = resolvePath(source.fileSystem, source.path, from, lookup and LOOKUP_SYMLINK_FOLLOW != 0)
        val new = resolvePath(target.fileSystem, target.path, to, followLast = false)
        val stat = source.fileSystem.stat(old.components)
        if (stat.type == FileType.Directory) throw WasiException(Errno.Permission, "a hard link to a directory")
        if (old.trailingSlash) throw WasiException(Errno.NotDirectory, from)
        if (stat(target.fileSystem, new.components) != null) throw WasiException(Errno.Exists, to)
        // A new name with a trailing slash names a directory that does not exist.
        if (new.trailingSlash) throw WasiException(Errno.NoEntry, to)
        source.fileSystem.link(old.components, new.components)
    }

    private fun readLink(
        fd: Int,
        path: String,
        buffer: Int,
        length: Int,
    ): Int {
        val directory = directory(fd)
        directory.require(Right.PathReadlink)
        val resolved = resolvePath(directory.fileSystem, directory.path, path, followLast = false)
        val stat = directory.fileSystem.stat(resolved.components)
        if (stat.type != FileType.SymbolicLink) throw WasiException(Errno.Invalid, "$path is not a symbolic link")
        val target = directory.fileSystem.readLink(resolved.components).encodeToByteArray()
        val count = minOf(length.toLong() and U32_MASK, target.size.toLong()).toInt()
        memory.write(buffer, target, count)
        return count
    }

    private fun symlink(
        target: String,
        fd: Int,
        path: String,
    ) {
        val directory = directory(fd)
        directory.require(Right.PathSymlink)
        if (target.isEmpty()) throw WasiException(Errno.NoEntry, "an empty symbolic link")
        if (NUL in target) throw WasiException(Errno.Invalid, "a NUL in a symbolic link target")
        // Such a link could never be followed inside the sandbox, see resolvePath.
        if (target.startsWith("/")) throw WasiException(SANDBOX_ESCAPE, "a link to an absolute path")
        val resolved = resolvePath(directory.fileSystem, directory.path, path, followLast = false)
        if (stat(directory.fileSystem, resolved.components) != null) throw WasiException(Errno.Exists, path)
        if (resolved.trailingSlash) throw WasiException(Errno.NoEntry, path)
        directory.fileSystem.symlink(target, resolved.components)
    }

    private fun notSocket(fd: Int) {
        descriptor(fd)
        throw WasiException(Errno.NotSocket, "descriptor $fd")
    }

    // poll_oneoff.

    private class Event(
        val userdata: Long,
        val type: EventType,
        val error: Errno = Errno.Success,
        val bytes: Long = 0,
    )

    /**
     * Descriptors are always ready: files and directories never block, and a standard stream is
     * reported ready so that the guest's next call blocks instead, if it has to. Clocks sleep the
     * calling thread until the earliest deadline when nothing else is ready.
     */
    private fun poll(
        subscriptions: Int,
        events: Int,
        count: Int,
    ): Int {
        if (count == 0) throw WasiException(Errno.Invalid, "no subscriptions")
        val total = count.toLong() and U32_MASK
        if (total * SUBSCRIPTION_SIZE > Int.MAX_VALUE || total * EVENT_SIZE > Int.MAX_VALUE) {
            throw WasiException(Errno.Fault, "$total subscriptions")
        }
        memory.check(subscriptions, (total * SUBSCRIPTION_SIZE).toInt())
        memory.check(events, (total * EVENT_SIZE).toInt())
        val ready = ArrayList<Event>()
        val timers = ArrayList<Pair<Long, Long>>()
        for (index in 0 until total.toInt()) {
            val at = subscriptions + index * SUBSCRIPTION_SIZE
            val userdata = memory.i64(at)
            val type = EventType.entries.getOrNull(memory.u8(at + SUBSCRIPTION_TAG)) ?: throw WasiException(Errno.Invalid, "an event type")
            when (type) {
                EventType.Clock -> {
                    val clock = ClockId.entries.getOrNull(memory.i32(at + SUBSCRIPTION_CLOCK_ID))
                    val now = clock?.let { wasi.clock.now(it) }
                    if (clock == null || now == null) {
                        ready += Event(userdata, type, Errno.Invalid)
                    } else {
                        val timeout = memory.i64(at + SUBSCRIPTION_CLOCK_TIMEOUT).toULong()
                        val absolute = memory.u16(at + SUBSCRIPTION_CLOCK_FLAGS) and SUBSCRIPTION_CLOCK_ABSOLUTE != 0
                        val delay =
                            if (absolute) {
                                val current = now.toULong()
                                if (timeout <= current) 0UL else timeout - current
                            } else {
                                timeout
                            }
                        timers += userdata to delay.coerceAtMost(Long.MAX_VALUE.toULong()).toLong()
                    }
                }

                EventType.FdRead, EventType.FdWrite -> {
                    val fd = memory.i32(at + SUBSCRIPTION_FD)
                    val descriptor = table[fd]
                    ready +=
                        when {
                            descriptor == null -> {
                                Event(userdata, type, Errno.BadFd)
                            }

                            !descriptor.has(Right.PollFdReadwrite) -> {
                                Event(userdata, type, Errno.NotCapable)
                            }

                            descriptor is FileDescriptor && type == EventType.FdRead -> {
                                Event(userdata, type, bytes = maxOf(0L, descriptor.file.stat().size - descriptor.position))
                            }

                            else -> {
                                Event(userdata, type)
                            }
                        }
                }
            }
        }
        if (ready.isEmpty()) {
            val earliest = timers.minOf { it.second }
            if (earliest > 0) wasi.clock.sleep(earliest)
            timers.filter { it.second <= earliest }.forEach { ready += Event(it.first, EventType.Clock) }
        }
        for ((index, event) in ready.withIndex()) {
            val at = events + index * EVENT_SIZE
            memory.fill(at, EVENT_SIZE, 0)
            memory.setI64(at, event.userdata)
            memory.setU16(at + EVENT_ERROR, event.error.code)
            memory.setU8(at + EVENT_TYPE, event.type.ordinal)
            memory.setI64(at + EVENT_BYTES, event.bytes)
        }
        return ready.size
    }
}
