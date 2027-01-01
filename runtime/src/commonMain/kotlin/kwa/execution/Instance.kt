package kwa.execution

import kwa.module.ConstExpression
import kwa.module.DataMode
import kwa.module.ElementMode
import kwa.module.ExternalKind
import kwa.module.FunctionBody
import kwa.module.FunctionType
import kwa.module.ImportDescriptor
import kwa.module.Instruction
import kwa.module.Limits
import kwa.module.Module

/** Finds the extern a module imports as [module].[name], or returns null when there is none. */
public fun interface ImportResolver {
    public fun resolve(
        module: String,
        name: String,
    ): Extern?

    public companion object {
        /** Resolves nothing: for modules without imports. */
        public val NONE: ImportResolver = ImportResolver { _, _ -> null }
    }
}

/** A function defined by a module, bound to the instance it belongs to. */
internal class WasmFunction(
    type: FunctionType,
    val instance: ModuleInstance,
    val body: FunctionBody,
) : FunctionInstance(type) {
    private var compiled: CompiledFunction? = null

    /**
     * Compiled on the first call, so that instantiating a large module stays cheap. A plain field
     * rather than `lazy`: it is read on every call, and the store is single-threaded anyway.
     */
    val code: CompiledFunction
        get() = compiled ?: compile().also { compiled = it }

    private fun compile(): CompiledFunction {
        val store = instance.store
        return compileFunction(instance.module, type, body, store.metered, store.limits.interruptible)
    }

    /** The function's native code, when the instance was made from an AOT artifact that covers it. */
    var native: NativeFunction? = null
}

/**
 * An instantiated module: the module plus the function, table, memory, global and tag instances its
 * index spaces resolve to.
 */
public class ModuleInstance internal constructor(
    public val store: Store,
    public val module: Module,
) {
    internal val functions = ArrayList<FunctionInstance>()
    internal val tables = ArrayList<TableInstance>()
    internal val memories = ArrayList<MemoryInstance>()
    internal val globals = ArrayList<GlobalInstance>()
    internal val tags = ArrayList<TagInstance>()

    /** The items of each element segment; null once the segment is dropped. */
    internal lateinit var elements: Array<LongArray?>

    /** The bytes of each data segment; null once the segment is dropped. */
    internal lateinit var data: Array<ByteArray?>

    private val exportMap = LinkedHashMap<String, Extern>()

    public val exports: Map<String, Extern> get() = exportMap

    public fun export(name: String): Extern? = exportMap[name]

    /** Calls the exported function [name]. See [Store.invoke]. */
    public fun invoke(
        name: String,
        arguments: List<Value> = emptyList(),
    ): List<Value> {
        val function =
            exportMap[name] as? FunctionInstance
                ?: throw IllegalArgumentException("no exported function ${'"'}$name${'"'}")
        return store.invoke(function, arguments)
    }

    internal fun addExports() {
        for (export in module.exports) {
            val index = export.index.toInt()
            exportMap[export.name] =
                when (export.kind) {
                    ExternalKind.Function -> functions[index]
                    ExternalKind.Table -> tables[index]
                    ExternalKind.Memory -> memories[index]
                    ExternalKind.Global -> globals[index]
                    ExternalKind.Tag -> tags[index]
                }
        }
    }
}

/**
 * Instantiates a validated [module] in this store, in the order of the specification: resolve
 * and check the imports, allocate the functions, globals, tables, memories and tags, apply the active
 * element segments, then the active data segments, then run the start function.
 *
 * Throws [LinkException] if an import is missing or has the wrong type, and [Trap] if a segment
 * does not fit or the start function traps ([GuestException] if that throws). As in the
 * specification, what was written before the failure stays written, including into imported tables
 * and memories.
 *
 * The module must have passed [kwa.validation.validateModule]; an invalid one has undefined results.
 *
 * With [precompiled] (loaded by [kwa.execution.aot.loadArtifact] from an artifact of this very
 * [module]) the functions it covers run as native code; the others run in the interpreter.
 * Native code neither meters gas nor checks for interruption, so a store with [StoreLimits.gas]
 * or [StoreLimits.interruptible] refuses [precompiled]. The caps of
 * [StoreLimits.maxMemoryBytes] and [StoreLimits.maxTableElements] apply, as `memory.grow` and
 * `table.grow` go through the store.
 */
