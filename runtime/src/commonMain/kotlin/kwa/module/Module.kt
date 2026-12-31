package kwa.module

public sealed interface ImportDescriptor {
    public data class Function(
        val typeIndex: UInt,
    ) : ImportDescriptor

    public data class Table(
        val type: TableType,
    ) : ImportDescriptor

    public data class Memory(
        val type: MemoryType,
    ) : ImportDescriptor

    public data class Global(
        val type: GlobalType,
    ) : ImportDescriptor

    public data class Tag(
        val type: TagType,
    ) : ImportDescriptor
}

public data class Import(
    val module: String,
    val name: String,
    val descriptor: ImportDescriptor,
)

/** [index] points into the index space of [kind]: imports first, then the module's own definitions. */
public data class Export(
    val name: String,
    val kind: ExternalKind,
    val index: UInt,
)

public data class Global(
    val type: GlobalType,
    val init: ConstExpression,
)

public sealed interface ElementMode {
    public data object Passive : ElementMode

    public data object Declarative : ElementMode

    public data class Active(
        val tableIndex: UInt,
        val offset: ConstExpression,
    ) : ElementMode
}

/** A list of references. The function-index forms of the binary format are stored as `ref.func` expressions. */
public data class ElementSegment(
    val type: ValueType,
    val mode: ElementMode,
    val init: List<ConstExpression>,
)

public sealed interface DataMode {
    public data object Passive : DataMode

    public data class Active(
        val memoryIndex: UInt,
        val offset: ConstExpression,
    ) : DataMode
}

public class DataSegment(
    public val mode: DataMode,
    public val bytes: ByteArray,
)

/** [count] consecutive locals of one type. */
public data class LocalGroup(
    val count: UInt,
    val type: ValueType,
)

/** A function body: its local declarations and its instructions, without the closing `end`. */
public class FunctionBody(
    public val locals: List<LocalGroup>,
    public val instructions: List<Instruction>,
)

public class CustomSection(
    public val name: String,
    public val bytes: ByteArray,
)

/**
 * A decoded module: the contents of its binary sections.
 * Decoding checks the shape of the binary only, so an index may point outside its index space
 * until the module has been validated.
 */
public class Module(
    public val types: List<FunctionType>,
    public val imports: List<Import>,
    /** The type index of each function the module defines; `code` holds the bodies in the same order. */
    public val functions: List<UInt>,
    public val tables: List<TableType>,
    public val memories: List<MemoryType>,
    public val globals: List<Global>,
    public val exports: List<Export>,
    public val start: UInt?,
    public val elements: List<ElementSegment>,
    public val dataCount: UInt?,
    public val code: List<FunctionBody>,
    public val data: List<DataSegment>,
    public val customSections: List<CustomSection>,
    /** The exception tags the module declares itself, in declaration order; [tagSpace] has the imported ones too. */
    public val tags: List<TagType> = emptyList(),
) {
    // An index space lists the imports of a kind first, then the module's own definitions.

    /** The type index of every function in the function index space. */
    public val functionSpace: List<UInt> by lazy {
        imports.mapNotNull { (it.descriptor as? ImportDescriptor.Function)?.typeIndex } + functions
    }

    public val tableSpace: List<TableType> by lazy {
        imports.mapNotNull { (it.descriptor as? ImportDescriptor.Table)?.type } + tables
    }

    public val memorySpace: List<MemoryType> by lazy {
        imports.mapNotNull { (it.descriptor as? ImportDescriptor.Memory)?.type } + memories
    }

    public val globalSpace: List<GlobalType> by lazy { importedGlobals + globals.map { it.type } }

    /** The globals the module imports: the first entries of [globalSpace]. */
    public val importedGlobals: List<GlobalType> by lazy {
        imports.mapNotNull { (it.descriptor as? ImportDescriptor.Global)?.type }
    }

    public val tagSpace: List<TagType> by lazy {
        imports.mapNotNull { (it.descriptor as? ImportDescriptor.Tag)?.type } + tags
    }

    /** The type of the function at [index] in the function index space, or null if there is none. */
    public fun functionType(index: UInt): FunctionType? = functionSpace.at(index)?.let { types.at(it) }

    public fun tableType(index: UInt): TableType? = tableSpace.at(index)

    public fun memoryType(index: UInt): MemoryType? = memorySpace.at(index)

    public fun globalType(index: UInt): GlobalType? = globalSpace.at(index)

    /** The function type of the tag at [index]: its parameters are what an exception with the tag carries. */
    public fun tagType(index: UInt): FunctionType? = tagSpace.at(index)?.let { types.at(it.typeIndex) }
}

/** The element at a u32 [index], or null when it is out of range. A u32 does not fit in Int. */
public fun <T> List<T>.at(index: UInt): T? = if (index.toLong() < size) this[index.toInt()] else null
