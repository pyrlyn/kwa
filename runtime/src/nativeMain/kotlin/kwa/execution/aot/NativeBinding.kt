@file:OptIn(ExperimentalForeignApi::class)

package kwa.execution.aot

import kotlinx.cinterop.CPointed
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.Pinned
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.get
import kotlinx.cinterop.invoke
import kotlinx.cinterop.pin
import kotlinx.cinterop.set
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.toLong
import kwa.execution.ModuleInstance
import kwa.execution.NULL_REFERENCE
import kwa.execution.Trap
import kwa.execution.TrapKind
import kwa.execution.toUnsignedLong

/** What a callback returns to native code: go on, or return because the context holds a trap. */
private const val CALLBACK_OK = 0
private const val CALLBACK_TRAPPED = 1

/** What `memory.grow` returns when it fails. */
private const val GROW_FAILED = -1

/**
 * The runtime half of the native ABI for one instance: the context native code receives, the
 * globals it reads, and the callbacks it makes for calls, `call_indirect` and `memory.grow`.
 *
 * Kotlin owns the state: the instance's [kwa.execution.GlobalInstance] slots and its memory's
 * `ByteArray`. While native code runs, the globals are copied into [globals] and the memory is
 * pinned so that native code can address it; every crossing between native code and the rest of
 * the engine copies the globals over and re-reads the memory's address, which `memory.grow`
 * changes.
 */
internal class NativeBinding(
    val instance: ModuleInstance,
    private val stackBudget: Long,
) {
    private val context = LongArray(ContextSlot.COUNT)
    private val globals = LongArray(maxOf(instance.globals.size, 1))

    /** How many native calls of this instance are active, the outermost one included. */
    private var depth = 0
    private var pinnedContext: Pinned<LongArray>? = null
    private var pinnedGlobals: Pinned<LongArray>? = null
    private var self: StableRef<NativeBinding>? = null

    /** The memory array native code currently addresses, and every array pinned since the outermost entry. */
    private var memoryBytes: ByteArray? = null
    private val pinnedMemories = ArrayList<Pinned<ByteArray>>()

    /** The Kotlin failure behind a [TRAP_FOREIGN] code. */
    private var failure: Throwable? = null

    fun invoke(
        entry: NativeEntry,
        arguments: LongArray,
        resultCount: Int,
    ): LongArray {
        enter()
        try {
            syncIn()
            // A pinned array needs an element to take the address of.
            val argumentSlots = if (arguments.isEmpty()) LongArray(1) else arguments
            val results = LongArray(maxOf(resultCount, 1))
            // Inside native code of another instance of the store, its stack limit applies here too.
            if (context[ContextSlot.STACK_LIMIT] == 0L) context[ContextSlot.STACK_LIMIT] = instance.store.nativeStackLimit
            val argumentPin = argumentSlots.pin()
            val resultPin = results.pin()
            try {
                entry(pinnedContext!!.addressOf(0), argumentPin.addressOf(0), resultPin.addressOf(0))
            } finally {
                argumentPin.unpin()
                resultPin.unpin()
            }
            syncOut()
            val code = context[ContextSlot.TRAP]
            if (code != TRAP_NONE) {
                context[ContextSlot.TRAP] = TRAP_NONE
                throw takeFailure(code)
            }
            return if (results.size == resultCount) results else results.copyOf(resultCount)
        } finally {
            leave()
        }
    }

    private fun enter() {
        if (depth++ > 0) return
        val pinned = context.pin()
        pinnedContext = pinned
        val globalsPin = globals.pin()
        pinnedGlobals = globalsPin
        val reference = StableRef.create(this)
        self = reference
        context[ContextSlot.GLOBALS] = globalsPin.addressOf(0).toLong()
        context[ContextSlot.TRAP] = TRAP_NONE
        context[ContextSlot.CALL] = CALL_CALLBACK.toLong()
        context[ContextSlot.CALL_INDIRECT] = CALL_INDIRECT_CALLBACK.toLong()
        context[ContextSlot.MEMORY_GROW] = MEMORY_GROW_CALLBACK.toLong()
        context[ContextSlot.STACK_LIMIT] = 0
        context[ContextSlot.STACK_BUDGET] = stackBudget
        context[ContextSlot.SELF] = reference.asCPointer().toLong()
    }

    private fun leave() {
        if (--depth > 0) return
        pinnedMemories.forEach { it.unpin() }
        pinnedMemories.clear()
        memoryBytes = null
        pinnedGlobals?.unpin()
        pinnedGlobals = null
        pinnedContext?.unpin()
        pinnedContext = null
        self?.dispose()
        self = null
    }

    private fun takeFailure(code: Long): Throwable {
        if (code == TRAP_FOREIGN) {
            val held = failure ?: IllegalStateException("native code reported a host failure that is not held")
            failure = null
            return held
        }
        val kind = trapKindOf(code) ?: return IllegalStateException("native code reported the unknown trap code $code")
        return if (kind == TrapKind.CallStackExhausted) Trap(kind, "the native stack budget is used up") else Trap(kind)
    }

    /** Before native code runs: the globals and the memory address, from the instance. */
    private fun syncIn() {
        for (index in instance.globals.indices) globals[index] = instance.globals[index].slot
        syncMemory()
    }

    /** After native code ran: the mutable globals, back to the instance. */
    private fun syncOut() {
        for (index in instance.globals.indices) {
            val global = instance.globals[index]
            if (global.type.mutable) global.slot = globals[index]
        }
    }

    fun syncMemory() {
        val memory = instance.memories.firstOrNull()
        if (memory == null) {
            context[ContextSlot.MEMORY_BASE] = 0
            context[ContextSlot.MEMORY_SIZE] = 0
            context[ContextSlot.MEMORY_PAGES] = 0
            return
        }
        val bytes = memory.bytes
        if (bytes !== memoryBytes) {
            memoryBytes = bytes
            if (bytes.isEmpty()) {
                context[ContextSlot.MEMORY_BASE] = 0
            } else {
                val pinned = bytes.pin()
                pinnedMemories += pinned
                context[ContextSlot.MEMORY_BASE] = pinned.addressOf(0).toLong()
            }
        }
        context[ContextSlot.MEMORY_SIZE] = bytes.size.toLong()
        context[ContextSlot.MEMORY_PAGES] = memory.pages.toLong()
    }

    /**
     * Runs [action] on behalf of native code. A failure is held for the outermost [invoke] to
     * throw, and the context gets [TRAP_FOREIGN]; nothing is thrown through native frames.
     */
    fun callout(action: () -> Unit): Int {
        syncOut()
        val store = instance.store
        val outerLimit = store.nativeStackLimit
        if (outerLimit == 0L) store.nativeStackLimit = context[ContextSlot.STACK_LIMIT]
        return try {
            action()
            syncIn()
            CALLBACK_OK
        } catch (thrown: Throwable) {
            syncIn()
            failure = thrown
            context[ContextSlot.TRAP] = TRAP_FOREIGN
            CALLBACK_TRAPPED
        } finally {
            store.nativeStackLimit = outerLimit
        }
    }
}

