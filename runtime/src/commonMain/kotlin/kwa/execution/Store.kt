@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package kwa.execution

import kwa.module.FunctionType
import kwa.module.GlobalType
import kwa.module.Limits
import kwa.module.MemoryType
import kwa.module.TableType
import kwa.module.ValueType
import kotlin.concurrent.atomics.AtomicInt

/** A page of linear memory: 64 KiB. */
public const val PAGE_SIZE: Int = 65536

/** The most pages a 32-bit address can reach (4 GiB); `memory.grow` past it fails. */
internal const val MAX_SPEC_PAGES: Long = 65536

/**
 * The most pages KWA allocates for one memory. A memory is one Kotlin `ByteArray`, which holds
 * fewer than 2^31 bytes, so this is 32767 pages (just under 2 GiB) rather than the 65536 of the
 * specification. See docs/decisions/0003-interpreter.md.
 */
public const val MAX_MEMORY_PAGES: Int = Int.MAX_VALUE / PAGE_SIZE

/** The most elements KWA allocates for one table; `table.grow` past it returns -1. */
public const val MAX_TABLE_ELEMENTS: Int = 10_000_000

/** The specification bounds a table by a u32 size. */
internal const val MAX_SPEC_TABLE_ELEMENTS: Long = 0xFFFF_FFFFL

/** The slot value of a null reference: `ref.null func`, `ref.null extern` or `ref.null exn`. */
internal const val NULL_REFERENCE: Long = -1L

internal const val U32_MASK: Long = 0xFFFF_FFFFL

private const val INTERRUPT_IDLE = 0
private const val INTERRUPT_RUNNING = 1
private const val INTERRUPT_REQUESTED = 2

/**
 * Everything a set of instances can share: function, table, memory, global and tag instances. A
 * reference value is only meaningful inside the store that made it, so instances that link
 * against each other must live in one store. Only [interrupt] is safe to call from another thread.
 */
