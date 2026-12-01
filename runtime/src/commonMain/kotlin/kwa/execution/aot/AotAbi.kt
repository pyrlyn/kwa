package kwa.execution.aot

import kwa.execution.TrapKind

// The contract between the native code the AOT compiler emits and the runtime that calls it.
// Both sides read these numbers, so a change to any of them is a change of the ABI and must bump
// [AOT_ABI_VERSION]; artifacts built against another version are rejected when they are loaded.

/** The version of the native-code ABI and of the artifact layout. Bump it on every change to either. */
public const val AOT_ABI_VERSION: Int = 1

/**
 * The engine version written into every artifact. An artifact is only loaded by the engine
 * version that wrote it, as with Wasmtime's `.cwasm` files.
 */
public const val ENGINE_VERSION: String = "kwa-0.1.0"

/**
 * The slots of the context every compiled function receives as its first argument: an array of
 * 64-bit words owned by the runtime. Native code reads and writes them; the runtime keeps them in
 * step with the instance on every crossing.
 */
internal object ContextSlot {
    /** The address of byte 0 of memory 0, or 0 when the instance has no memory or it is empty. */
    const val MEMORY_BASE = 0

    /** The size of memory 0 in bytes. */
    const val MEMORY_SIZE = 1

    /** The address of the instance's global slots: one 64-bit word per global, imports first. */
    const val GLOBALS = 2

    /** 0 while the code runs normally; a trap code (see [trapCode]) once it traps. */
    const val TRAP = 3

    /** `i32 (ptr context, i32 function, ptr slots)`: calls a function that has no native code. */
    const val CALL = 4

    /** `i32 (ptr context, i32 type, i32 table, i32 element, ptr slots)`: `call_indirect`. */
    const val CALL_INDIRECT = 5

    /** `i32 (ptr context, i32 delta)`: `memory.grow`; updates [MEMORY_BASE], [MEMORY_SIZE] and [MEMORY_PAGES]. */
    const val MEMORY_GROW = 6

    /** The lowest stack address compiled code may reach; 0 outside of compiled code. */
    const val STACK_LIMIT = 7

    /** How many bytes of native stack compiled code may use below the outermost entry. */
    const val STACK_BUDGET = 8

    /** A stable reference to the runtime's binding of the instance, for the callbacks. */
    const val SELF = 9

    /**
     * The size of memory 0 in pages, for `memory.size`. Not always [MEMORY_SIZE] / 64 KiB: under
     * a memory cap below one page a one-page memory has fewer bytes (decision 0005).
     */
    const val MEMORY_PAGES = 10

    /** How many slots the context has. */
    const val COUNT = 11
}

/** No trap. */
internal const val TRAP_NONE = 0L

/** The trap is a Kotlin [kwa.execution.Trap] (or another failure) the runtime holds on to. */
internal const val TRAP_FOREIGN = -1L

/** The code native code stores in [ContextSlot.TRAP] when it traps with [kind]. */
internal fun trapCode(kind: TrapKind): Long = kind.ordinal.toLong() + 1

/** The trap kind of a code native code stored, or null for [TRAP_FOREIGN] and unknown codes. */
internal fun trapKindOf(code: Long): TrapKind? = TrapKind.entries.getOrNull((code - 1).toInt())

/** The symbol of the native entry point of the function at [index] of the function index space. */
internal fun entrySymbol(index: Int): String = "kwa_entry_$index"

/** A global the native library exports with the value of [AOT_ABI_VERSION] it was built for. */
internal const val ABI_SYMBOL = "kwa_abi_version"
