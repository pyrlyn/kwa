package kwa.wasi

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class MemoryFileSystemTest {
    private fun errno(block: () -> Unit): Errno = assertFailsWith<WasiException> { block() }.errno

    @Test
    fun filesGrowAndShrinkWithZeroes() {
        val files = MemoryFileSystem()
        val file = files.openFile(listOf("f"), read = true, write = true, create = true, exclusive = false, truncate = false)
        file.write(3, byteArrayOf(9), 0, 1)
        assertContentEquals(byteArrayOf(0, 0, 0, 9), files.readFile("f"))
        file.setSize(1)
        file.setSize(4)
        assertContentEquals(byteArrayOf(0, 0, 0, 0), files.readFile("f"))
        val buffer = ByteArray(8)
        assertEquals(4, file.read(0, buffer, 0, buffer.size))
        assertEquals(0, file.read(10, buffer, 0, buffer.size))
        assertEquals(Errno.Invalid, errno { file.setSize(-1) })
        assertEquals(Errno.FileTooBig, errno { file.setSize(MAX_MEMORY_FILE_BYTES + 1L) })
    }

    @Test
    fun openRefusesDirectoriesAndLinks() {
        val files = MemoryFileSystem()
        files.createDirectories("d")
        files.symlink("l", "d")
        assertEquals(Errno.IsDirectory, errno { files.openFile(listOf("d"), true, false, false, false, false) })
        assertEquals(Errno.Loop, errno { files.openFile(listOf("l"), true, false, false, false, false) })
        assertEquals(Errno.Exists, errno { files.openFile(listOf("l"), true, false, true, true, false) })
        assertEquals(Errno.NoEntry, errno { files.openFile(listOf("missing", "f"), true, false, true, false, false) })
    }

    @Test
    fun timesComeFromTheClock() {
        var now = 100L
        val files = MemoryFileSystem { now }
        files.writeFile("f", "x")
        now = 200L
        val stat = files.stat(listOf("f"))
        assertEquals(100, stat.modified)
        files.setTimes(listOf("f"), TimeChange.At(5), TimeChange.Now)
        val changed = files.stat(listOf("f"))
        assertEquals(5, changed.accessed)
        assertEquals(200, changed.modified)
        assertEquals(200, changed.changed)
    }

    @Test
    fun inodesAreUniqueAndLinksShareThem() {
        val files = MemoryFileSystem()
        files.writeFile("a", "")
        files.writeFile("b", "")
        files.link(listOf("a"), listOf("c"))
        assertEquals(files.stat(listOf("a")).inode, files.stat(listOf("c")).inode)
        assertEquals(2, files.stat(listOf("a")).links)
        files.unlink(listOf("a"))
        assertEquals(1, files.stat(listOf("c")).links)
        assertEquals(listOf("b", "c"), files.list(emptyList()).map { it.name })
        assertEquals(setOf(FileType.RegularFile), files.list(emptyList()).map { it.type }.toSet())
    }

    @Test
    fun copyFromAnotherFileSystem() {
        val source = MemoryFileSystem()
        source.writeFile("top.txt", "top")
        source.writeFile("dir/inner/deep.bin", ByteArray(70_000) { it.toByte() })
        source.symlink("dir/link", "inner/deep.bin")
        val copy = MemoryFileSystem()
        copy.copyFrom(source)
        assertEquals("top", copy.readFile("top.txt")!!.decodeToString())
        assertContentEquals(source.readFile("dir/inner/deep.bin"), copy.readFile("dir/inner/deep.bin"))
        assertEquals("inner/deep.bin", copy.readLink(listOf("dir", "link")))
        copy.writeFile("top.txt", "changed")
        assertEquals("top", source.readFile("top.txt")!!.decodeToString())
    }

    @Test
    fun theEmbedderView() {
        val files = MemoryFileSystem()
        assertNull(files.readFile("none"))
        assertNull(files.listNames("none"))
        files.writeFile("a/b/c", "x")
        assertEquals(listOf("b"), files.listNames("a"))
        assertNull(files.readFile("a/b"))
        assertEquals(Errno.NotDirectory, errno { files.createDirectories("a/b/c/d") })
        assertEquals(Errno.Invalid, errno { files.removeDirectory(emptyList()) })
    }

    @Test
    fun writeOverflowAndNegativePositionsFailWithErrno() {
        val files = MemoryFileSystem()
        val file = files.openFile(listOf("f"), read = true, write = true, create = true, exclusive = false, truncate = false)
        val data = byteArrayOf(1, 2, 3, 4)
        assertEquals(Errno.FileTooBig, errno { file.write(Long.MAX_VALUE, data, 0, data.size) })
        assertEquals(Errno.FileTooBig, errno { file.write(Long.MAX_VALUE - 2, data, 0, data.size) })
        assertEquals(Errno.Invalid, errno { file.write(-1, data, 0, data.size) })
        assertEquals(Errno.Invalid, errno { file.read(-1, data, 0, data.size) })
    }

    @Test
    fun zeroLengthWritePastEofDoesNotExtendFile() {
        var now = 100L
        val files = MemoryFileSystem { now }
        files.writeFile("f", "abc")
        val file = files.openFile(listOf("f"), read = true, write = true, create = false, exclusive = false, truncate = false)
        now = 200L
        assertEquals(0, file.write(100, ByteArray(0), 0, 0))
        assertEquals(0, file.write(Long.MAX_VALUE, ByteArray(0), 0, 0))
        assertEquals("abc", files.readFile("f")!!.decodeToString())
        assertEquals(100L, file.stat().modified)
    }
}
