package kwa.wasi

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val NO_FLAGS = 0

class WasiFilesTest {
    @Test
    fun preopenIsDescribed() {
        val harness = Harness()
        harness.ok("fd_prestat_get", SANDBOX_FD, RESULT)
        assertEquals(PREOPEN_TYPE_DIRECTORY, harness.u8(RESULT))
        assertEquals(SANDBOX.length, harness.i32(RESULT + PRESTAT_NAME_LENGTH))
        harness.ok("fd_prestat_dir_name", SANDBOX_FD, BUFFER, SANDBOX.length)
        assertEquals(SANDBOX, harness.text(BUFFER, SANDBOX.length))
        assertEquals(Errno.NameTooLong, harness.call("fd_prestat_dir_name", SANDBOX_FD, BUFFER, 1))
        assertEquals(Errno.BadFd, harness.call("fd_prestat_get", SANDBOX_FD + 1, RESULT))
        harness.ok("fd_fdstat_get", SANDBOX_FD, RESULT)
        assertEquals(FileType.Directory.code, harness.u8(RESULT))
        assertEquals(DIRECTORY_RIGHTS, harness.i64(RESULT + FDSTAT_RIGHTS_BASE))
        assertEquals(ALL_RIGHTS, harness.i64(RESULT + FDSTAT_RIGHTS_INHERITING))
    }

    @Test
    fun createWriteSeekAndRead() {
        val harness = Harness()
        val fd = harness.open("notes.txt", OFLAG_CREATE or OFLAG_EXCLUSIVE)
        assertTrue(fd > SANDBOX_FD)
        assertEquals(11, harness.write(fd, "hello world"))
        harness.ok("fd_tell", fd, RESULT)
        assertEquals(11, harness.i64(RESULT))
        harness.ok("fd_seek", fd, -5L, Whence.End.ordinal, RESULT)
        assertEquals(6, harness.i64(RESULT))
        assertEquals("world", harness.read(fd))
        harness.ok("fd_seek", fd, 0L, Whence.Set.ordinal, RESULT)
        assertEquals("hello", harness.read(fd, 5))
        harness.ok("fd_seek", fd, 1L, Whence.Current.ordinal, RESULT)
        assertEquals(6, harness.i64(RESULT))
        assertEquals(Errno.Invalid, harness.call("fd_seek", fd, -100L, Whence.Current.ordinal, RESULT))
        assertEquals(Errno.Invalid, harness.call("fd_seek", fd, 0L, Whence.entries.size, RESULT))
        harness.ok("fd_filestat_get", fd, BUFFER)
        assertEquals(FileType.RegularFile.code, harness.u8(BUFFER + FILESTAT_TYPE))
        assertEquals(11, harness.i64(BUFFER + FILESTAT_FILE_SIZE))
        assertEquals(1, harness.i64(BUFFER + FILESTAT_LINKS))
        harness.ok("fd_close", fd)
        assertEquals(Errno.BadFd, harness.call("fd_close", fd))
        assertContentEquals("hello world".encodeToByteArray(), harness.files.readFile("notes.txt"))
    }

    @Test
    fun exclusiveCreateOfAnExistingFileFails() {
        val harness = Harness()
        harness.files.writeFile("a", "x")
        assertEquals(Errno.Exists, harness.openError("a", OFLAG_CREATE or OFLAG_EXCLUSIVE))
        assertEquals(Errno.NoEntry, harness.openError("missing"))
        val fd = harness.open("a", OFLAG_TRUNCATE)
        harness.ok("fd_filestat_get", fd, BUFFER)
        assertEquals(0, harness.i64(BUFFER + FILESTAT_FILE_SIZE))
    }

    @Test
    fun positionalReadAndWriteKeepTheOffset() {
        val harness = Harness()
        harness.files.writeFile("f", "0123456789")
        val fd = harness.open("f")
        harness.put(BUFFER, "ab")
        harness.iovec(BUFFER, 2)
        harness.ok("fd_pwrite", fd, IOVECS, 1, 4L, RESULT)
        assertEquals(2, harness.i32(RESULT))
        harness.iovec(BUFFER, 4)
        harness.ok("fd_pread", fd, IOVECS, 1, 3L, RESULT)
        assertEquals("3ab6", harness.text(BUFFER, harness.i32(RESULT)))
        harness.ok("fd_tell", fd, RESULT)
        assertEquals(0, harness.i64(RESULT))
        assertEquals(Errno.Invalid, harness.call("fd_pread", fd, IOVECS, 1, -1L, RESULT))
    }

