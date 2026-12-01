package kwa.execution.aot

import kwa.execution.PrecompiledCode

/** 4 MiB: how much native stack compiled code may use before it traps with "call stack exhausted". */
public const val DEFAULT_STACK_BUDGET_BYTES: Long = 4L shl 20

/**
 * How [compileArtifact] and [loadArtifact] reach the outside world.
 *
 * [compiler] is the clang that turns LLVM IR into a shared library; null means the `KWA_CC`
 * environment variable, or `clang` on the `PATH`. [scratchDirectory] holds the short-lived files
 * of compiling and loading (each is deleted at once); null means `TMPDIR`, or `/tmp`.
 * [stackBudgetBytes] bounds the native stack compiled code may use; the thread that runs it must
 * have that much free stack.
 *
 * [cacheDirectory] keeps the native library of every loaded artifact, named by its SHA-256, so
 * that the next load of the same artifact opens the same file; null means the `KWA_AOT_CACHE`
 * environment variable, or no cache (each load writes a scratch file and deletes it again). On
 * macOS the first load of a new library file costs tens of milliseconds for the code-signature
 * check, so a cache pays off for artifacts that are run repeatedly.
 */
public class AotOptions(
    public val compiler: String? = null,
    public val scratchDirectory: String? = null,
    public val stackBudgetBytes: Long = DEFAULT_STACK_BUDGET_BYTES,
    public val cacheDirectory: String? = null,
)

/** The result of [compileArtifact]: the artifact, and which functions it does and does not cover. */
public class CompiledArtifact(
    public val bytes: ByteArray,
    /** The indexes, in the function index space, of the functions compiled to native code. */
    public val compiledFunctions: List<Int>,
    /** The functions that stay in the interpreter, by index, with the reason. */
    public val fallbacks: Map<Int, String>,
    /** The LLVM IR the library was built from, for debugging (`kwa compile --emit-llvm`). */
    public val llvmIr: String,
)

/**
 * Compiles the module in [wasm] ahead of time: decodes and validates it, lowers every function
 * the AOT compiler supports to LLVM IR, builds a shared library from it with clang, and packs
 * header, module and library into one artifact.
 *
 * Throws [kwa.binary.ModuleDecodeException] or [kwa.validation.ModuleValidationException] for a
 * bad module, and [AotException] if the toolchain fails or this host has no AOT target.
 */
public expect fun compileArtifact(
    wasm: ByteArray,
    options: AotOptions = AotOptions(),
): CompiledArtifact

/**
 * Loads an artifact written by [compileArtifact]. Rejects it with [AotException] unless its
 * format version, engine version and target triple are this engine's and its module matches the
 * module hash in its header; then loads the native library and returns its code, ready for
 * [kwa.execution.instantiate].
 */
public expect fun loadArtifact(
    artifact: ByteArray,
    options: AotOptions = AotOptions(),
): PrecompiledCode

/** The target triple of this host, as artifacts record it; throws [AotException] if AOT does not support the host. */
public expect fun hostTargetTriple(): String

/** Reads the header of [artifact] without checking it against this engine; throws [AotException] if it is malformed. */
public fun readArtifactHeader(artifact: ByteArray): ArtifactHeader = decodeArtifact(artifact).header
