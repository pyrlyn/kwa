package kwa.wasi

import kwa.execution.FunctionInstance
import kwa.execution.HostExit
import kwa.execution.ImportResolver
import kwa.execution.MemoryInstance
import kwa.execution.ModuleInstance
import kwa.execution.Store
import kwa.module.FunctionType
import kwa.module.ValueType

/** The export a WASI command runs. */
public const val START_EXPORT: String = "_start"

/** The export a WASI reactor runs once before its other exports. */
public const val INITIALIZE_EXPORT: String = "_initialize"

/** The memory export WASI calls read and write. */
public const val MEMORY_EXPORT: String = "memory"

/**
 * A directory the guest may use: [fileSystem] appears to the guest under [guestPath]. A guest
 * reaches nothing outside its preopens.
 */
public class Preopen(
    public val guestPath: String,
    public val fileSystem: WasiFileSystem,
)

/**
 * What a guest sees of the world. Nothing is shared by default: no arguments, no environment,
 * empty standard input, discarded output and no directories. [arguments] includes the program
 * name, `argv[0]`; [environment] holds `KEY=VALUE` strings.
 */
public class WasiConfig(
    public val clock: WasiClock,
    public val random: WasiRandom,
    public val arguments: List<String> = emptyList(),
    public val environment: List<String> = emptyList(),
    public val stdin: WasiInput = WasiInput.EMPTY,
    public val stdout: WasiOutput = WasiOutput.DISCARD,
    public val stderr: WasiOutput = WasiOutput.DISCARD,
    public val preopens: List<Preopen> = emptyList(),
    /** Which of the descriptors 0, 1 and 2 report themselves as a terminal. */
    public val terminals: Set<Int> = emptySet(),
)

/** `proc_exit`: the guest ended itself with [code]. */
public class WasiExit(
    public val code: Int,
) : HostExit("exit with status $code")

private val I32 = ValueType.I32

/** The size of the scratch buffer streams are read into and written from. */
private const val STREAM_CHUNK_BYTES = 65536

private const val STDIN = 0
private const val STDOUT = 1
private const val STDERR = 2

/**
 * The `wasi_snapshot_preview1` host for one guest instance: its descriptor table and the
 * implementation of every preview 1 function. Use [imports] when instantiating the module, then
 * [start] for a command or [bind] followed by calls to the exports for a reactor.
 *
 * Calls that preview 1 defines but KWA does not implement (sockets, `proc_raise`) are still
 * provided, so that modules importing them link: the socket calls return [Errno.NotSocket]
 * (or [Errno.BadFd] for a descriptor that does not exist) and `proc_raise` returns [Errno.NoSys]. Not thread-safe; one [Wasi] serves one instance.
 */
