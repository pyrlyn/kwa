package kwa.wasi

/**
 * How many symbolic links one lookup may expand before it fails with [Errno.Loop]; the `MAXSYMLINKS`
 * of Linux.
 */
internal const val MAX_SYMLINK_EXPANSIONS = 40

/**
 * The error for a path that would leave the sandbox. Preview 1 names [Errno.NotCapable] for it, but
 * Wasmtime returns [Errno.Permission], and guests map that to a familiar error ("permission
 * denied") where NotCapable becomes an unknown one; the WASI test suite accepts both. See
 * docs/decisions/0006-wasi-preview1.md.
 */
internal val SANDBOX_ESCAPE = Errno.Permission

private const val SEPARATOR = '/'
private const val CURRENT = "."
private const val PARENT = ".."
internal const val NUL = '\u0000'

/**
 * A guest path after [resolvePath]: [components] from the root of the file system, and whether the
 * guest wrote a trailing slash, which requires the target to be a directory.
 */
internal class ResolvedPath(
    val components: List<String>,
    val trailingSlash: Boolean,
) {
    val name: String? get() = components.lastOrNull()
}

/**
 * Resolves the guest [path] against the directory [base] of [fileSystem], the way a capability
 * sandbox must:
 *
 * - an absolute path, and a `..` that would climb above [base], fail with [SANDBOX_ESCAPE];
 * - every symbolic link on the way is expanded here, with the same two rules for its target, so a
 *   link cannot point out of the sandbox either;
 * - the last component is followed only if [followLast] is set or the path ends with a slash.
 *
 * Every component but the last of the result is a directory that exists; the last one may not
 * exist, so that callers can create it. Throws [WasiException].
 */
internal fun resolvePath(
    fileSystem: WasiFileSystem,
    base: List<String>,
    path: String,
    followLast: Boolean,
): ResolvedPath {
    if (path.isEmpty()) throw WasiException(Errno.NoEntry, "an empty path")
    if (NUL in path) throw WasiException(Errno.Invalid, "a NUL in a path")
    if (path.first() == SEPARATOR) throw WasiException(SANDBOX_ESCAPE, "an absolute path")
    var trailingSlash = path.last() == SEPARATOR
    val pending = ArrayDeque(path.split(SEPARATOR))
    val current = base.toMutableList()
    var expansions = 0
    while (pending.isNotEmpty()) {
        val component = pending.removeFirst()
        when (component) {
            "", CURRENT -> {
                continue
            }

            PARENT -> {
                if (current.size <= base.size) throw WasiException(SANDBOX_ESCAPE, "a path that leaves its directory")
                current.removeAt(current.lastIndex)
                continue
            }
        }
        val more = pending.any { it.isNotEmpty() }
        val candidate = current + component
        if (!more && !followLast && !trailingSlash) {
            current += component
            break
        }
        val stat =
            try {
                fileSystem.stat(candidate)
            } catch (missing: WasiException) {
                if (missing.errno == Errno.NoEntry && !more) {
                    current += component
                    break
                }
                throw missing
            }
        when {
            stat.type == FileType.SymbolicLink -> {
                if (++expansions > MAX_SYMLINK_EXPANSIONS) throw WasiException(Errno.Loop, "too many symbolic links")
                val target = fileSystem.readLink(candidate)
                if (target.isEmpty()) throw WasiException(Errno.NoEntry, "an empty symbolic link")
                if (NUL in target) throw WasiException(Errno.Invalid, "a NUL in a symbolic link target")
                if (target.first() == SEPARATOR) throw WasiException(SANDBOX_ESCAPE, "a link to an absolute path")
                // A link whose target ends with a slash still names a directory.
                if (!more && target.last() == SEPARATOR) trailingSlash = true
                target.split(SEPARATOR).asReversed().forEach { pending.addFirst(it) }
            }

            more && stat.type != FileType.Directory -> {
                throw WasiException(Errno.NotDirectory, candidate.joinToString("/"))
            }

            else -> {
                current += component
            }
        }
    }
    return ResolvedPath(current, trailingSlash)
}
