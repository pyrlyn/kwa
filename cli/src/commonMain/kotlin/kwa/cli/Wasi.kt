package kwa.cli

import kwa.wasi.ClockId
import kwa.wasi.MemoryFileSystem
import kwa.wasi.Preopen
import kwa.wasi.WasiClock
import kwa.wasi.WasiConfig
import kwa.wasi.WasiException
import kwa.wasi.WasiFileSystem
import kwa.wasi.WasiInput
import kwa.wasi.WasiOutput
import kwa.wasi.WasiRandom

/** What `kwa run` gives a WASI guest from the host. Tests replace it with memory and captured streams. */
internal interface WasiHost {
    val clock: WasiClock
    val random: WasiRandom
    val stdin: WasiInput
    val stdout: WasiOutput
    val stderr: WasiOutput

    /** Which of the descriptors 0, 1 and 2 are terminals. */
    val terminals: Set<Int>

    /** The host directory at [path]; throws [WasiException] if there is none. */
    fun directory(path: String): WasiFileSystem
}

/** The guest's view for [options]: host directories, in-memory ones, arguments, environment, stdio. */
internal fun wasiConfig(
    options: RunOptions,
    host: WasiHost,
): WasiConfig {
    val preopens =
        options.directories.map { option ->
            val fileSystem =
                try {
                    val source = option.host?.let { host.directory(it) }
                    if (option.inMemory) {
                        MemoryFileSystem { host.clock.now(ClockId.Realtime) ?: 0L }.also { memory ->
                            source?.let { memory.copyFrom(it) }
                        }
                    } else {
                        source!!
                    }
                } catch (failure: WasiException) {
                    throw RunUsageException("cannot open directory ${quote(option.host ?: option.guest)}: ${failure.message}")
                }
            Preopen(option.guest, fileSystem)
        }
    return WasiConfig(
        clock = host.clock,
        random = host.random,
        arguments = listOf(options.file) + (if (options.export == null) options.arguments else emptyList()),
        environment = options.environment,
        stdin = host.stdin,
        stdout = host.stdout,
        stderr = host.stderr,
        preopens = preopens,
        terminals = host.terminals,
    )
}
