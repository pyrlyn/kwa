package kwa.cli

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private class FakeIo(
    private val files: Map<String, ByteArray> = emptyMap(),
) : CliIo {
    override val wasi: WasiHost = TestWasiHost()

    val out = mutableListOf<String>()
    val err = mutableListOf<String>()

    override fun readFile(path: String): ByteArray =
        files[path] ?: throw FileReadException("cannot open $path: no such file")

    val written = mutableMapOf<String, ByteArray>()

    override fun writeFile(
        path: String,
        data: ByteArray,
    ) {
        written[path] = data
    }

    override fun out(line: String) {
        out += line
    }

    override fun err(line: String) {
        err += line
    }
}

private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

private val HEADER = bytes(0x00, 0x61, 0x73, 0x6D, 0x01, 0x00, 0x00, 0x00)

/**
 * `(func (export "add") (param i32 i32) (result i32))` and `(memory (export "mem") 1)`, without the
 * code section.
 */
private val ADD_DECLARATIONS =
    HEADER +
        bytes(0x01, 0x07, 0x01, 0x60, 0x02, 0x7F, 0x7F, 0x01, 0x7F) + // type
        bytes(0x03, 0x02, 0x01, 0x00) + // function
        bytes(0x05, 0x03, 0x01, 0x00, 0x01) + // memory
        bytes(0x07, 0x0D, 0x02, 0x03, 0x61, 0x64, 0x64, 0x00, 0x00, 0x03, 0x6D, 0x65, 0x6D, 0x02, 0x00) // export

/** The body is `local.get 0`, `local.get 1`, `i32.add`. */
private val ADD_MODULE = ADD_DECLARATIONS + bytes(0x0A, 0x09, 0x01, 0x07, 0x00, 0x20, 0x00, 0x20, 0x01, 0x6A, 0x0B)

/** The same function with an empty body: well formed, but it does not produce its result. */
private val INVALID_MODULE = ADD_DECLARATIONS + bytes(0x0A, 0x04, 0x01, 0x02, 0x00, 0x0B)

private val MALFORMED_MODULE = bytes(0x00, 0x61, 0x73, 0x6D, 0x02, 0x00, 0x00, 0x00)

class CliTest {
    @Test
    fun inspectPrintsOneLinePerExport() {
        val io = FakeIo(mapOf("add.wasm" to ADD_MODULE))
        assertEquals(EXIT_OK, runCli(listOf("inspect", "add.wasm"), io))
        assertEquals(listOf("func \"add\" (param i32 i32) (result i32)", "memory \"mem\" min=1"), io.out)
        assertTrue(io.err.isEmpty())
    }

    @Test
    fun inspectMarksExportsThatPointNowhere() {
        // Export "x" names function 5 in a module with no functions; decoding does not validate indices.
        val module = HEADER + bytes(0x07, 0x05, 0x01, 0x01, 0x78, 0x00, 0x05)
        val io = FakeIo(mapOf("m.wasm" to module))
        assertEquals(EXIT_OK, runCli(listOf("inspect", "m.wasm"), io))
        assertEquals(listOf("func \"x\" <unresolved index 5>"), io.out)
    }

    @Test
    fun inspectReportsMalformedModules() {
        val io = FakeIo(mapOf("bad.wasm" to MALFORMED_MODULE))
        assertEquals(EXIT_FAILURE, runCli(listOf("inspect", "bad.wasm"), io))
        assertTrue(io.out.isEmpty())
        assertEquals(listOf("kwa: bad.wasm: malformed module: unknown binary version 2 (at byte 4)"), io.err)
    }

    @Test
    fun inspectSaysHowMuchOfATruncatedModuleIsMissing() {
        // A type section that declares 5 bytes and is followed by 2.
        val io = FakeIo(mapOf("cut.wasm" to HEADER + bytes(0x01, 0x05, 0x00, 0x00)))
        assertEquals(EXIT_FAILURE, runCli(listOf("inspect", "cut.wasm"), io))
        val expected = "kwa: cut.wasm: malformed module: unexpected end: section size is 5, but only 2 bytes are left"
        assertEquals(listOf("$expected (at byte 9)"), io.err)
    }

