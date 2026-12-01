package kwa.cli

import kwa.wasi.CapturedOutput
import kwa.wasi.Errno
import kwa.wasi.ManualClock
import kwa.wasi.MemoryFileSystem
import kwa.wasi.SeededRandom
import kwa.wasi.WasiException
import kwa.wasi.WasiFileSystem
import kwa.wasi.WasiInput

/** A seed for the reproducible random source of the CLI tests. */
private const val TEST_SEED = 42L

/** A host for CLI tests: a manual clock, seeded random bytes, captured output, directories in memory. */
internal class TestWasiHost(
    private val directories: Map<String, MemoryFileSystem> = emptyMap(),
    input: ByteArray = ByteArray(0),
) : WasiHost {
    override val clock = ManualClock()
    override val random = SeededRandom(TEST_SEED)
    override val stdin: WasiInput = WasiInput.of(input)
    override val stdout = CapturedOutput()
    override val stderr = CapturedOutput()
    override val terminals: Set<Int> = emptySet()

    override fun directory(path: String): WasiFileSystem =
        directories[path] ?: throw WasiException(Errno.NoEntry, "no directory $path")
}