public class Store(
    /** What the code in this store may use; no limits by default. */
    public val limits: StoreLimits = StoreLimits(),
) {
    /** Whether the code charges gas: compiled with `gas` instructions (decision 0005). */
    internal val metered: Boolean = limits.gas != null

    /** The gas left; meaningful only when [metered]. */
    internal var gasLeft: Long = limits.gas ?: 0L

    /**
     * The gas left, or null when the store does not meter. Code that runs out traps with
     * [TrapKind.OutOfGas] and leaves zero; set a new amount to refill.
     */
    public var gas: Long?
        get() = if (metered) gasLeft else null
        set(value) {
            check(metered) { "the store does not meter gas" }
            require(value != null && value >= 0) { "gas must be zero or more" }
            gasLeft = value
        }

    /** The elements in all tables of the store, for [StoreLimits.maxTableElements]. */
    private var tableElements: Long = 0

    /** Counts [count] more table elements, or returns false and counts nothing when they pass the cap. */
    internal fun claimTableElements(count: Long): Boolean {
        val claimed = tableElements + count
        if (claimed > (limits.maxTableElements ?: Long.MAX_VALUE)) return false
        tableElements = claimed
        return true
    }

    private val interruption = if (limits.interruptible) AtomicInt(INTERRUPT_IDLE) else null

    /**
     * Requests that the current guest invocation stop at its next interpreter checkpoint.
     * Safe to call from a watchdog thread; no other store operations are thread-safe.
     *
     * Returns true if this call recorded a request, false when the store is idle, interruption is
     * disabled, or a request is already pending. A request never queues up for a later invocation.
     * A guest that reaches a checkpoint traps with [TrapKind.Interrupted]: the entry of a function,
     * the header of a loop, and the return of a host function. Blocking host functions are not
     * interrupted in place. Stop or join the per-call watchdog before a new invocation.
     */
    public fun interrupt(): Boolean =
        interruption?.compareAndSet(INTERRUPT_RUNNING, INTERRUPT_REQUESTED) == true

    /** A checkpoint: traps when [interrupt] has recorded a request for the running invocation. */
    internal fun checkInterruption() {
        if (interruption?.load() == INTERRUPT_REQUESTED) throw Trap(TrapKind.Interrupted)
    }

    internal val functions = ArrayList<FunctionInstance>()
    internal val externs = ArrayList<Any?>()
    internal val exceptions = ExceptionHandles(this)

    /** The interpreters at work, the outermost first: more than one while a host function calls back. */
    internal val interpreters = ArrayList<Interpreter>()

    /** How many host calls are currently re-entering the engine, to bound host-to-guest recursion. */
    internal var nesting = 0

    /**
     * While native code runs: the lowest native stack address compiled code of any instance in
     * this store may reach; 0 otherwise. Set by the outermost native call, so that recursion
     * through other instances' native code is bounded by the same budget (see docs/aot.md).
     */
    internal var nativeStackLimit: Long = 0

    internal fun register(function: FunctionInstance): FunctionInstance {
        check(function.address < 0) { "the function belongs to a store already" }
        function.address = functions.size
        function.store = this
        functions += function
        return function
    }

    /** A host function that guests can import or call through a table. */
    public fun hostFunction(
        type: FunctionType,
        body: (List<Value>) -> List<Value>,
    ): FunctionInstance = register(HostFunction(type, body))

    public fun table(
        type: TableType,
        initial: Value = Value.default(type.elementType),
    ): TableInstance {
        val table = TableInstance(this, type)
        table.allocate(type.limits.min.toLong(), toSlot(initial))
        return table
    }

    public fun memory(type: MemoryType): MemoryInstance = MemoryInstance(this, type.limits)

    public fun global(
        type: GlobalType,
        value: Value,
    ): GlobalInstance = GlobalInstance(this, type, toSlot(value), highHalf(value))

    /** A tag that guests can import. What an exception with it carries is the parameters of [type]. */
    public fun tag(type: FunctionType): TagInstance {
        require(type.results.isEmpty()) { "a tag has no results" }
        return TagInstance(this, type)
    }

    /** An exception with [tag] for a host function to throw into the guest, in a [GuestException]. */
    public fun exception(
        tag: TagInstance,
        arguments: List<Value> = emptyList(),
    ): ExceptionInstance {
        require(tag.store === this) { "the tag belongs to another store" }
        requireTypes(tag.type.parameters, arguments)
        return newException(tag, toSlots(tag.type.parameters, arguments))
    }

    private fun requireTypes(
        parameters: List<ValueType>,
        arguments: List<Value>,
    ) {
        require(arguments.size == parameters.size && arguments.indices.all { arguments[it].type == parameters[it] }) {
            "expected arguments (${parameters.joinToString(" ") { it.text }}), " +
                "got (${arguments.joinToString(" ") { it.type.text }})"
        }
    }

    /**
     * The slot form of [value]. A reference must belong to this store. Of a vector this is the low
     * half; [highHalf] has the other one.
     */
    internal fun toSlot(value: Value): Long =
        when (value) {
            is Value.I32 -> {
                value.value.toLong()
            }

            is Value.I64 -> {
                value.value
            }

            is Value.F32 -> {
                value.bits.toLong()
            }

            is Value.F64 -> {
                value.bits
            }

            is Value.V128 -> {
                value.low
            }

            is Value.FuncRef -> {
                value.function?.let {
                    require(it.store === this) { "a function reference from another store" }
                    it.address.toLong()
                } ?: NULL_REFERENCE
            }

            is Value.ExternRef -> {
                if (value.reference == null) {
                    NULL_REFERENCE
                } else {
                    externs += value.reference
                    (externs.size - 1).toLong()
                }
            }

            is Value.ExnRef -> {
                require(value.exception == null || value.exception.tag.store === this) {
                    "an exception reference from another store"
                }
                exceptions.slotOf(value.exception)
            }
        }

    internal fun fromSlot(
        type: ValueType,
        slot: Long,
        high: Long = 0L,
    ): Value =
        when (type) {
            ValueType.I32 -> Value.I32(slot.toInt())
            ValueType.I64 -> Value.I64(slot)
            ValueType.F32 -> Value.F32(slot.toInt())
            ValueType.F64 -> Value.F64(slot)
            ValueType.FuncRef -> Value.FuncRef(if (slot == NULL_REFERENCE) null else functions[slot.toInt()])
            ValueType.ExternRef -> Value.ExternRef(if (slot == NULL_REFERENCE) null else externs[slot.toInt()])
            ValueType.ExnRef -> Value.ExnRef(exceptions[slot])
            ValueType.V128 -> Value.V128(slot, high)
        }

    /** The slots of [values], of the types [types], for a call or an exception; see [slotCount]. */
    private fun toSlots(
        types: List<ValueType>,
        values: List<Value>,
    ): LongArray {
        val slots = LongArray(slotCount(types))
        for ((index, value) in values.withIndex()) {
            slots[index] = toSlot(value)
            if (value is Value.V128) slots[types.size + index] = value.high
        }
        return slots
    }

    /** The values of the types [types] in the slots of a call; see [slotCount]. */
    private fun fromSlots(
        types: List<ValueType>,
        slots: LongArray,
    ): List<Value> =
        List(types.size) { fromSlot(types[it], slots[it], if (types[it] == ValueType.V128) slots[types.size + it] else 0L) }

    /**
     * Calls [function] with [arguments] and returns its results. Throws [Trap] if the guest traps,
     * [GuestException] if it throws an exception that no guest frame catches,
     * and [IllegalArgumentException] if the arguments do not match the function's parameters.
     */
    public fun invoke(
        function: FunctionInstance,
        arguments: List<Value>,
    ): List<Value> {
        require(function.store === this) { "the function belongs to another store" }
        val parameters = function.type.parameters
        requireTypes(parameters, arguments)
        return fromSlots(function.type.results, call(function, toSlots(parameters, arguments)))
    }

    internal fun call(
        function: FunctionInstance,
        arguments: LongArray,
    ): LongArray =
        when (function) {
            is HostFunction -> {
                callHost(function, arguments)
            }

            is WasmFunction -> {
                if (nesting >=
                    MAX_NESTED_INVOCATIONS
                ) {
                    throw Trap(TrapKind.CallStackExhausted, "too many nested invocations")
                }
                val outermost = nesting == 0
                if (outermost) interruption?.store(INTERRUPT_RUNNING)
                nesting++
                try {
                    function.native?.call(arguments) ?: Interpreter(this).run(function, arguments)
                } finally {
                    nesting--
                    if (outermost) interruption?.store(INTERRUPT_IDLE)
                }
            }
        }

    /**
     * A call made by native code, through its callbacks: like [call], but not counted as a host
     * re-entering the engine. Native recursion is bounded by the stack check of the compiled code
     * instead, which every round trip through native code passes.
     */
    internal fun callFromNative(
        function: FunctionInstance,
        arguments: LongArray,
    ): LongArray =
        when (function) {
            is HostFunction -> callHost(function, arguments)
            is WasmFunction -> function.native?.call(arguments) ?: Interpreter(this).run(function, arguments)
        }

    internal fun callHost(
        function: HostFunction,
        arguments: LongArray,
    ): LongArray {
        val parameters = function.type.parameters
        val results =
            try {
                function.body(fromSlots(parameters, arguments))
            } catch (trap: Trap) {
                throw trap
            } catch (exit: HostExit) {
                throw exit
            } catch (thrown: GuestException) {
                if (thrown.exception.tag.store !== this) {
                    throw Trap(TrapKind.HostFunction, "an exception from another store", thrown)
                }
                throw thrown
            } catch (failure: Exception) {
                throw Trap(TrapKind.HostFunction, failure.message ?: failure::class.simpleName, failure)
            }
        val expected = function.type.results
        if (results.size != expected.size || results.indices.any { results[it].type != expected[it] }) {
            throw Trap(TrapKind.HostFunction, "the host function returned values of the wrong types")
        }
        return toSlots(expected, results)
    }
}

