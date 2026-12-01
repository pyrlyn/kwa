package kwa.cli

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Files in memory: what the CLI writes can be read back by the next command. */
private class MemoryIo(
    vararg files: Pair<String, ByteArray>,
) : CliIo {
    override val wasi: WasiHost = TestWasiHost()
    val files = mutableMapOf(*files)
    val out = mutableListOf<String>()
    val err = mutableListOf<String>()

    override fun readFile(path: String): ByteArray = files[path] ?: throw FileReadException("cannot open $path: no such file")

    override fun writeFile(
        path: String,
        data: ByteArray,
    ) {
        files[path] = data
    }

    override fun out(line: String) {
        out += line
    }

    override fun err(line: String) {
        err += line
    }
}

private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

/** `(func (export "add") (param i32 i32) (result i32) local.get 0 local.get 1 i32.add)`. */
private val ADD_MODULE =
    bytes(0x00, 0x61, 0x73, 0x6D, 0x01, 0x00, 0x00, 0x00) +
        bytes(0x01, 0x07, 0x01, 0x60, 0x02, 0x7F, 0x7F, 0x01, 0x7F) + // type
        bytes(0x03, 0x02, 0x01, 0x00) + // function
        bytes(0x07, 0x07, 0x01, 0x03, 0x61, 0x64, 0x64, 0x00, 0x00) + // export "add"
        bytes(0x0A, 0x09, 0x01, 0x07, 0x00, 0x20, 0x00, 0x20, 0x01, 0x6A, 0x0B) // code

class CompileTest {
    @Test
    fun compileWritesAnArtifactThatRunsNatively() {
        val io = MemoryIo("add.wasm" to ADD_MODULE)
        assertEquals(EXIT_OK, runCli(listOf("compile", "add.wasm"), io), "${io.err}")
        assertEquals(listOf("add.cwasm: 1 of 1 functions compiled to native code"), io.out)
        assertTrue("add.cwasm" in io.files)

        io.out.clear()
        assertEquals(EXIT_OK, runCli(listOf("run", FLAG_ALLOW_PRECOMPILED, "add.cwasm", "add", "40", "2"), io), "${io.err}")
        assertEquals(listOf("42"), io.out)
    }

    @Test
    fun compileTakesAnOutputPathAndCanKeepTheLlvmIr() {
        val io = MemoryIo("add.wasm" to ADD_MODULE)
        assertEquals(EXIT_OK, runCli(listOf("compile", "add.wasm", "-o", "out/x.cwasm", "--emit-llvm", "x.ll"), io))
        assertTrue("out/x.cwasm" in io.files)
        assertContains(io.files.getValue("x.ll").decodeToString(), "@kwa_entry_0")
    }

    @Test
    fun precompiledRunsTakeTheMemoryCapButNotGas() {
        val io = MemoryIo("add.wasm" to ADD_MODULE)
        assertEquals(EXIT_OK, runCli(listOf("compile", "add.wasm"), io))
        io.out.clear()
        val capped = listOf("run", "--max-memory", "100", FLAG_ALLOW_PRECOMPILED, "add.cwasm", "add", "1", "2")
        assertEquals(EXIT_OK, runCli(capped, io), "${io.err}")
        assertEquals(listOf("3"), io.out)

        val metered = listOf("run", FLAG_ALLOW_PRECOMPILED, "--gas", "1000", "add.cwasm", "add", "1", "2")
        assertEquals(EXIT_USAGE, runCli(metered, io))
        assertEquals(listOf("kwa: run: --gas cannot be used with --allow-precompiled: native code does not meter gas"), io.err)

        io.err.clear()
        assertEquals(EXIT_USAGE, runCli(listOf("run", FLAG_ALLOW_PRECOMPILED, FLAG_ALLOW_PRECOMPILED, "add.cwasm", "add", "1", "2"), io))
        assertEquals(listOf("kwa: run: --allow-precompiled is given twice"), io.err)
    }

    @Test
    fun aModuleIsNotAnArtifact() {
        val io = MemoryIo("add.wasm" to ADD_MODULE)
        assertEquals(EXIT_FAILURE, runCli(listOf("run", FLAG_ALLOW_PRECOMPILED, "add.wasm", "add", "1", "2"), io))
        assertContains(io.err.single(), "add.wasm: cannot load artifact: malformed artifact")
    }

    @Test
    fun compileUsageErrors() {
        for (args in listOf(listOf("compile"), listOf("compile", "a.wasm", "-o"), listOf("compile", "a.wasm", "b.wasm"))) {
            val io = MemoryIo()
            assertEquals(EXIT_USAGE, runCli(args, io), "args: $args")
            assertContains(io.err.single(), "usage: kwa")
        }
    }

    @Test
    fun compileReportsAMissingFile() {
        val io = MemoryIo()
        assertEquals(EXIT_FAILURE, runCli(listOf("compile", "missing.wasm"), io))
        assertContains(io.err.single(), "cannot open missing.wasm")
    }
}
