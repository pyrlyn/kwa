package kwa.binary

// Named constants of the WebAssembly 2.0 binary format
// (https://www.w3.org/TR/wasm-core-2/#binary-format).

/** `\0asm`. */
internal val MAGIC: ByteArray = byteArrayOf(0x00, 0x61, 0x73, 0x6D)
internal const val VERSION: UInt = 1u

/**
 * Section ids. The entries are declared in the order the sections must appear in a module, which
 * differs from the id order: the data count section (id 12) sits between element and code. The
 * decoder compares ordinals to enforce that order, so do not reorder the entries.
 */
internal enum class SectionId(
    val id: Int,
) {
    Custom(0),
    Type(1),
    Import(2),
    Function(3),
    Table(4),
    Memory(5),
    Global(6),
    Export(7),
    Start(8),
    Element(9),
    DataCount(12),
    Code(10),
    Data(11),
    ;

    companion object {
        fun fromId(id: Int): SectionId? = entries.firstOrNull { it.id == id }
    }
}

internal const val TYPE_I32 = 0x7F
internal const val TYPE_I64 = 0x7E
internal const val TYPE_F32 = 0x7D
internal const val TYPE_F64 = 0x7C
internal const val TYPE_V128 = 0x7B
internal const val TYPE_FUNCREF = 0x70
internal const val TYPE_EXTERNREF = 0x6F
internal const val TYPE_FORM_FUNCTION = 0x60

internal const val LIMITS_MIN_ONLY = 0x00
internal const val LIMITS_MIN_AND_MAX = 0x01

internal const val GLOBAL_IMMUTABLE = 0x00
internal const val GLOBAL_MUTABLE = 0x01

internal const val KIND_FUNCTION = 0x00
internal const val KIND_TABLE = 0x01
internal const val KIND_MEMORY = 0x02
internal const val KIND_GLOBAL = 0x03

internal const val OP_END = 0x0B
internal const val OP_GLOBAL_GET = 0x23
internal const val OP_I32_CONST = 0x41
internal const val OP_I64_CONST = 0x42
internal const val OP_F32_CONST = 0x43
internal const val OP_F64_CONST = 0x44
internal const val OP_REF_NULL = 0xD0
internal const val OP_REF_FUNC = 0xD2

// An element segment's flags field is a bit set; the meaning of the second bit depends on the first.
internal const val ELEMENT_FLAG_NOT_ACTIVE = 0x01
internal const val ELEMENT_FLAG_EXPLICIT_TABLE_OR_DECLARATIVE = 0x02
internal const val ELEMENT_FLAG_EXPRESSIONS = 0x04
internal const val ELEMENT_FLAGS_MAX = 0x07
internal const val ELEMENT_KIND_FUNCREF = 0x00

internal const val DATA_ACTIVE = 0x00
internal const val DATA_PASSIVE = 0x01
internal const val DATA_ACTIVE_EXPLICIT_MEMORY = 0x02

/** Memory or table 0, the target of the segment forms that do not name one. */
internal const val DEFAULT_INDEX: UInt = 0u
