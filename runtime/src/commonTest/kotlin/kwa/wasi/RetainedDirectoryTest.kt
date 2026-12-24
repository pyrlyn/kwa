package kwa.wasi

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RetainedDirectoryTest {
    // A root can use the same provider type as an owned child, yet is borrowed by WasiConfig.
    private class Directory(
        private val marker: String,
        private val entry: MemoryFileSystem = MemoryFileSystem(),
    ) : OwnedDirectory, WasiFileSystem by entry {
        val children = mutableListOf<Directory>()
        var closes = 0
        var failOnClose = false

        init {
            entry.createDirectory(listOf("one"))
            entry.createDirectory(listOf("two"))
            entry.openFile(listOf("message"), false, true, true, false, false).also {
                val bytes = marker.encodeToByteArray()
                it.write(0, bytes, 0, bytes.size)
                it.close()
            }
        }

        override fun stat(path: List<String>): FileStat {
            check(closes == 0)
            return entry.stat(path)
        }

        override fun openDirectory(path: List<String>): OwnedDirectory {
            check(closes == 0)
            return Directory(path.single()).also { children += it }
        }

        override fun close() {
            check(++closes == 1)
            if (failOnClose) throw WasiException(Errno.Io)
        }
    }

    private val borrowedFd = SANDBOX_FD + 1

    private fun harness(root: Directory) = Harness(extraPreopens = listOf(Preopen("/retained", root)))

    private fun Harness.directory(name: String, fd: Int = borrowedFd): Int =
        open(name, OFLAG_DIRECTORY, Harness.READ_ONLY, directory = fd)

    @Test
    fun readsNestedChildrenAfterClosingTheirBorrowedAndOwnedParents() {
        val root = Directory("root")
        val harness = harness(root)
        val child = harness.directory("one")
        val nested = harness.directory("two", child)
        harness.ok("fd_close", borrowedFd)
        harness.ok("fd_close", child)
        assertEquals(0, root.closes)
        assertEquals(1, root.children.single().closes)
        val file = harness.open("message", rights = Harness.READ_ONLY, directory = nested)
        assertEquals("two", harness.read(file))
        harness.ok("fd_close", file)
        harness.ok("fd_close", nested)
        assertEquals(Errno.BadFd, harness.call("fd_close", nested))
        harness.wasi.close()
        assertEquals(1, root.children.single().children.single().closes)
    }

    @Test
    fun renumberKeepsSourceAndClosesOnlyTheDisplacedOwner() {
        val root = Directory("root")
        val harness = harness(root)
        val from = harness.directory("one")
        val to = harness.directory("two")
        harness.ok("fd_renumber", from, from)
        assertEquals(listOf(0, 0), root.children.map { it.closes })
        harness.ok("fd_renumber", from, to)
        assertEquals(listOf(0, 1), root.children.map { it.closes })
        assertEquals(Errno.BadFd, harness.call("fd_close", from))
        val file = harness.open("message", rights = Harness.READ_ONLY, directory = to)
        assertEquals("one", harness.read(file))
        harness.wasi.close()
        assertEquals(listOf(1, 1), root.children.map { it.closes })
        assertEquals(0, root.closes)
    }

    @Test
    fun renumberOverBorrowedPreopenDoesNotCloseTheHostResource() {
        val root = Directory("root")
        val harness = harness(root)
        val from = harness.directory("one")
        harness.ok("fd_renumber", from, borrowedFd)
        assertEquals(0, root.closes)
        assertEquals(0, root.children.single().closes)
        harness.wasi.close()
        assertEquals(0, root.closes)
        assertEquals(1, root.children.single().closes)
    }

    @Test
    fun instanceCloseIsIdempotentAndAttemptsAllOwnedClosesOnFailure() {
        val root = Directory("root")
        val harness = harness(root)
        harness.directory("one")
        harness.directory("two")
        root.children.first().failOnClose = true
        assertEquals(Errno.Io, assertFailsWith<WasiException> { harness.wasi.close() }.errno)
        assertEquals(listOf(1, 1), root.children.map { it.closes })
        harness.wasi.close()
        assertEquals(listOf(1, 1), root.children.map { it.closes })
        assertEquals(0, root.closes)
        assertFailsWith<IllegalStateException> { harness.wasi.bind(harness.memory) }
    }
}