public class Wasi(
    private val config: WasiConfig,
) : AutoCloseable {
    private val descriptors = HashMap<Int, Descriptor>()
    private var closed = false
    private var boundMemory: GuestMemory? = null
    private val arguments = config.arguments.map { it.encodeToByteArray() }
    private val environment = config.environment.map { it.encodeToByteArray() }
    private val functions = HashMap<Store, Map<String, FunctionInstance>>()

    init {
        descriptors[STDIN] = StreamDescriptor(config.stdin, null, STDIN in config.terminals, STDIN_RIGHTS)
        descriptors[STDOUT] = StreamDescriptor(null, config.stdout, STDOUT in config.terminals, STDOUT_RIGHTS)
        descriptors[STDERR] = StreamDescriptor(null, config.stderr, STDERR in config.terminals, STDOUT_RIGHTS)
        for ((index, preopen) in config.preopens.withIndex()) {
            descriptors[FIRST_PREOPEN_FD + index] =
                DirectoryDescriptor(preopen.fileSystem, emptyList(), preopen.guestPath, DIRECTORY_RIGHTS, ALL_RIGHTS)
        }
    }

    /** Resolves the `wasi_snapshot_preview1` imports to host functions in [store]; other modules to [fallback]. */
    public fun imports(
        store: Store,
        fallback: ImportResolver = ImportResolver.NONE,
    ): ImportResolver {
        checkOpen()
        val defined =
            functions.getOrPut(store) {
                definitions().associate { definition ->
                    definition.name to
                        store.hostFunction(FunctionType(definition.parameters, definition.results)) { values ->
                            checkOpen()
                            definition.call(values)
                        }
                }
            }
        return ImportResolver { module, name ->
            if (module == WASI_PREVIEW1_MODULE) defined[name] else fallback.resolve(module, name)
        }
    }

    /** Lets the WASI calls reach the memory [instance] exports as [MEMORY_EXPORT]. */
    public fun bind(instance: ModuleInstance) {
        val memory =
            instance.export(MEMORY_EXPORT) as? MemoryInstance
                ?: throw IllegalArgumentException("the module exports no memory named \"$MEMORY_EXPORT\"")
        bind(memory)
    }

    /** Lets the WASI calls reach [memory]: for embedders whose guest imports its memory. */
    public fun bind(memory: MemoryInstance) {
        checkOpen()
        boundMemory = GuestMemory(memory)
    }

    /**
     * Releases guest-owned descriptors after the last call to this instance. The embedder still
     * owns the preopens and streams supplied in [WasiConfig]. Idempotent; cannot be rebound.
     */
    public override fun close() {
        if (closed) return
        closed = true
        boundMemory = null
        functions.clear()
        val remaining = descriptors.values.toList()
        descriptors.clear()
        var failure: Throwable? = null
        for (descriptor in remaining) {
            try {
                descriptor.release()
            } catch (error: Throwable) {
                if (failure == null) failure = error
                else if (failure !== error) failure.addSuppressed(error)
            }
        }
        failure?.let { throw it }
    }

    private fun checkOpen() {
        check(!closed) { "Wasi is closed" }
    }

    /**
     * Runs a command: binds [instance], calls its [START_EXPORT] and returns the exit status, 0
     * when `_start` returns and the code passed to `proc_exit` otherwise. A trap propagates as
     * [kwa.execution.Trap].
     */
    public fun start(instance: ModuleInstance): Int {
        bind(instance)
        return try {
            instance.invoke(START_EXPORT)
            0
        } catch (exit: WasiExit) {
            exit.code
        }
    }

    /** Binds a reactor and runs its [INITIALIZE_EXPORT], if it has one. */
    public fun initialize(instance: ModuleInstance) {
        bind(instance)
        if (instance.export(INITIALIZE_EXPORT) != null) instance.invoke(INITIALIZE_EXPORT)
    }

    private val memory: GuestMemory
        get() = boundMemory ?: throw WasiException(Errno.Fault, "no memory is bound; call Wasi.bind")

    private fun definitions(): List<Definition> {
        val calls = WasiCalls(this)
        return calls.definitions()
    }

    // The state the calls in [WasiCalls] work on.

    internal val guest: GuestMemory get() = memory
    internal val table: HashMap<Int, Descriptor> get() = descriptors
    internal val argumentBytes: List<ByteArray> get() = arguments
    internal val environmentBytes: List<ByteArray> get() = environment
    internal val clock: WasiClock get() = config.clock
    internal val random: WasiRandom get() = config.random
    internal val chunk = ByteArray(STREAM_CHUNK_BYTES)

    /** The lowest free descriptor number. */
    internal fun allocate(descriptor: Descriptor): Int {
        var fd = FIRST_PREOPEN_FD
        while (fd in descriptors) fd++
        descriptors[fd] = descriptor
        return fd
    }
}

/** One preview 1 function: its name, its core signature and how to run it. */
internal class Definition(
    val name: String,
    val parameters: List<ValueType>,
    val results: List<ValueType>,
    val call: (List<kwa.execution.Value>) -> List<kwa.execution.Value>,
)

internal val ERRNO_RESULT = listOf(I32)