    @Test
    fun appendWritesAtTheEnd() {
        val harness = Harness()
        harness.files.writeFile("log", "one\n")
        val fd = harness.open("log", rights = Harness.WRITE_ONLY, fdflags = FDFLAG_APPEND)
        harness.ok("fd_seek", fd, 0L, Whence.Set.ordinal, RESULT)
        harness.write(fd, "two\n")
        assertEquals("one\ntwo\n", harness.files.readFile("log")!!.decodeToString())
        harness.ok("fd_fdstat_get", fd, RESULT)
        assertEquals(FDFLAG_APPEND, harness.u16(RESULT + FDSTAT_FLAGS))
        harness.ok("fd_fdstat_set_flags", fd, NO_FLAGS)
        harness.ok("fd_seek", fd, 0L, Whence.Set.ordinal, RESULT)
        harness.write(fd, "ONE")
        assertEquals("ONE\ntwo\n", harness.files.readFile("log")!!.decodeToString())
    }

    @Test
    fun theOpenModeLimitsReadAndWrite() {
        val harness = Harness()
        harness.files.writeFile("f", "data")
        val readOnly = harness.open("f", rights = Harness.READ_ONLY)
        harness.put(BUFFER, "x")
        harness.iovec(BUFFER, 1)
        assertEquals(Errno.BadFd, harness.call("fd_write", readOnly, IOVECS, 1, RESULT))
        assertEquals(Errno.BadFd, harness.call("fd_filestat_set_size", readOnly, 0L))
        val writeOnly = harness.open("f", rights = Harness.WRITE_ONLY)
        assertEquals(Errno.BadFd, harness.call("fd_read", writeOnly, IOVECS, 1, RESULT))
        assertEquals("data", harness.read(harness.open("f", rights = 0L)))
    }

    @Test
    fun rightsCanOnlyBeDropped() {
        val harness = Harness()
        harness.files.writeFile("f", "data")
        val fd = harness.open("f")
        harness.ok("fd_fdstat_get", fd, RESULT)
        val rights = harness.i64(RESULT + FDSTAT_RIGHTS_BASE)
        assertTrue(rights and Right.FdRead.bit != 0L)
        harness.ok("fd_fdstat_set_rights", fd, rights and Right.FdRead.bit.inv(), 0L)
        harness.iovec(BUFFER, 1)
        assertEquals(Errno.NotCapable, harness.call("fd_read", fd, IOVECS, 1, RESULT))
        assertEquals(Errno.NotCapable, harness.call("fd_fdstat_set_rights", fd, rights, 0L))
    }

    @Test
    fun aDirectoryPassesOnOnlyItsInheritingRights() {
        val harness = Harness()
        harness.files.writeFile("f", "data")
        harness.ok("fd_fdstat_set_rights", SANDBOX_FD, DIRECTORY_RIGHTS, ALL_RIGHTS and Right.FdWrite.bit.inv())
        assertEquals(Errno.NotCapable, harness.openError("f", rights = Harness.WRITE_ONLY))
        harness.ok("fd_fdstat_set_rights", SANDBOX_FD, DIRECTORY_RIGHTS and Right.PathFilestatSetSize.bit.inv(), 0L)
        assertEquals(Errno.NotCapable, harness.openError("f", OFLAG_TRUNCATE, rights = 0L))
    }

    @Test
    fun sizeAllocateAndTimes() {
        val harness = Harness()
        val fd = harness.open("f", OFLAG_CREATE)
        harness.ok("fd_filestat_set_size", fd, 100L)
        harness.ok("fd_allocate", fd, 90L, 20L)
        harness.ok("fd_allocate", fd, 0L, 10L)
        harness.ok("fd_filestat_get", fd, BUFFER)
        assertEquals(110, harness.i64(BUFFER + FILESTAT_FILE_SIZE))
        assertEquals(110, harness.files.readFile("f")!!.size)
        harness.ok("fd_filestat_set_times", fd, 5L, 6L, FST_ACCESS or FST_MODIFY)
        harness.ok("fd_filestat_get", fd, BUFFER)
        assertEquals(5, harness.i64(BUFFER + FILESTAT_ACCESSED))
        assertEquals(6, harness.i64(BUFFER + FILESTAT_MODIFIED))
        harness.clock.nanoseconds = 777
        harness.ok("fd_filestat_set_times", fd, 0L, 0L, FST_MODIFY_NOW)
        harness.ok("fd_filestat_get", fd, BUFFER)
        assertEquals(5, harness.i64(BUFFER + FILESTAT_ACCESSED))
        assertEquals(777, harness.i64(BUFFER + FILESTAT_MODIFIED))
        assertEquals(Errno.Invalid, harness.call("fd_filestat_set_times", fd, 0L, 0L, FST_ACCESS or FST_ACCESS_NOW))
        harness.ok("fd_sync", fd)
        harness.ok("fd_datasync", fd)
        harness.ok("fd_advise", fd, 0L, 10L, 0)
        assertEquals(Errno.Invalid, harness.call("fd_advise", fd, 0L, 10L, ADVICE_COUNT))
    }

