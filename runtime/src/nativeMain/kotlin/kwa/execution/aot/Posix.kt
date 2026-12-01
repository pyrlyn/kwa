@file:OptIn(ExperimentalForeignApi::class)

package kwa.execution.aot

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.F_OK
import platform.posix.access
import platform.posix.close
import platform.posix.errno
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fwrite
import platform.posix.getenv
import platform.posix.mkdir
import platform.posix.mkstemp
import platform.posix.rename
import platform.posix.strerror
import platform.posix.system
import platform.posix.unlink

// The few operating-system services AOT needs: scratch files, reading and writing whole files,
// and running the compiler. Everything else in the runtime is free of I/O.

private const val READ_CHUNK_BYTES = 65536
private const val GROWTH_FACTOR = 2
private const val SCRATCH_TEMPLATE = "kwa-aot-XXXXXX"
private const val DEFAULT_SCRATCH = "/tmp"

/** A status for a child that did not exit normally (it was killed by a signal). */
internal const val ABNORMAL_EXIT = -1

internal fun lastError(): String = strerror(errno)?.toKString() ?: "error $errno"

internal fun environment(name: String): String? = getenv(name)?.toKString()?.takeIf { it.isNotEmpty() }

internal fun scratchDirectory(options: AotOptions): String =
    options.scratchDirectory ?: environment("TMPDIR")?.trimEnd('/') ?: DEFAULT_SCRATCH

/** Creates a new empty file in [directory] with a unique name and returns its path. */
internal fun createScratchFile(directory: String): String {
    val template = "$directory/$SCRATCH_TEMPLATE".encodeToByteArray() + 0
    val fd = template.usePinned { mkstemp(it.addressOf(0)) }
    if (fd < 0) throw AotException(AotError.Toolchain, "cannot create a scratch file in $directory: ${lastError()}")
    close(fd)
    return template.decodeToString(0, template.size - 1)
}

internal fun writeWholeFile(
    path: String,
    data: ByteArray,
) {
    val file = fopen(path, "wb") ?: throw AotException(AotError.Toolchain, "cannot write $path: ${lastError()}")
    try {
        if (data.isNotEmpty()) {
            val written = data.usePinned { fwrite(it.addressOf(0), 1.convert(), data.size.convert(), file) }
            if (written.toLong() != data.size.toLong()) throw AotException(AotError.Toolchain, "cannot write $path: ${lastError()}")
        }
    } finally {
        fclose(file)
    }
}

internal fun readWholeFile(path: String): ByteArray {
    val file = fopen(path, "rb") ?: throw AotException(AotError.Toolchain, "cannot read $path: ${lastError()}")
    try {
        var buffer = ByteArray(READ_CHUNK_BYTES)
        var size = 0
        while (true) {
            if (size == buffer.size) buffer = buffer.copyOf(buffer.size * GROWTH_FACTOR)
            val read = buffer.usePinned { fread(it.addressOf(size), 1.convert(), (buffer.size - size).convert(), file) }
            if (read.toLong() == 0L) break
            size += read.toInt()
        }
        return buffer.copyOf(size)
    } finally {
        fclose(file)
    }
}

internal fun removeFile(path: String) {
    unlink(path)
}

/** How the shell quotes one word: inside single quotes, where only a single quote needs escaping. */
private fun shellQuote(word: String): String = "'" + word.replace("'", "'\\''") + "'"

// The layout of a wait status (POSIX leaves it to the system; these are the BSD and Linux values).
private const val SIGNAL_MASK = 0x7F
private const val EXIT_SHIFT = 8
private const val EXIT_MASK = 0xFF

/**
 * Runs [arguments] (the program is looked up on the `PATH`) through `system(3)`, with standard
 * error sent to [stderrPath], and returns its exit status, or [ABNORMAL_EXIT] if it was killed.
 * `system` forks and executes inside libc, so no Kotlin code runs in the child.
 */
internal fun runProgram(
    arguments: List<String>,
    stderrPath: String,
): Int {
    val command = arguments.joinToString(" ", transform = ::shellQuote) + " 2>" + shellQuote(stderrPath) + " </dev/null"
    val status = system(command)
    if (status < 0) throw AotException(AotError.Toolchain, "cannot run ${arguments[0]}: ${lastError()}")
    return if (status and SIGNAL_MASK == 0) (status shr EXIT_SHIFT) and EXIT_MASK else ABNORMAL_EXIT
}

internal fun fileExists(path: String): Boolean = access(path, F_OK) == 0

/** The permissions of a cache directory: only its owner may read, write or enter it. */
private const val PRIVATE_DIRECTORY: UInt = 0x1C0u

/** Creates [path] unless it exists (its parent must); an existing directory is fine. */
internal fun makeDirectory(path: String) {
    if (mkdir(path, PRIVATE_DIRECTORY.convert()) != 0 && !fileExists(path)) {
        throw AotException(AotError.Load, "cannot create $path: ${lastError()}")
    }
}

internal fun renameFile(
    from: String,
    to: String,
) {
    if (rename(from, to) != 0) throw AotException(AotError.Load, "cannot rename $from to $to: ${lastError()}")
}