public fun Store.instantiate(
    module: Module,
    imports: ImportResolver = ImportResolver.NONE,
    precompiled: PrecompiledCode? = null,
): ModuleInstance {
    require(precompiled == null || precompiled.module === module) { "the precompiled code belongs to another module" }
    require(precompiled == null || !metered) { "native code does not meter gas; a store with gas runs modules in the interpreter" }
    require(precompiled == null || !limits.interruptible) {
        "native code has no interrupt checkpoints; an interruptible store runs modules in the interpreter"
    }
    val instance = ModuleInstance(this, module)
    link(instance, imports)
    for ((index, typeIndex) in module.functions.withIndex()) {
        instance.functions += register(WasmFunction(module.types[typeIndex.toInt()], instance, module.code[index]))
    }
    for (global in module.globals) {
        instance.globals += GlobalInstance(this, global.type, evaluate(instance, global.init), evaluateHigh(instance, global.init))
    }
    for (type in module.tables) {
        val table = TableInstance(this, type)
        table.allocate(type.limits.min.toLong(), NULL_REFERENCE)
        instance.tables += table
    }
    for (type in module.memories) instance.memories += MemoryInstance(this, type.limits)
    for (tag in module.tags) instance.tags += TagInstance(this, module.types[tag.typeIndex.toInt()])
    precompiled?.bind(instance)?.forEach { (index, native) -> (instance.functions[index] as WasmFunction).native = native }
    instance.addExports()

    instance.elements =
        Array(module.elements.size) { index ->
            LongArray(module.elements[index].init.size) {
                evaluate(instance, module.elements[index].init[it])
            }
        }
    instance.data = Array(module.data.size) { module.data[it].bytes }

    for ((index, segment) in module.elements.withIndex()) {
        when (val mode = segment.mode) {
            is ElementMode.Active -> {
                val items = instance.elements[index]!!
                initTable(
                    instance.tables[mode.tableIndex.toInt()],
                    items,
                    evaluate(instance, mode.offset).toInt(),
                    0,
                    items.size,
                )
                instance.elements[index] = null
            }

            ElementMode.Declarative -> {
                instance.elements[index] = null
            }

            ElementMode.Passive -> {
                // Kept for table.init.
            }
        }
    }
    for ((index, segment) in module.data.withIndex()) {
        val mode = segment.mode
        if (mode is DataMode.Active) {
            val bytes = instance.data[index]!!
            initMemory(
                instance.memories[mode.memoryIndex.toInt()],
                bytes,
                evaluate(instance, mode.offset).toInt(),
                0,
                bytes.size,
            )
            instance.data[index] = null
        }
    }
    module.start?.let { call(instance.functions[it.toInt()], LongArray(0)) }
    return instance
}

private fun Store.link(
    instance: ModuleInstance,
    imports: ImportResolver,
) {
    for (import in instance.module.imports) {
        val where = "${import.module}.${import.name}"
        val extern =
            imports.resolve(import.module, import.name)
                ?: throw LinkException(LinkError.UnknownImport, where)

        fun incompatible(detail: String): Nothing =
            throw LinkException(LinkError.IncompatibleImportType, "$where: $detail")
        when (val descriptor = import.descriptor) {
            is ImportDescriptor.Function -> {
                val function = extern as? FunctionInstance ?: incompatible("expected a function")
                if (function.store !== this) incompatible("the function belongs to another store")
                val expected = instance.module.types[descriptor.typeIndex.toInt()]
                if (function.type !=
                    expected
                ) {
                    incompatible("expected ${describe(expected)}, got ${describe(function.type)}")
                }
                instance.functions += function
            }

            is ImportDescriptor.Table -> {
                val table = extern as? TableInstance ?: incompatible("expected a table")
                if (table.store !== this) incompatible("the table belongs to another store")
                if (table.elementType != descriptor.type.elementType ||
                    !matches(table.type.limits, descriptor.type.limits)
                ) {
                    incompatible("expected a table ${descriptor.type}, got ${table.type}")
                }
                instance.tables += table
            }

            is ImportDescriptor.Memory -> {
                val memory = extern as? MemoryInstance ?: incompatible("expected a memory")
                if (memory.store !== this) incompatible("the memory belongs to another store")
                if (!matches(memory.type.limits, descriptor.type.limits)) {
                    incompatible("expected a memory ${descriptor.type}, got ${memory.type}")
                }
                instance.memories += memory
            }

            is ImportDescriptor.Global -> {
                val global = extern as? GlobalInstance ?: incompatible("expected a global")
                if (global.store !== this) incompatible("the global belongs to another store")
                if (global.type !=
                    descriptor.type
                ) {
                    incompatible("expected a global ${descriptor.type}, got ${global.type}")
                }
                instance.globals += global
            }

            is ImportDescriptor.Tag -> {
                val tag = extern as? TagInstance ?: incompatible("expected a tag")
                if (tag.store !== this) incompatible("the tag belongs to another store")
                val expected = instance.module.types[descriptor.type.typeIndex.toInt()]
                if (tag.type != expected) {
                    incompatible("expected a tag ${describe(expected)}, got ${describe(tag.type)}")
                }
                instance.tags += tag
            }
        }
    }
}