    @Test
    fun inspectReportsUnreadableFiles() {
        val io = FakeIo()
        assertEquals(EXIT_FAILURE, runCli(listOf("inspect", "missing.wasm"), io))
        assertEquals(listOf("kwa: cannot open missing.wasm: no such file"), io.err)
    }

    @Test
    fun inspectDoesNotValidate() {
        val io = FakeIo(mapOf("invalid.wasm" to INVALID_MODULE))
        assertEquals(EXIT_OK, runCli(listOf("inspect", "invalid.wasm"), io))
        assertEquals(2, io.out.size)
        assertTrue(io.err.isEmpty())
    }

    @Test
    fun validateAcceptsAValidModule() {
        val io = FakeIo(mapOf("add.wasm" to ADD_MODULE))
        assertEquals(EXIT_OK, runCli(listOf("validate", "add.wasm"), io))
        assertEquals(listOf("add.wasm: valid"), io.out)
        assertTrue(io.err.isEmpty())
    }

    @Test
    fun validateReportsInvalidModules() {
        val io = FakeIo(mapOf("invalid.wasm" to INVALID_MODULE))
        assertEquals(EXIT_FAILURE, runCli(listOf("validate", "invalid.wasm"), io))
        assertTrue(io.out.isEmpty())
        val expected = "kwa: invalid.wasm: invalid module: function 0, instruction 0: type mismatch: expected i32"
        assertContains(io.err.single(), expected)
    }

    @Test
    fun validateTellsMalformedFromInvalid() {
        val io = FakeIo(mapOf("bad.wasm" to MALFORMED_MODULE))
        assertEquals(EXIT_FAILURE, runCli(listOf("validate", "bad.wasm"), io))
        assertEquals(listOf("kwa: bad.wasm: malformed module: unknown binary version 2 (at byte 4)"), io.err)
    }

    @Test
    fun validateGoesThroughEveryFileAndFailsIfAnyDoes() {
        val files = mapOf("add.wasm" to ADD_MODULE, "invalid.wasm" to INVALID_MODULE, "bad.wasm" to MALFORMED_MODULE)
        val io = FakeIo(files)
        val args = listOf("validate", "invalid.wasm", "add.wasm", "missing.wasm", "bad.wasm", "add.wasm")
        assertEquals(EXIT_FAILURE, runCli(args, io))
        assertEquals(listOf("add.wasm: valid", "add.wasm: valid"), io.out)
        assertEquals(3, io.err.size)
        assertContains(io.err[0], "kwa: invalid.wasm: invalid module: ")
        assertEquals("kwa: cannot open missing.wasm: no such file", io.err[1])
        assertContains(io.err[2], "kwa: bad.wasm: malformed module: ")

        val allValid = FakeIo(files)
        assertEquals(EXIT_OK, runCli(listOf("validate", "add.wasm", "add.wasm"), allValid))
    }

    @Test
    fun helpGoesToStandardOutput() {
        for (flag in listOf("help", "--help", "-h")) {
            val io = FakeIo()
            assertEquals(EXIT_OK, runCli(listOf(flag), io))
            assertEquals(listOf(USAGE), io.out)
            assertTrue(io.err.isEmpty())
        }
    }

    @Test
    fun wrongUsageGoesToStandardError() {
        val wrong =
            listOf(
                emptyList(),
                listOf("inspect"),
                listOf("inspect", "a.wasm", "b.wasm"),
                listOf("validate"),
                // `run a.wasm` alone runs a WASI command, see WasiRunTest.
                listOf("run"),
            )
        for (args in wrong) {
            val io = FakeIo(mapOf("a.wasm" to ADD_MODULE))
            assertEquals(EXIT_USAGE, runCli(args, io), "args: $args")
            assertTrue(io.out.isEmpty())
            assertContains(io.err.single(), "usage: kwa")
        }
    }

    @Test
    fun namesAreQuotedAndControlCharactersEscaped() {
        assertEquals("\"plain\"", quote("plain"))
        assertEquals("\"\u03C0\"", quote("\u03C0"))
        assertEquals("\"a\\\"b\\\\c\"", quote("a\"b\\c"))
        assertEquals("\"line\\u{a}break\"", quote("line\nbreak"))
        // An escape sequence that would otherwise reach the terminal.
        assertEquals("\"\\u{1b}[31m\"", quote("\u001B[31m"))
    }
}