/**
 * How many slots values of [types] take when they cross into or out of the interpreter: one each,
 * and if there is a vector among them, as many again for the high halves, in the same order.
 */
internal fun slotCount(types: List<ValueType>): Int = if (ValueType.V128 in types) types.size * 2 else types.size

/** The high half of a vector, and zero for a scalar. */
internal fun highHalf(value: Value): Long = if (value is Value.V128) value.high else 0L

/** How deep host functions may re-enter the engine before it reports exhaustion. */
internal const val MAX_NESTED_INVOCATIONS = 100

/** Something an instance can import or export. */
public sealed interface Extern

/** A function: defined by a module, or provided by the host. */
public sealed class FunctionInstance(
    public val type: FunctionType,
) : Extern {
    internal var address: Int = -1
    internal var store: Store? = null
}

internal class HostFunction(
    type: FunctionType,
    val body: (List<Value>) -> List<Value>,
) : FunctionInstance(type)

public class TableInstance internal constructor(
    internal val store: Store,
    type: TableType,
) : Extern {
    public val elementType: ValueType = type.elementType
    public val max: Long? = type.limits.max?.toLong()
    internal var elements: LongArray = LongArray(0)

    init {
        if (elementType == ValueType.ExnRef) store.exceptions.tables += this
    }

    public val size: Int get() = elements.size

    /** The type a module importing this table sees: its current size is the minimum. */
    public val type: TableType get() = TableType(elementType, Limits(size.toUInt(), max?.toUInt()))

    internal fun allocate(
        count: Long,
        initial: Long,
    ) {
        if (count > MAX_TABLE_ELEMENTS) throw Trap(TrapKind.ResourceLimit, "a table of $count elements")
        if (!store.claimTableElements(count)) {
            val cap = store.limits.maxTableElements
            throw Trap(TrapKind.ResourceLimit, "a table of $count elements takes the store over its limit of $cap")
        }
        elements = LongArray(count.toInt()) { initial }
    }

    /** `table.grow`: the old size, or -1 when the table cannot grow by [delta]. */
    internal fun grow(
        delta: Long,
        initial: Long,
    ): Int {
        val old = elements.size
        val wanted = old + delta
        if (wanted > (max ?: MAX_SPEC_TABLE_ELEMENTS) || wanted > MAX_TABLE_ELEMENTS) return -1
        if (!store.claimTableElements(delta)) return -1
        val grown = elements.copyOf(wanted.toInt())
        grown.fill(initial, old, wanted.toInt())
        elements = grown
        return old
    }

    public operator fun get(index: Int): Value {
        if (index !in elements.indices) throw Trap(TrapKind.TableOutOfBounds)
        return store.fromSlot(elementType, elements[index])
    }

    public operator fun set(
        index: Int,
        value: Value,
    ) {
        require(value.type == elementType) { "a ${value.type.text} in a table of ${elementType.text}" }
        if (index !in elements.indices) throw Trap(TrapKind.TableOutOfBounds)
        elements[index] = store.toSlot(value)
    }
}