    @Test
    fun directoryDescriptorsRefuseFileOperations() {
        val harness = Harness()
        harness.iovec(BUFFER, 1)
        assertEquals(Errno.IsDirectory, harness.call("fd_read", SANDBOX_FD, IOVECS, 1, RESULT))
        assertEquals(Errno.IsDirectory, harness.call("fd_write", SANDBOX_FD, IOVECS, 1, RESULT))
        assertEquals(Errno.BadFd, harness.call("fd_seek", SANDBOX_FD, 0L, 0, RESULT))
        assertEquals(Errno.BadFd, harness.call("fd_allocate", SANDBOX_FD, 0L, 1L))
        assertEquals(Errno.IsDirectory, harness.call("fd_filestat_set_size", SANDBOX_FD, 0L))
        val fd = harness.open("f", OFLAG_CREATE)
        assertEquals(Errno.NotDirectory, harness.call("fd_readdir", fd, BUFFER, BUFFER_SIZE, 0L, RESULT))
        assertEquals(Errno.NotDirectory, harness.call("path_open", fd, 0, PATH, harness.put(PATH, "x"), 0, 0L, 0L, 0, RESULT))
    }

    /** The names fd_readdir returns from [fd], read with a buffer of [size] bytes. */
    private fun Harness.listNames(
        fd: Int,
        size: Int = BUFFER_SIZE,
    ): List<String> {
        val names = ArrayList<String>()
        var cookie = 0L
        while (true) {
            ok("fd_readdir", fd, BUFFER, size, cookie, RESULT)
            val used = i32(RESULT)
            var at = 0
            var complete = 0
            while (at + DIRENT_SIZE <= used) {
                val length = i32(BUFFER + at + DIRENT_NAME_LENGTH)
                if (at + DIRENT_SIZE + length > used) break
                names += text(BUFFER + at + DIRENT_SIZE, length)
                cookie = i64(BUFFER + at)
                at += DIRENT_SIZE + length
                complete++
            }
            if (used < size) return names
            check(complete > 0) { "the buffer holds no whole entry" }
        }
    }

    @Test
    fun readDirectoryWithCookies() {
        val harness = Harness()
        harness.files.writeFile("b", "")
        harness.files.writeFile("a", "")
        harness.files.createDirectories("dir/inner")
        assertEquals(listOf(".", "..", "b", "a", "dir"), harness.listNames(SANDBOX_FD))
        // Room for one entry and a half: every call returns a full buffer and the caller resumes.
        assertEquals(listOf(".", "..", "b", "a", "dir"), harness.listNames(SANDBOX_FD, DIRENT_SIZE * 2))
        val dir = harness.open("dir", OFLAG_DIRECTORY, rights = Harness.READ_ONLY)
        assertEquals(listOf(".", "..", "inner"), harness.listNames(dir))
        harness.ok("fd_readdir", SANDBOX_FD, BUFFER, BUFFER_SIZE, 99L, RESULT)
        assertEquals(0, harness.i32(RESULT))
        harness.ok("fd_readdir", SANDBOX_FD, BUFFER, BUFFER_SIZE, 2L, RESULT)
        assertEquals(FileType.RegularFile.code, harness.u8(BUFFER + DIRENT_TYPE))
    }

