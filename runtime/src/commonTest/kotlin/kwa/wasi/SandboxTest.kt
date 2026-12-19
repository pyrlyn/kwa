package kwa.wasi

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private fun MemoryFileSystem.resolve(
    path: String,
    base: List<String> = emptyList(),
    follow: Boolean = false,
): List<String> = resolvePath(this, base, path, follow).components

private fun MemoryFileSystem.resolveError(
    path: String,
    base: List<String> = emptyList(),
    follow: Boolean = false,
): Errno = assertFailsWith<WasiException> { resolvePath(this, base, path, follow) }.errno

class SandboxTest {
    private val files =
        MemoryFileSystem().apply {
            writeFile("dir/nested/file", "x")
            symlink("dir/up", "..")
            symlink("dir/escape", "../..")
            symlink("dir/absolute", "/etc/passwd")
            symlink("loop", "loop")
            symlink("dangling", "missing")
            symlink("tonested", "dir/nested")
        }

    @Test
    fun dotsAndSlashesAreNormalized() {
        assertEquals(listOf("dir", "nested", "file"), files.resolve("dir/.//nested/../../dir/nested/../nested///./file"))
        assertEquals(emptyList(), files.resolve("."))
        assertEquals(emptyList(), files.resolve("dir/.."))
    }

    @Test
    fun nothingLeavesTheBase() {
        assertEquals(SANDBOX_ESCAPE, files.resolveError(".."))
        assertEquals(SANDBOX_ESCAPE, files.resolveError("dir/../.."))
        assertEquals(SANDBOX_ESCAPE, files.resolveError("/dir"))
        // `..` stays inside the directory descriptor the guest passed, not just the preopen.
        assertEquals(SANDBOX_ESCAPE, files.resolveError("..", base = listOf("dir")))
        assertEquals(listOf("dir"), files.resolve("nested/..", base = listOf("dir")))
        assertEquals(Errno.NotDirectory, files.resolveError("nested/file/..", base = listOf("dir")))
    }

    @Test
    fun linksAreExpandedInsideTheSandbox() {
        assertEquals(listOf("dir", "nested", "file"), files.resolve("tonested/file"))
        assertEquals(emptyList(), files.resolve("dir/up", follow = true))
        assertEquals(listOf("dir", "up"), files.resolve("dir/up"))
        assertEquals(SANDBOX_ESCAPE, files.resolveError("dir/escape", follow = true))
        assertEquals(SANDBOX_ESCAPE, files.resolveError("dir/escape/x"))
        assertEquals(SANDBOX_ESCAPE, files.resolveError("dir/absolute", follow = true))
        assertEquals(SANDBOX_ESCAPE, files.resolveError("up", base = listOf("dir"), follow = true))
    }

    @Test
    fun loopsAndDanglingLinks() {
        assertEquals(Errno.Loop, files.resolveError("loop", follow = true))
        assertEquals(Errno.Loop, files.resolveError("loop/x"))
        assertEquals(listOf("loop"), files.resolve("loop"))
        assertEquals(listOf("missing"), files.resolve("dangling", follow = true))
        assertEquals(Errno.NoEntry, files.resolveError("dangling/x"))
    }

    @Test
    fun onlyDirectoriesHaveChildren() {
        assertEquals(Errno.NotDirectory, files.resolveError("dir/nested/file/x"))
        assertEquals(Errno.NoEntry, files.resolveError("nowhere/x"))
        assertEquals(listOf("nowhere"), files.resolve("nowhere"))
        assertEquals(true, resolvePath(files, emptyList(), "dir/", false).trailingSlash)
    }

    @Test
    fun theLinkExpansionLimit() {
        val chain = MemoryFileSystem()
        chain.writeFile("end", "")
        var previous = "end"
        repeat(MAX_SYMLINK_EXPANSIONS) {
            chain.symlink("l$it", previous)
            previous = "l$it"
        }
        assertEquals(listOf("end"), chain.resolve(previous, follow = true))
        chain.symlink("one-more", previous)
        assertEquals(Errno.Loop, chain.resolveError("one-more", follow = true))
    }

    @Test
    fun symlinkTargetTrailingSlashAndNulAreHandled() {
        val tree =
            MemoryFileSystem().apply {
                writeFile("file", "x")
                symlink("to-file-slash", "file/")
                symlink("nul-target", "a\u0000b")
            }
        assertEquals(true, resolvePath(tree, emptyList(), "to-file-slash", followLast = true).trailingSlash)
        assertEquals(Errno.Invalid, tree.resolveError("nul-target", follow = true))
    }
}
