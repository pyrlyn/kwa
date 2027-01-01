package kwa.cli

import kwa.execution.Value
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private class RecordingIo(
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

/** `(func (export "add") (param i32 i32) (result i32) local.get 0 local.get 1 i32.add)`. */
private val ADD_MODULE =
    HEADER +
        bytes(0x01, 0x07, 0x01, 0x60, 0x02, 0x7F, 0x7F, 0x01, 0x7F) + // type
        bytes(0x03, 0x02, 0x01, 0x00) + // function
        bytes(0x07, 0x07, 0x01, 0x03, 0x61, 0x64, 0x64, 0x00, 0x00) + // export "add"
        bytes(0x0A, 0x09, 0x01, 0x07, 0x00, 0x20, 0x00, 0x20, 0x01, 0x6A, 0x0B) // code

/** `(func (export "trap") unreachable)`. */
private val TRAP_MODULE =
    HEADER +
        bytes(0x01, 0x04, 0x01, 0x60, 0x00, 0x00) + // type
        bytes(0x03, 0x02, 0x01, 0x00) + // function
        bytes(0x07, 0x08, 0x01, 0x04, 0x74, 0x72, 0x61, 0x70, 0x00, 0x00) + // export "trap"
        bytes(0x0A, 0x05, 0x01, 0x03, 0x00, 0x00, 0x0B) // code

/** `(func (export "spin") (loop (br 0)))`, forever. */
private val SPIN_MODULE =
    HEADER +
        bytes(0x01, 0x04, 0x01, 0x60, 0x00, 0x00) + // type
        bytes(0x03, 0x02, 0x01, 0x00) + // function
        bytes(0x07, 0x08, 0x01, 0x04, 0x73, 0x70, 0x69, 0x6E, 0x00, 0x00) + // export "spin"
        bytes(0x0A, 0x09, 0x01, 0x07, 0x00, 0x03, 0x40, 0x0C, 0x00, 0x0B, 0x0B) // code

/** `(memory 2) (func (export "size") (result i32) memory.size)`. */
private val MEMORY_MODULE =
    HEADER +
        bytes(0x01, 0x05, 0x01, 0x60, 0x00, 0x01, 0x7F) + // type
        bytes(0x03, 0x02, 0x01, 0x00) + // function
        bytes(0x05, 0x03, 0x01, 0x00, 0x02) + // memory
        bytes(0x07, 0x08, 0x01, 0x04, 0x73, 0x69, 0x7A, 0x65, 0x00, 0x00) + // export "size"
        bytes(0x0A, 0x06, 0x01, 0x04, 0x00, 0x3F, 0x00, 0x0B) // code

/** testdata/exceptions.wasm: "double" throws a negative argument, "guard" catches it. */
private val EXCEPTIONS_MODULE =
    HEADER +
        bytes(0x01, 0x0A, 0x02, 0x60, 0x01, 0x7F, 0x00, 0x60, 0x01, 0x7F, 0x01, 0x7F) + // type
        bytes(0x03, 0x05, 0x04, 0x01, 0x01, 0x01, 0x01) + // function
        bytes(0x0D, 0x03, 0x01, 0x00, 0x00) + // tag
        bytes(0x07, 0x25, 0x04, 0x08, 0x6E, 0x65, 0x67, 0x61, 0x74, 0x69, 0x76, 0x65, 0x04, 0x00, 0x06, 0x64, 0x6F, 0x75) +
        bytes(0x62, 0x6C, 0x65, 0x00, 0x01, 0x05, 0x67, 0x75, 0x61, 0x72, 0x64, 0x00, 0x02, 0x05, 0x6F, 0x75, 0x74, 0x65) +
        bytes(0x72, 0x00, 0x03) + // export
        bytes(0x0A, 0x34, 0x04, 0x10, 0x00, 0x20, 0x00, 0x41, 0x00, 0x48, 0x04, 0x40, 0x20, 0x00, 0x08, 0x00, 0x0B, 0x20) +
        bytes(0x00, 0x0B, 0x09, 0x00, 0x20, 0x00, 0x10, 0x00, 0x41, 0x02, 0x6C, 0x0B, 0x0D, 0x00, 0x1F, 0x7F, 0x01, 0x00) +
        bytes(0x00, 0x00, 0x20, 0x00, 0x10, 0x01, 0x0B, 0x0B, 0x09, 0x00, 0x20, 0x00, 0x10, 0x02, 0x41, 0x01, 0x6A, 0x0B) // code

/** `(table 2 funcref) (func (export "grow") (result i32) (table.grow (ref.null func) (i32.const 1)))`. */
private val TABLE_MODULE =
    HEADER +
        bytes(0x01, 0x05, 0x01, 0x60, 0x00, 0x01, 0x7F) + // type
        bytes(0x03, 0x02, 0x01, 0x00) + // function
        bytes(0x04, 0x04, 0x01, 0x70, 0x00, 0x02) + // table
        bytes(0x07, 0x08, 0x01, 0x04, 0x67, 0x72, 0x6F, 0x77, 0x00, 0x00) + // export "grow"
        bytes(0x0A, 0x0B, 0x01, 0x09, 0x00, 0xD0, 0x70, 0x41, 0x01, 0xFC, 0x0F, 0x00, 0x0B) // code

private const val BYTE_MASK = 0xFF
private const val HEX_RADIX = 16
private const val HEX_DIGITS_PER_BYTE = 2

/** Script fields are hex-encoded UTF-8. */
private fun hex(text: String): String =
    text.encodeToByteArray().joinToString("") {
        (it.toInt() and BYTE_MASK).toString(HEX_RADIX).padStart(HEX_DIGITS_PER_BYTE, '0')
    }

class RunTest {
    @Test
    fun runPrintsTheResults() {
        val io = RecordingIo(mapOf("add.wasm" to ADD_MODULE))
        assertEquals(EXIT_OK, runCli(listOf("run", "add.wasm", "add", "2", "-5"), io))
        assertEquals(listOf("-3"), io.out)
        assertTrue(io.err.isEmpty())
    }

    @Test
    fun runAcceptsUnsignedIntegers() {
        val io = RecordingIo(mapOf("add.wasm" to ADD_MODULE))
        assertEquals(EXIT_OK, runCli(listOf("run", "add.wasm", "add", "4294967295", "1"), io))
        assertEquals(listOf("0"), io.out)
    }

    @Test
    fun printedDoublesReadBackAsTheSameNumber() {
        // Kotlin/Native writes the first four as the text of a neighbouring double.
        val values =
            listOf(1.8446744073709552E19, -1.8446744073709552E19, 1.0659821088026479E18, 8.0779356694631609E-28) +
                listOf(1.5, -0.0, 1e10, Double.MAX_VALUE, Double.MIN_VALUE, Double.POSITIVE_INFINITY, Double.NaN)
        for (value in values) assertEquals(value.toBits(), formatResult(Value.f64(value)).toDouble().toBits())
    }

    @Test
    fun runReportsTraps() {
        val io = RecordingIo(mapOf("trap.wasm" to TRAP_MODULE))
        assertEquals(EXIT_FAILURE, runCli(listOf("run", "trap.wasm", "trap"), io))
        assertEquals(listOf("kwa: trap.wasm: trap: unreachable"), io.err)
        assertTrue(io.out.isEmpty())
    }

    @Test
    fun runReportsExceptionsNobodyCatches() {
        val io = RecordingIo(mapOf("e.wasm" to EXCEPTIONS_MODULE))
        assertEquals(EXIT_FAILURE, runCli(listOf("run", "e.wasm", "double", "-4"), io))
        assertEquals(listOf("kwa: e.wasm: uncaught exception: -4"), io.err)
        assertTrue(io.out.isEmpty())
        assertEquals(EXIT_OK, runCli(listOf("run", "e.wasm", "guard", "-4"), io))
        assertEquals(listOf("-4"), io.out)
    }

    @Test
    fun runRejectsBadArguments() {
        val files = mapOf("add.wasm" to ADD_MODULE)
        val missingExport = RecordingIo(files)
        assertEquals(EXIT_FAILURE, runCli(listOf("run", "add.wasm", "sub"), missingExport))
        assertEquals(listOf("kwa: add.wasm: no exported function \"sub\""), missingExport.err)

        val count = RecordingIo(files)
        assertEquals(EXIT_USAGE, runCli(listOf("run", "add.wasm", "add", "1"), count))
        assertContains(count.err.single(), "takes 2 argument(s), got 1")

        val notANumber = RecordingIo(files)
        assertEquals(EXIT_USAGE, runCli(listOf("run", "add.wasm", "add", "1", "x"), notANumber))
        assertEquals(listOf("kwa: argument 2: \"x\" is not a i32"), notANumber.err)
    }

    @Test
    fun scriptRunsCommandsAndReportsEachLine() {
        val script =
            listOf(
                "module 1 ${hex("\$A")} ${hex("add.wasm")}",
                "assert_return 2 invoke - ${hex("add")} i32:1 i32:4294967295 = i32:0",
                "assert_return 3 invoke - ${hex("add")} i32:1 i32:1 = i32:3",
                "module 4 ${hex("\$T")} ${hex("trap.wasm")}",
                "assert_trap 5 invoke ${hex("\$T")} ${hex("trap")} = ${hex("unreachable")}",
                "register 6 ${hex("M")} -",
                "assert_unlinkable 7 ${hex("needs.wasm")} ${hex("unknown import")}",
                // Signed bits, and an expected message with a detail the engine does not add.
                "assert_return 8 invoke ${hex("\$A")} ${hex("add")} i32:-1 i32:1 = i32:0",
                "assert_trap 9 invoke ${hex("\$T")} ${hex("trap")} = ${hex("unreachable executed")}",
                "assert_trap 10 invoke ${hex("\$T")} ${hex("trap")} = ${hex("integer overflow")}",
            ).joinToString("\n")
        // `(import "nowhere" "f" (func))`
        val needs =
            HEADER + bytes(0x01, 0x04, 0x01, 0x60, 0x00, 0x00) +
                bytes(0x02, 0x0D, 0x01, 0x07) + "nowhere".encodeToByteArray() + bytes(0x01, 0x66, 0x00, 0x00)
        val io =
            RecordingIo(
                mapOf(
                    "s" to script.encodeToByteArray(),
                    "add.wasm" to ADD_MODULE,
                    "trap.wasm" to TRAP_MODULE,
                    "needs.wasm" to needs,
                ),
            )
        assertEquals(EXIT_FAILURE, runCli(listOf("script", "s"), io))
        assertEquals(
            listOf(
                "1 ok",
                "2 ok",
                "3 fail expected i32:3, got i32:2",
                "4 ok",
                "5 ok",
                "6 ok",
                "7 ok",
                "8 ok",
                "9 ok",
                "10 fail expected \"integer overflow\", got \"unreachable\"",
            ),
            io.out,
        )
    }

    @Test
    fun scriptTellsExceptionsFromTrapsAndResults() {
        val double = "invoke - ${hex("double")}"
        val script =
            listOf(
                "module 1 - ${hex("e.wasm")}",
                "assert_exception 2 $double i32:4294967292",
                "assert_exception 3 $double i32:4",
                "assert_return 4 $double i32:4294967292 = i32:0",
                "assert_trap 5 $double i32:4294967292 = ${hex("unreachable")}",
                "module 6 - ${hex("trap.wasm")}",
                "assert_exception 7 invoke - ${hex("trap")}",
            ).joinToString("\n")
        val files = mapOf("s" to script.encodeToByteArray(), "e.wasm" to EXCEPTIONS_MODULE, "trap.wasm" to TRAP_MODULE)
        val io = RecordingIo(files)
        assertEquals(EXIT_FAILURE, runCli(listOf("script", "s"), io))
        assertEquals(
            listOf(
                "1 ok",
                "2 ok",
                "3 fail expected an exception, got i32:8",
                "4 fail unexpected exception: uncaught exception",
                "5 fail unexpected exception: uncaught exception",
                "6 ok",
                "7 fail unexpected trap: unreachable",
            ),
            io.out,
        )
    }

    @Test
    fun inspectPrintsTheTypeOfATag() {
        val io = RecordingIo(mapOf("e.wasm" to EXCEPTIONS_MODULE))
        assertEquals(EXIT_OK, runCli(listOf("inspect", "e.wasm"), io))
        assertEquals("tag \"negative\" (param i32)", io.out.first())
    }

    @Test
    fun scriptPassesAndComparesVectorsLaneByLane() {
        // `(func (export "v") (param v128) (result v128) local.get 0)`
        val identity =
            HEADER + bytes(0x01, 0x06, 0x01, 0x60, 0x01, 0x7B, 0x01, 0x7B) + bytes(0x03, 0x02, 0x01, 0x00) +
                bytes(0x07, 0x05, 0x01, 0x01, 0x76, 0x00, 0x00) + bytes(0x0A, 0x06, 0x01, 0x04, 0x00, 0x20, 0x00, 0x0B)
        val call = "invoke - ${hex("v")}"
        val quietNan = 0x7FC00000
        val script =
            listOf(
                "module 1 - ${hex("v.wasm")}",
                "assert_return 2 $call v128:i16:1,2,3,4,5,6,7,-1 = v128:i32:131073,262147,393221,4294901767",
                "assert_return 3 $call v128:f32:0,$quietNan,${quietNan + 1},1 = v128:f32:0,nan:canonical,nan:arithmetic,1",
                "assert_return 4 $call v128:f32:0,0,${quietNan + 1},0 = v128:f32:0,0,nan:canonical,0",
                "assert_return 5 $call v128:i64:1,2 = v128:i64:1,3",
            ).joinToString("\n")
        val io = RecordingIo(mapOf("s" to script.encodeToByteArray(), "v.wasm" to identity))
        assertEquals(EXIT_FAILURE, runCli(listOf("script", "s"), io))
        assertEquals(listOf("1 ok", "2 ok", "3 ok"), io.out.take(3))
        assertEquals("4 fail", io.out[3].take(6))
        assertEquals("5 fail expected v128:i64:1,3, got v128:i64:1,2", io.out[4])
    }

    @Test
    fun scriptReportsUnknownCommands() {
        val io = RecordingIo(mapOf("s" to "bogus 1".encodeToByteArray()))
        assertEquals(EXIT_FAILURE, runCli(listOf("script", "s"), io))
        assertEquals(listOf("1 fail unknown command bogus"), io.out)
    }

    @Test
    fun gasStopsAnEndlessLoop() {
        val io = RecordingIo(mapOf("spin.wasm" to SPIN_MODULE))
        assertEquals(EXIT_FAILURE, runCli(listOf("run", "--gas", "1000", "spin.wasm", "spin"), io))
        assertContains(io.err.single(), "out of gas")
    }

    @Test
    fun enoughGasLetsTheCallFinish() {
        val io = RecordingIo(mapOf("add.wasm" to ADD_MODULE))
        assertEquals(EXIT_OK, runCli(listOf("run", "--gas", "1000", "add.wasm", "add", "2", "3"), io))
        assertEquals(listOf("5"), io.out)
    }

    @Test
    fun maxMemoryRefusesALargerMemory() {
        val files = mapOf("memory.wasm" to MEMORY_MODULE)
        val small = RecordingIo(files)
        assertEquals(EXIT_FAILURE, runCli(listOf("run", "--max-memory", "65536", "memory.wasm", "size"), small))
        assertContains(small.err.single(), "resource limit")
        val enough = RecordingIo(files)
        assertEquals(EXIT_OK, runCli(listOf("run", "--max-memory", "131072", "--gas", "10", "memory.wasm", "size"), enough))
        assertEquals(listOf("2"), enough.out)
    }

    @Test
    fun maxTableElementsRefusesALargerTableAndStopsGrowth() {
        val files = mapOf("table.wasm" to TABLE_MODULE)
        val small = RecordingIo(files)
        assertEquals(EXIT_FAILURE, runCli(listOf("run", "--max-table-elements", "1", "table.wasm", "grow"), small))
        assertContains(small.err.single(), "resource limit")
        for ((cap, result) in listOf("2" to "-1", "3" to "2")) {
            val io = RecordingIo(files)
            assertEquals(EXIT_OK, runCli(listOf("run", "--max-table-elements", cap, "table.wasm", "grow"), io), "${io.err}")
            assertEquals(listOf(result), io.out, "cap $cap")
        }
    }

    @Test
    fun badRunOptionsAreUsageErrors() {
        for (args in listOf(
            listOf("run", "--gas"),
            listOf("run", "--gas", "lots", "add.wasm", "add"),
            listOf("run", "--gas", "-1", "add.wasm", "add"),
            listOf("run", "--gas", "1", "--gas", "2", "add.wasm", "add"),
            listOf("run", "--max-table-elements", "-1", "add.wasm", "add"),
            listOf("run", "--max-table-elements", "1", "--max-table-elements", "2", "add.wasm", "add"),
            listOf("run", "--fuel", "1", "add.wasm", "add"),
            // Without an export the module runs as a WASI command; with no module at all it is a usage error.
            listOf("run", "--gas", "1"),
        )) {
            val io = RecordingIo(mapOf("add.wasm" to ADD_MODULE))
            assertEquals(EXIT_USAGE, runCli(args, io), args.toString())
        }
    }
}