    @Test
    fun directoriesAreCreatedAndRemoved() {
        val harness = Harness()
        harness.files.writeFile("file", "")
        assertEquals(Errno.Success, harness.pathCall("path_create_directory", "d"))
        assertEquals(Errno.Exists, harness.pathCall("path_create_directory", "d"))
        assertEquals(Errno.Exists, harness.pathCall("path_create_directory", "file"))
        assertEquals(Errno.NoEntry, harness.pathCall("path_create_directory", "missing/d"))
        harness.files.writeFile("d/inside", "")
        assertEquals(Errno.NotEmpty, harness.pathCall("path_remove_directory", "d"))
        assertEquals(Errno.NotDirectory, harness.pathCall("path_remove_directory", "file"))
        assertEquals(Errno.IsDirectory, harness.pathCall("path_unlink_file", "d"))
        assertEquals(Errno.Success, harness.pathCall("path_unlink_file", "d/inside"))
        assertEquals(Errno.Success, harness.pathCall("path_remove_directory", "d/"))
        assertEquals(Errno.NoEntry, harness.pathCall("path_remove_directory", "d"))
        assertEquals(Errno.Invalid, harness.pathCall("path_remove_directory", "."))
        assertEquals(Errno.NotDirectory, harness.pathCall("path_unlink_file", "file/"))
        assertEquals(Errno.Success, harness.pathCall("path_unlink_file", "file"))
        assertNull(harness.files.listNames("")!!.firstOrNull())
    }

    private fun Harness.twoPaths(
        name: String,
        from: String,
        to: String,
    ): Errno = call(name, SANDBOX_FD, PATH, put(PATH, from), SANDBOX_FD, SECOND_PATH, put(SECOND_PATH, to))

    @Test
    fun rename() {
        val harness = Harness()
        harness.files.writeFile("a", "A")
        harness.files.writeFile("b", "B")
        harness.files.createDirectories("dir")
        harness.files.createDirectories("full/x")
        assertEquals(Errno.Success, harness.twoPaths("path_rename", "a", "b"))
        assertEquals("A", harness.files.readFile("b")!!.decodeToString())
        assertNull(harness.files.readFile("a"))
        assertEquals(Errno.IsDirectory, harness.twoPaths("path_rename", "b", "dir"))
        assertEquals(Errno.NotDirectory, harness.twoPaths("path_rename", "dir", "b"))
        assertEquals(Errno.NotEmpty, harness.twoPaths("path_rename", "dir", "full"))
        assertEquals(Errno.Invalid, harness.twoPaths("path_rename", "dir", "dir/sub"))
        assertEquals(Errno.NotDirectory, harness.twoPaths("path_rename", "b", "c/"))
        assertEquals(Errno.Success, harness.twoPaths("path_rename", "dir", "moved/"))
        assertEquals(listOf("b", "full", "moved"), harness.files.listNames(""))
        assertEquals(Errno.NoEntry, harness.twoPaths("path_rename", "nothing", "x"))
    }

    @Test
    fun renameAcrossPreopensIsCrossDevice() {
        val other = MemoryFileSystem()
        val harness = Harness(extraPreopens = listOf(Preopen("/other", other)))
        harness.files.writeFile("a", "")
        val result = harness.call("path_rename", SANDBOX_FD, PATH, harness.put(PATH, "a"), SANDBOX_FD + 1, SECOND_PATH, harness.put(SECOND_PATH, "a"))
        assertEquals(Errno.CrossDevice, result)
    }

    @Test
    fun hardLinks() {
        val harness = Harness()
        harness.files.writeFile("a", "same")
        harness.files.createDirectories("dir")
        assertEquals(Errno.Success, harness.call("path_link", SANDBOX_FD, 0, PATH, harness.put(PATH, "a"), SANDBOX_FD, SECOND_PATH, harness.put(SECOND_PATH, "b")))
        assertEquals("same", harness.files.readFile("b")!!.decodeToString())
        harness.ok("path_filestat_get", SANDBOX_FD, 0, PATH, harness.put(PATH, "b"), BUFFER)
        assertEquals(2, harness.i64(BUFFER + FILESTAT_LINKS))
        assertEquals(Errno.Exists, harness.call("path_link", SANDBOX_FD, 0, PATH, harness.put(PATH, "a"), SANDBOX_FD, SECOND_PATH, harness.put(SECOND_PATH, "b")))
        assertEquals(Errno.Permission, harness.call("path_link", SANDBOX_FD, 0, PATH, harness.put(PATH, "dir"), SANDBOX_FD, SECOND_PATH, harness.put(SECOND_PATH, "c")))
        assertEquals(Errno.NoEntry, harness.call("path_link", SANDBOX_FD, 0, PATH, harness.put(PATH, "a"), SANDBOX_FD, SECOND_PATH, harness.put(SECOND_PATH, "c/")))
    }

