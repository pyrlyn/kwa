package kwa.cli

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.close
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fwrite
import platform.posix.mkstemp
import platform.posix.remove
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class PosixIoTest {
    @Test
    fun readsAFileLargerThanTheFirstBuffer() {
        val payload = ByteArray(INITIAL_BUFFER_BYTES * 2 + 3) { (it % 251).toByte() }
        val path = writeTemporaryFile(payload)
        try {
            assertContentEquals(payload, PosixIo.readFile(path))
        } finally {
            remove(path)
        }
    }

    @Test
    fun readsAnEmptyFile() {
        val path = writeTemporaryFile(ByteArray(0))
        try {
            assertEquals(0, PosixIo.readFile(path).size)
        } finally {
            remove(path)
        }
    }

    @Test
    fun missingFileIsReported() {
        val failure = assertFailsWith<FileReadException> { PosixIo.readFile("/nonexistent/kwa-test.wasm") }
        assertTrue(failure.message.orEmpty().startsWith("cannot open /nonexistent/kwa-test.wasm: "), failure.message)
    }

    @Test
    fun directoryIsReported() {
        assertFailsWith<FileReadException> { PosixIo.readFile("/tmp") }
    }

    private fun writeTemporaryFile(content: ByteArray): String =
        memScoped {
            val template = "/tmp/kwa-test-XXXXXX".cstr.ptr
            val descriptor = mkstemp(template)
            assertTrue(descriptor >= 0, "mkstemp failed")
            close(descriptor)
            val path = template.toKString()
            val file = assertNotNull(fopen(path, "wb"), "cannot reopen $path")
            if (content.isNotEmpty()) {
                val written = content.usePinned { fwrite(it.addressOf(0), 1.convert(), content.size.convert(), file) }
                assertEquals(content.size, written.toInt())
            }
            fclose(file)
            path
        }
}