private fun bindingOf(context: CPointer<LongVar>?): NativeBinding =
    context!![ContextSlot.SELF].toCPointer<CPointed>()!!.asStableRef<NativeBinding>().get()

private fun callFunction(
    context: CPointer<LongVar>?,
    function: Int,
    slots: CPointer<LongVar>?,
): Int {
    val binding = bindingOf(context)
    return binding.callout {
        val callee = binding.instance.functions[function]
        val arguments = LongArray(callee.type.parameters.size) { slots!![it] }
        val results = binding.instance.store.callFromNative(callee, arguments)
        for (at in results.indices) slots!![at] = results[at]
    }
}

private fun callIndirect(
    context: CPointer<LongVar>?,
    typeIndex: Int,
    tableIndex: Int,
    element: Int,
    slots: CPointer<LongVar>?,
): Int {
    val binding = bindingOf(context)
    return binding.callout {
        val instance = binding.instance
        val expected = instance.module.types[typeIndex]
        val table = instance.tables[tableIndex]
        if (element.toUnsignedLong() >= table.elements.size) throw Trap(TrapKind.UndefinedElement)
        val reference = table.elements[element]
        if (reference == NULL_REFERENCE) throw Trap(TrapKind.UninitializedElement)
        val callee = instance.store.functions[reference.toInt()]
        if (callee.type != expected) throw Trap(TrapKind.IndirectCallTypeMismatch)
        val arguments = LongArray(expected.parameters.size) { slots!![it] }
        val results = instance.store.callFromNative(callee, arguments)
        for (at in results.indices) slots!![at] = results[at]
    }
}

private fun growMemory(
    context: CPointer<LongVar>?,
    delta: Int,
): Int {
    val binding = bindingOf(context)
    return try {
        val result = binding.instance.memories[0].grow(delta.toUnsignedLong())
        binding.syncMemory()
        result
    } catch (_: Throwable) {
        GROW_FAILED
    }
}

private val CALL_CALLBACK = staticCFunction(::callFunction)

private val CALL_INDIRECT_CALLBACK = staticCFunction(::callIndirect)

private val MEMORY_GROW_CALLBACK = staticCFunction(::growMemory)