/** A linear memory: a byte array whose size is a whole number of pages. */
public class MemoryInstance internal constructor(
    internal val store: Store,
    limits: Limits,
) : Extern {
    public val max: Long? = limits.max?.toLong()
    internal var bytes: ByteArray

    /** The size in pages. A sub-page memory (see [StoreLimits.maxMemoryBytes]) has one page but fewer bytes. */
    public var pages: Int
        private set

    init {
        val pages = limits.min.toLong()
        if (pages > MAX_MEMORY_PAGES) throw Trap(TrapKind.ResourceLimit, "a memory of $pages pages")
        val wanted = pages * PAGE_SIZE
        val cap = store.limits.maxMemoryBytes
        bytes =
            when {
                cap == null || wanted <= cap -> ByteArray(wanted.toInt())
                pages == 1L -> ByteArray(cap.toInt())
                else -> throw Trap(TrapKind.ResourceLimit, "a memory of $pages pages is over the limit of $cap bytes")
            }
        this.pages = pages.toInt()
    }

    public val type: MemoryType get() = MemoryType(Limits(pages.toUInt(), max?.toUInt()))

    /** `memory.grow`: the old size in pages, or -1 when the memory cannot grow by [delta] pages. */
    internal fun grow(delta: Long): Int {
        val old = pages
        if (delta == 0L) return old
        val wanted = old + delta
        if (wanted > (max ?: MAX_SPEC_PAGES) || wanted > MAX_MEMORY_PAGES) return -1
        val cap = store.limits.maxMemoryBytes
        if (cap != null && wanted * PAGE_SIZE > cap) return -1
        bytes = bytes.copyOf(wanted.toInt() * PAGE_SIZE)
        pages = wanted.toInt()
        return old
    }

    /** A copy of [length] bytes at [address]. */
    public fun read(
        address: Int,
        length: Int,
    ): ByteArray {
        if (address < 0 || length < 0 || address.toLong() + length > bytes.size) throw Trap(TrapKind.MemoryOutOfBounds)
        return bytes.copyOfRange(address, address + length)
    }

    public fun write(
        address: Int,
        data: ByteArray,
    ) {
        if (address < 0 || address.toLong() + data.size > bytes.size) throw Trap(TrapKind.MemoryOutOfBounds)
        data.copyInto(bytes, address)
    }
}

