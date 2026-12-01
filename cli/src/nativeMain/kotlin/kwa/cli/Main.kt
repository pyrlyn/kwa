package kwa.cli

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.errno
import platform.posix.fclose
import platform.posix.ferror
import platform.posix.fopen
import platform.posix.fputs
import platform.posix.fread
import platform.posix.fwrite
import platform.posix.stderr
import platform.posix.strerror
import kwa.wasi.HostClock
import kwa.wasi.HostFileSystem
import kwa.wasi.HostOutput
import kwa.wasi.HostRandom
import kwa.wasi.HostStdin
import kwa.wasi.WasiClock
import kwa.wasi.WasiFileSystem
import kwa.wasi.WasiInput
import kwa.wasi.WasiOutput
import kwa.wasi.WasiRandom
import kwa.wasi.hostTerminals
import kotlin.system.exitProcess

internal const val INITIAL_BUFFER_BYTES = 65536
private const val BUFFER_GROWTH_FACTOR = 2

/** 1 GiB. A module is read into one array, and this keeps a wrong path from exhausting memory. */
private const val MAX_FILE_BYTES = 1 shl 30

@OptIn(ExperimentalForeignApi::class)
internal object PosixIo : CliIo {
    override fun readFile(path: String): ByteArray {
        val file = fopen(path, "rb") ?: throw FileReadException("cannot open $path: ${lastError()}")
        try {
            var buffer = ByteArray(INITIAL_BUFFER_BYTES)
            var size = 0
            while (true) {
                if (size == buffer.size) {
                    if (buffer.size > MAX_FILE_BYTES / BUFFER_GROWTH_FACTOR) {
                        throw FileReadException("cannot read $path: larger than $MAX_FILE_BYTES bytes")
                    }
                    buffer = buffer.copyOf(buffer.size * BUFFER_GROWTH_FACTOR)
                }
                val read =
                    buffer.usePinned { pinned ->
                        fread(pinned.addressOf(size), 1.convert(), (buffer.size - size).convert(), file)
                    }
                if (read.toInt() == 0) break
                size += read.toInt()
            }
            if (ferror(file) != 0) throw FileReadException("cannot read $path: ${lastError()}")
            return buffer.copyOf(size)
        } finally {
            fclose(file)
        }
    }

    override fun writeFile(
        path: String,
        data: ByteArray,
    ) {
        val file = fopen(path, "wb") ?: throw FileWriteException("cannot write $path: ${lastError()}")
        try {
            val written =
                if (data.isEmpty()) {
                    0
                } else {
                    data.usePinned { pinned -> fwrite(pinned.addressOf(0), 1.convert(), data.size.convert(), file).toInt() }
                }
            if (written != data.size) throw FileWriteException("cannot write $path: ${lastError()}")
        } finally {
            if (fclose(file) != 0) throw FileWriteException("cannot write $path: ${lastError()}")
        }
    }

    override fun out(line: String) {
        println(line)
    }

    override fun err(line: String) {
        fputs(line + "\n", stderr)
    }

    override val wasi: WasiHost = PosixWasiHost

    private fun lastError(): String = strerror(errno)?.toKString() ?: "error $errno"
}

fun main(args: Array<String>) {
    exitProcess(runCli(args.toList(), PosixIo))
}

/** The real host: the process's clocks, `/dev/urandom`, standard streams and directories. */
internal object PosixWasiHost : WasiHost {
    override val clock: WasiClock get() = HostClock
    override val random: WasiRandom get() = HostRandom
    override val stdin: WasiInput get() = HostStdin
    override val stdout: WasiOutput get() = HostOutput.STANDARD_OUTPUT
    override val stderr: WasiOutput get() = HostOutput.STANDARD_ERROR
    override val terminals: Set<Int> by lazy { hostTerminals() }

    override fun directory(path: String): WasiFileSystem = HostFileSystem(path)
}