    @Test
    fun symbolicLinks() {
        val harness = Harness()
        harness.files.writeFile("target", "content")
        val symlink = harness.call("path_symlink", PATH, harness.put(PATH, "target"), SANDBOX_FD, SECOND_PATH, harness.put(SECOND_PATH, "link"))
        assertEquals(Errno.Success, symlink)
        harness.ok("path_readlink", SANDBOX_FD, PATH, harness.put(PATH, "link"), BUFFER, BUFFER_SIZE, RESULT)
        assertEquals("target", harness.text(BUFFER, harness.i32(RESULT)))
        harness.ok("path_readlink", SANDBOX_FD, PATH, harness.put(PATH, "link"), BUFFER, 3, RESULT)
        assertEquals(3, harness.i32(RESULT))
        assertEquals(Errno.Invalid, harness.call("path_readlink", SANDBOX_FD, PATH, harness.put(PATH, "target"), BUFFER, BUFFER_SIZE, RESULT))
        // Not followed without the lookup flag, followed with it.
        harness.ok("path_filestat_get", SANDBOX_FD, 0, PATH, harness.put(PATH, "link"), BUFFER)
        assertEquals(FileType.SymbolicLink.code, harness.u8(BUFFER + FILESTAT_TYPE))
        harness.ok("path_filestat_get", SANDBOX_FD, LOOKUP_SYMLINK_FOLLOW, PATH, harness.put(PATH, "link"), BUFFER)
        assertEquals(FileType.RegularFile.code, harness.u8(BUFFER + FILESTAT_TYPE))
        assertEquals(Errno.Loop, harness.openError("link"))
        assertEquals("content", harness.read(harness.open("link", lookup = LOOKUP_SYMLINK_FOLLOW)))
        val absolute = harness.call("path_symlink", PATH, harness.put(PATH, "/etc"), SANDBOX_FD, SECOND_PATH, harness.put(SECOND_PATH, "abs"))
        assertEquals(SANDBOX_ESCAPE, absolute)
        val existing = harness.call("path_symlink", PATH, harness.put(PATH, "x"), SANDBOX_FD, SECOND_PATH, harness.put(SECOND_PATH, "target"))
        assertEquals(Errno.Exists, existing)
        assertEquals(Errno.Success, harness.pathCall("path_unlink_file", "link"))
        assertEquals("content", harness.files.readFile("target")!!.decodeToString())
    }

    @Test
    fun pathTimes() {
        val harness = Harness()
        harness.files.writeFile("f", "")
        harness.ok("path_filestat_set_times", SANDBOX_FD, 0, PATH, harness.put(PATH, "f"), 10L, 20L, FST_ACCESS or FST_MODIFY)
        harness.ok("path_filestat_get", SANDBOX_FD, 0, PATH, harness.put(PATH, "f"), BUFFER)
        assertEquals(10, harness.i64(BUFFER + FILESTAT_ACCESSED))
        assertEquals(20, harness.i64(BUFFER + FILESTAT_MODIFIED))
        val bad = harness.call("path_filestat_set_times", SANDBOX_FD, 0, PATH, harness.put(PATH, "f"), 0L, 0L, FST_MODIFY or FST_MODIFY_NOW)
        assertEquals(Errno.Invalid, bad)
        assertEquals(Errno.NotDirectory, harness.call("path_filestat_get", SANDBOX_FD, 0, PATH, harness.put(PATH, "f/"), BUFFER))
    }

    @Test
    fun renumberMovesADescriptor() {
        val harness = Harness()
        harness.files.writeFile("f", "abc")
        val fd = harness.open("f")
        harness.ok("fd_renumber", fd, 1)
        assertEquals(Errno.BadFd, harness.call("fd_fdstat_get", fd, RESULT))
        assertEquals("abc", harness.read(1))
        assertEquals(Errno.BadFd, harness.call("fd_renumber", 1, 99))
        assertEquals(Errno.BadFd, harness.call("fd_renumber", 99, 1))
    }

    @Test
    fun newDescriptorsTakeTheLowestFreeNumber() {
        val harness = Harness()
        harness.files.writeFile("f", "")
        val first = harness.open("f")
        val second = harness.open("f")
        harness.ok("fd_close", first)
        assertEquals(first, harness.open("f"))
        assertEquals(first + 1, second)
        harness.ok("fd_close", SANDBOX_FD)
        assertEquals(Errno.BadFd, harness.call("fd_prestat_get", SANDBOX_FD, RESULT))
    }

