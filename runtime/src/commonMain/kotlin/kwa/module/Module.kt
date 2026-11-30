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

/** An instruction allowed in a constant expression. Float constants keep their raw bits so NaN payloads survive. */
public sealed interface ConstInstruction {
    public data class I32Const(
        val value: Int,
    ) : ConstInstruction

    public data class I64Const(
        val value: Long,
    ) : ConstInstruction

    public data class F32Const(
        val bits: Int,
    ) : ConstInstruction

    public data class F64Const(
        val bits: Long,
    ) : ConstInstruction

    public data class GlobalGet(
        val index: UInt,
    ) : ConstInstruction

    public data class RefNull(
        val type: ValueType,
    ) : ConstInstruction

    public data class RefFunc(
        val index: UInt,
    ) : ConstInstruction
}

/** The initializer of a global, or the offset or an item of a segment. The closing `end` is not stored. */
public data class ConstExpression(
    val instructions: List<ConstInstruction>,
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

/** A function body. [code] is the undecoded instruction sequence, including the closing `end`. */
public class FunctionBody(
    public val locals: List<LocalGroup>,
    public val code: ByteArray,
)

public class CustomSection(
    public val name: String,
    public val bytes: ByteArray,
)

/**
 * A decoded module: the content of every section, in the order the binary format defines.
 * Decoding checks the shape of the binary only. Nothing here is validated yet, so an index may
 * point outside its index space.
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
) {
    private val importedFunctions by lazy {
        imports.mapNotNull { (it.descriptor as? ImportDescriptor.Function)?.typeIndex }
    }
    private val importedTables by lazy { imports.mapNotNull { (it.descriptor as? ImportDescriptor.Table)?.type } }
    private val importedMemories by lazy { imports.mapNotNull { (it.descriptor as? ImportDescriptor.Memory)?.type } }
    private val importedGlobals by lazy { imports.mapNotNull { (it.descriptor as? ImportDescriptor.Global)?.type } }
    private val definedGlobals by lazy { globals.map { it.type } }

    /** The type of the function at [index] in the function index space, or null if there is none. */
    public fun functionType(index: UInt): FunctionType? =
        lookup(index, importedFunctions, functions)?.let { types.at(it) }

    public fun tableType(index: UInt): TableType? = lookup(index, importedTables, tables)

    public fun memoryType(index: UInt): MemoryType? = lookup(index, importedMemories, memories)

    public fun globalType(index: UInt): GlobalType? = lookup(index, importedGlobals, definedGlobals)

    // An index space lists the imports of a kind first, then the module's own definitions.
    private fun <T> lookup(
        index: UInt,
        imported: List<T>,
        defined: List<T>,
    ): T? {
        // Long arithmetic: a u32 index does not fit in Int, and list sizes do not fit in UInt safely.
        val position = index.toLong()
        val definedPosition = position - imported.size
        return when {
            position < imported.size -> imported[position.toInt()]
            definedPosition < defined.size -> defined[definedPosition.toInt()]
            else -> null
        }
    }

    private fun <T> List<T>.at(index: UInt): T? = if (index.toLong() < size) this[index.toInt()] else null
}