public class GlobalInstance internal constructor(
    internal val store: Store,
    public val type: GlobalType,
    internal var slot: Long,
    /** The high half of a vector; [slot] is then the low one. */
    internal var high: Long = 0L,
) : Extern {
    init {
        if (type.valueType == ValueType.ExnRef) store.exceptions.globals += this
    }

    public var value: Value
        get() = store.fromSlot(type.valueType, slot, high)
        set(value) {
            check(type.mutable) { "the global is immutable" }
            require(value.type == type.valueType) { "a ${value.type.text} in a global of ${type.valueType.text}" }
            slot = store.toSlot(value)
            high = highHalf(value)
        }
}

/**
 * Limits for the code in one [Store] (decision 0005).
 *
 * [maxMemoryBytes] caps each linear memory: a memory that starts larger fails to instantiate with
 * [TrapKind.ResourceLimit], and `memory.grow` past it returns -1. A cap below one page still lets
 * a one-page memory exist with only that many bytes, as wasm3 does for small devices; accesses
 * past them trap.
 *
 * [maxTableElements] caps the elements of all tables in the store together, since a module may
 * declare many tables: a table that starts past it fails to instantiate with
 * [TrapKind.ResourceLimit], and `table.grow` past it returns -1. Elements stay counted as long as the
 * store lives.
 *
 * [gas] turns on metering with that much gas: every Wasm instruction costs one.
 * [interruptible] enables cross-thread [Store.interrupt] requests independently of gas.
 */
public class StoreLimits(
    public val maxMemoryBytes: Long? = null,
    public val gas: Long? = null,
    public val interruptible: Boolean = false,
    public val maxTableElements: Long? = null,
) {
    init {
        require(maxMemoryBytes == null || maxMemoryBytes >= 0) { "maxMemoryBytes must be zero or more" }
        require(gas == null || gas >= 0) { "gas must be zero or more" }
        require(maxTableElements == null || maxTableElements >= 0) { "maxTableElements must be zero or more" }
    }
}
