package kwa.module

/** A WebAssembly value type. [text] is its name in the text format. */
public enum class ValueType(
    public val text: String,
) {
    I32("i32"),
    I64("i64"),
    F32("f32"),
    F64("f64"),
    V128("v128"),
    FuncRef("funcref"),
    ExternRef("externref"),

    /** A reference to a caught exception, or null (exception handling). */
    ExnRef("exnref"),
    ;

    public val isReference: Boolean get() = this == FuncRef || this == ExternRef || this == ExnRef
}

public data class FunctionType(
    val parameters: List<ValueType>,
    val results: List<ValueType>,
)

/**
 * A declared exception tag's type use. During validation [typeIndex] must name a function type
 * with no results; that function's parameters describe the exception payload.
 */
public data class TagType(
    val typeIndex: UInt,
)

/** Size bounds of a table (in elements) or a memory (in 64 KiB pages). */
public data class Limits(
    val min: UInt,
    val max: UInt?,
)

public data class TableType(
    val elementType: ValueType,
    val limits: Limits,
)

public data class MemoryType(
    val limits: Limits,
)

public data class GlobalType(
    val valueType: ValueType,
    val mutable: Boolean,
)

/** The five kinds of definition a module can import or export. [text] is the text-format keyword. */
public enum class ExternalKind(
    public val text: String,
) {
    Function("func"),
    Table("table"),
    Memory("memory"),
    Global("global"),
    Tag("tag"),
}