/** Import matching of limits: the actual ones must lie within the expected ones. */
private fun matches(
    actual: Limits,
    expected: Limits,
): Boolean {
    if (actual.min < expected.min) return false
    val expectedMax = expected.max ?: return true
    val actualMax = actual.max ?: return false
    return actualMax <= expectedMax
}

private fun describe(type: FunctionType): String =
    "[${type.parameters.joinToString(" ") { it.text }}] -> [${type.results.joinToString(" ") { it.text }}]"

/** The slot value of a constant expression. Validation guarantees it is one constant instruction. */
private fun evaluate(
    instance: ModuleInstance,
    expression: ConstExpression,
): Long =
    when (val instruction = expression.instructions.single()) {
        is Instruction.I32Const -> instruction.value.toLong()
        is Instruction.I64Const -> instruction.value
        is Instruction.F32Const -> instruction.bits.toLong()
        is Instruction.F64Const -> instruction.bits
        is Instruction.V128Const -> instruction.low
        is Instruction.RefNull -> NULL_REFERENCE
        is Instruction.RefFunc -> instance.functions[instruction.function.toInt()].address.toLong()
        is Instruction.GlobalGet -> instance.globals[instruction.global.toInt()].slot
        else -> throw IllegalStateException("not a constant instruction: $instruction")
    }

/** The high half of a constant expression of type `v128`, and zero for any other. */
private fun evaluateHigh(
    instance: ModuleInstance,
    expression: ConstExpression,
): Long =
    when (val instruction = expression.instructions.single()) {
        is Instruction.V128Const -> instruction.high
        is Instruction.GlobalGet -> instance.globals[instruction.global.toInt()].high
        else -> 0L
    }

/** `table.init`: copies [count] items from [source] at [from] to [table] at [to], or traps without writing. */
internal fun initTable(
    table: TableInstance,
    source: LongArray,
    to: Int,
    from: Int,
    count: Int,
) {
    if (outOfRange(from, count, source.size) || outOfRange(to, count, table.elements.size)) {
        throw Trap(TrapKind.TableOutOfBounds)
    }
    source.copyInto(table.elements, to, from, from + count)
}

/** `memory.init`: copies [count] bytes from [source] at [from] to [memory] at [to], or traps without writing. */
internal fun initMemory(
    memory: MemoryInstance,
    source: ByteArray,
    to: Int,
    from: Int,
    count: Int,
) {
    if (outOfRange(from, count, source.size) || outOfRange(to, count, memory.bytes.size)) {
        throw Trap(TrapKind.MemoryOutOfBounds)
    }
    source.copyInto(memory.bytes, to, from, from + count)
}

/** Whether the range of [count] items at [start], both u32, reaches past [size]. */
internal fun outOfRange(
    start: Int,
    count: Int,
    size: Int,
): Boolean = start.toUnsignedLong() + count.toUnsignedLong() > size

internal fun Int.toUnsignedLong(): Long = toLong() and U32_MASK