    @Test
    fun badPathsAreRejected() {
        val harness = Harness()
        assertEquals(Errno.NoEntry, harness.openError(""))
        assertEquals(Errno.Invalid, harness.openError("a\u0000b"))
        harness.memory.write(PATH, byteArrayOf(0xC3.toByte(), 0x28))
        assertEquals(Errno.IllegalSequence, harness.call("path_open", SANDBOX_FD, 0, PATH, 2, 0, 0L, 0L, 0, RESULT))
        assertEquals(Errno.Invalid, harness.openError("f", oflags = 1 shl 4))
    }

    @Test
    fun pwriteWithOverflowingOffsetReturnsFileTooBig() {
        val harness = Harness()
        val fd = harness.open("f", OFLAG_CREATE)
        val length = harness.put(BUFFER, "abc")
        harness.iovec(BUFFER, length)
        assertEquals(Errno.FileTooBig, harness.call("fd_pwrite", fd, IOVECS, 1, Long.MAX_VALUE, RESULT))
    }

    @Test
    fun symlinkTrailingSlashAndBadTargets() {
        val harness = Harness()
        harness.files.writeFile("file", "x")
        val targetLen = harness.put(PATH, "file/")
        val linkLen = harness.put(SECOND_PATH, "link-slash")
        harness.ok("path_symlink", PATH, targetLen, SANDBOX_FD, SECOND_PATH, linkLen)
        val queryLen = harness.put(PATH, "link-slash")
        assertEquals(
            Errno.NotDirectory,
            harness.call("path_filestat_get", SANDBOX_FD, LOOKUP_SYMLINK_FOLLOW, PATH, queryLen, BUFFER),
        )
        assertEquals(Errno.NotDirectory, harness.openError("link-slash", lookup = LOOKUP_SYMLINK_FOLLOW))

        val emptyLinkLen = harness.put(SECOND_PATH, "empty-link")
        assertEquals(Errno.NoEntry, harness.call("path_symlink", PATH, 0, SANDBOX_FD, SECOND_PATH, emptyLinkLen))

        val nulTargetLen = harness.put(PATH, "a\u0000b")
        val nulLinkLen = harness.put(SECOND_PATH, "nul-link")
        assertEquals(Errno.Invalid, harness.call("path_symlink", PATH, nulTargetLen, SANDBOX_FD, SECOND_PATH, nulLinkLen))
    }

    @Test
    fun pathOpenWithBadResultPointerDoesNotLeakOrCreate() {
        val harness = Harness()
        val pathLength = harness.put(PATH, "ghost")
        val result =
            harness.call(
                "path_open",
                SANDBOX_FD,
                0,
                PATH,
                pathLength,
                OFLAG_CREATE,
                WRITE_RIGHTS,
                0L,
                0,
                65534,
            )
        assertEquals(Errno.Fault, result)
        assertNull(harness.files.readFile("ghost"))
        val fd = harness.open("real", OFLAG_CREATE)
        assertEquals(SANDBOX_FD + 1, fd)
    }

    @Test
    fun seekAndWriteWithBadPointersLeaveStateUnchanged() {
        val harness = Harness()
        harness.files.writeFile("f", "abcdef")
        val fd = harness.open("f", rights = READ_RIGHTS or WRITE_RIGHTS)
        assertEquals(Errno.Fault, harness.call("fd_seek", fd, 3L, 0, 65530))
        harness.ok("fd_tell", fd, RESULT)
        assertEquals(0L, harness.i64(RESULT))

        val length = harness.put(BUFFER, "xy")
        harness.iovec(BUFFER, length, 0)
        harness.iovec(65530, 100, 1)
        assertEquals(Errno.Fault, harness.call("fd_write", fd, IOVECS, 2, RESULT))
        assertEquals("abcdef", harness.files.readFile("f")!!.decodeToString())
        harness.ok("fd_tell", fd, RESULT)
        assertEquals(0L, harness.i64(RESULT))

        harness.iovec(BUFFER, length, 0)
        assertEquals(Errno.Fault, harness.call("fd_write", fd, IOVECS, 1, 65534))
        assertEquals("abcdef", harness.files.readFile("f")!!.decodeToString())
        harness.ok("fd_tell", fd, RESULT)
        assertEquals(0L, harness.i64(RESULT))
    }
}
