package kwa.execution

import kwa.module.FunctionType
import kwa.module.ValueType

/** An exception without a handle: no `exnref` in the store refers to it. */
private const val NO_HANDLE = -1

/** How many handles the store gives out before it first looks for ones that are no longer used. */
private const val INITIAL_HANDLES = 1024

private const val GROWTH_FACTOR = 2

/**
 * An exception tag. Tags are compared by identity, not by type: a clause catches only what was
 * thrown with the very same tag, so modules that catch each other's exceptions share one by import.
 */
public class TagInstance internal constructor(
    internal val store: Store,
    /** What an exception with this tag carries: the parameters. There are no results. */
    public val type: FunctionType,
) : Extern

/** An exception of a guest: its tag and the values it was thrown with. */
public class ExceptionInstance internal constructor(
    public val tag: TagInstance,
    /** The values; see [slotCount]. An `exnref` is kept in [references] instead, as its slot can be reused. */
    private val slots: LongArray,
    private val references: Array<ExceptionInstance?>?,
) {
    /** The index of this exception in its store's [ExceptionHandles] while an `exnref` may refer to it. */
    internal var handle: Int = NO_HANDLE

    public val arguments: List<Value>
        get() =
            tag.type.parameters.mapIndexed { index, type ->
                if (type == ValueType.ExnRef) {
                    Value.ExnRef(references!![index])
                } else {
                    tag.store.fromSlot(type, slots[index], high(index))
                }
            }

    /** The value at [index] as a slot; gives a nested exception a handle. */
    internal fun slot(index: Int): Long =
        if (tag.type.parameters[index] == ValueType.ExnRef) {
            tag.store.exceptions.slotOf(references!![index])
        } else {
            slots[index]
        }

    /** The high half of the vector at [index], and zero for any other value. */
    internal fun high(index: Int): Long {
        val types = tag.type.parameters
        return if (types[index] == ValueType.V128) slots[types.size + index] else 0L
    }
}

/**
 * Carries an exception of a guest through Kotlin code. [Store.invoke] throws it when no guest frame
 * catches the exception. A host function may throw it, one it caught or a new one made with
 * [Store.exception], and the guest that called it can then catch the exception. This is the only
 * way from Kotlin to a guest's `catch`: any other Kotlin exception ends the guest (see [Trap]).
 */
public class GuestException(
    public val exception: ExceptionInstance,
) : Exception("uncaught exception")

/** An exception with [tag] whose values are [slots]; see [slotCount]. The exception keeps the array. */
internal fun newException(
    tag: TagInstance,
    slots: LongArray,
): ExceptionInstance {
    val types = tag.type.parameters
    val references =
        if (ValueType.ExnRef in types) {
            Array(types.size) { if (types[it] == ValueType.ExnRef) tag.store.exceptions[slots[it]] else null }
        } else {
            null
        }
    return ExceptionInstance(tag, slots, references)
}

/**
 * The exceptions of a store that `exnref` values refer to: the slot of an `exnref` is an index
 * into this list. A guest can make any number of them in a loop, so entries that nothing refers to
 * any more are reused. What is still in use is found by looking at every place that can hold an
 * `exnref`: the frames of the running interpreters, and the tables and globals of that type. A
 * frame's registers have no types, so a number that happens to equal an index keeps that entry
 * alive a little longer; the other way round cannot happen.
 */
internal class ExceptionHandles(
    private val store: Store,
) {
    private val entries = ArrayList<ExceptionInstance?>()
    private val free = ArrayList<Int>()
    private var limit = INITIAL_HANDLES

    /** The tables and globals that hold `exnref` values, wherever they were made. */
    val tables = ArrayList<TableInstance>()
    val globals = ArrayList<GlobalInstance>()

    /** How many exceptions have a handle. */
    val size: Int get() = entries.size - free.size

    operator fun get(slot: Long): ExceptionInstance? =
        if (slot == NULL_REFERENCE) null else checkNotNull(entries[slot.toInt()]) { "a stale exception reference" }

    /** The `exnref` for [exception]; the same one for as long as anything refers to it. */
    fun slotOf(exception: ExceptionInstance?): Long {
        if (exception == null) return NULL_REFERENCE
        if (exception.handle == NO_HANDLE) {
            exception.handle =
                if (free.isEmpty()) {
                    entries += exception
                    entries.lastIndex
                } else {
                    free.removeAt(free.lastIndex).also { entries[it] = exception }
                }
        }
        return exception.handle.toLong()
    }

    /**
     * Reuses the entries nothing refers to, when there are many. Only for points where every
     * `exnref` in use is in a frame, a table or a global: not while Kotlin code holds a bare slot.
     */
    fun collectIfCrowded() {
        if (size < limit) return
        val used = BooleanArray(entries.size)

        fun mark(slot: Long) {
            if (slot in used.indices) used[slot.toInt()] = true
        }
        store.interpreters.forEach { it.forEachSlot(::mark) }
        tables.forEach { it.elements.forEach(::mark) }
        globals.forEach { mark(it.slot) }
        for (index in entries.indices) {
            val entry = entries[index]
            if (entry == null || used[index]) continue
            entry.handle = NO_HANDLE
            entries[index] = null
            free += index
        }
        limit = maxOf(INITIAL_HANDLES, size * GROWTH_FACTOR)
    }
}
