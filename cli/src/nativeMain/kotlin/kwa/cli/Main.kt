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

    private fun lastError(): String = strerror(errno)?.toKString() ?: "error $errno"
}

fun main(args: Array<String>) {
    exitProcess(runCli(args.toList(), PosixIo))
}
