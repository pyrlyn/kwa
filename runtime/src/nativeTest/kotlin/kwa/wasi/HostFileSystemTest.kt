@file:OptIn(ExperimentalForeignApi::class)

package kwa.wasi

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import platform.posix.mkdir
import platform.posix.mkdtemp
import platform.posix.rmdir
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Scratch directories go below the module's build directory, the working directory of the tests. */
private const val SCRATCH_PARENT = "build/wasi-test"
private const val SCRATCH_MODE = 0x1C0

class HostFileSystemTest {
    private val root: String =
        memScoped {
            mkdir(SCRATCH_PARENT, SCRATCH_MODE.convert())
            val template = "$SCRATCH_PARENT/host-XXXXXX".cstr.ptr
            checkNotNull(mkdtemp(template)) { "mkdtemp failed" }.toKString()
        }
    private val files = HostFileSystem(root)

    @AfterTest
    fun removeTheScratchDirectory() {
        fun remove(path: List<String>) {
            for (entry in files.list(path)) {
                val child = path + entry.name
                if (files.stat(child).type == FileType.Directory) {
                    remove(child)
                    files.removeDirectory(child)
                } else {
                    files.unlink(child)
                }
            }
        }
        remove(emptyList())
        rmdir(root)
    }

    private fun errno(block: () -> Unit): Errno = assertFailsWith<WasiException> { block() }.errno

    @Test
    fun filesAreReadAndWritten() {
        val file = files.openFile(listOf("f"), read = true, write = true, create = true, exclusive = true, truncate = false)
        assertEquals(5, file.write(0, "hello".encodeToByteArray(), 0, 5))
        assertEquals(3, file.write(5, "!!!".encodeToByteArray(), 0, 3))
        val buffer = ByteArray(16)
        assertEquals(8, file.read(0, buffer, 0, buffer.size))
        assertEquals("hello!!!", buffer.decodeToString(0, 8))
        file.setSize(2)
        assertEquals(2, file.stat().size)
        assertEquals(FileType.RegularFile, files.stat(listOf("f")).type)
        file.sync()
        file.close()
        assertEquals(Errno.Exists, errno { files.openFile(listOf("f"), true, false, true, true, false) })
        assertEquals(Errno.NoEntry, errno { files.openFile(listOf("missing"), true, false, false, false, false) })
    }

    @Test
    fun directoriesLinksAndRenames() {
        files.createDirectory(listOf("d"))
        assertEquals(Errno.Exists, errno { files.createDirectory(listOf("d")) })
        files.openFile(listOf("d", "a"), false, true, true, false, false).close()
        files.symlink("a", listOf("d", "l"))
        assertEquals("a", files.readLink(listOf("d", "l")))
        assertEquals(FileType.SymbolicLink, files.stat(listOf("d", "l")).type)
        assertEquals(Errno.Loop, errno { files.openFile(listOf("d", "l"), true, false, false, false, false) })
        files.link(listOf("d", "a"), listOf("d", "hard"))
        assertEquals(2, files.stat(listOf("d", "a")).links)
        assertEquals(files.stat(listOf("d", "a")).inode, files.stat(listOf("d", "hard")).inode)
        files.rename(listOf("d", "hard"), listOf("moved"))
        assertEquals(listOf("a", "l"), files.list(listOf("d")).map { it.name })
        assertEquals(listOf(FileType.RegularFile, FileType.SymbolicLink), files.list(listOf("d")).map { it.type })
        assertEquals(Errno.NotEmpty, errno { files.removeDirectory(listOf("d")) })
        // POSIX lets unlink of a directory fail with EPERM (macOS) or EISDIR (Linux).
        assertTrue(errno { files.unlink(listOf("d")) } in setOf(Errno.Permission, Errno.IsDirectory))
    }

    @Test
    fun times() {
        files.openFile(listOf("f"), false, true, true, false, false).close()
        files.setTimes(listOf("f"), TimeChange.At(1_000_000_123), TimeChange.At(2_000_000_456))
        val stat = files.stat(listOf("f"))
        assertEquals(1_000_000_123, stat.accessed)
        assertEquals(2_000_000_456, stat.modified)
        files.setTimes(listOf("f"), TimeChange.Keep, TimeChange.Now)
        val now = files.stat(listOf("f"))
        assertEquals(1_000_000_123, now.accessed)
        assertNotEquals(2_000_000_456, now.modified)
    }

    /** A regression test: on Linux, link times were set with `lutimes` and lost the nanoseconds. */
    @Test
    fun linkTimesKeepNanosecondsAndDoNotFollow() {
        files.symlink("missing", listOf("l"))
        files.setTimes(listOf("l"), TimeChange.At(3_000_000_789), TimeChange.At(4_000_000_321))
        val stat = files.stat(listOf("l"))
        assertEquals(FileType.SymbolicLink, stat.type)
        assertEquals(3_000_000_789, stat.accessed)
        assertEquals(4_000_000_321, stat.modified)
    }

    @Test
    fun linksCannotLeaveTheRoot() {
        files.createDirectory(listOf("d"))
        files.symlink("../..", listOf("d", "escape"))
        files.symlink("/", listOf("absolute"))
        val error = assertFailsWith<WasiException> { resolvePath(files, emptyList(), "d/escape/etc", followLast = true) }
        assertEquals(SANDBOX_ESCAPE, error.errno)
        assertEquals(SANDBOX_ESCAPE, errno { resolvePath(files, emptyList(), "absolute", followLast = true) })
        assertEquals(SANDBOX_ESCAPE, errno { resolvePath(files, emptyList(), "../outside", followLast = false) })
    }

    @Test
    fun theRootMustBeADirectory() {
        assertEquals(Errno.NotDirectory, errno { HostFileSystem("$root/missing") })
    }

    @Test
    fun hostClockAndRandom() {
        val first = HostClock.now(ClockId.Monotonic)!!
        HostClock.sleep(1_000_000)
        assertTrue(HostClock.now(ClockId.Monotonic)!! - first >= 1_000_000)
        assertTrue(HostClock.now(ClockId.Realtime)!! > 0)
        assertTrue(HostClock.resolution(ClockId.Realtime)!! > 0)
        val a = ByteArray(32)
        val b = ByteArray(32)
        HostRandom.fill(a, 0, a.size)
        HostRandom.fill(b, 0, b.size)
        assertTrue(!a.contentEquals(b))
        assertContentEquals(ByteArray(0), ByteArray(0).also { HostRandom.fill(it, 0, 0) })
    }
}
