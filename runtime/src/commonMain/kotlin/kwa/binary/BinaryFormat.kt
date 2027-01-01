package kwa.binary

// Named constants of the WebAssembly 2.0 binary format
// (https://www.w3.org/TR/wasm-core-2/#binary-format).

/** `\0asm`. */
internal val MAGIC: ByteArray = byteArrayOf(0x00, 0x61, 0x73, 0x6D)
internal const val VERSION: UInt = 1u

/**
 * Section ids. The entries are declared in the order the sections must appear in a module, which
 * differs from the id order: tags (id 13) sit between memory and global, and data count (id 12)
 * sits between element and code. The decoder compares ordinals to enforce that order.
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
    Tag(13),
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
internal const val TYPE_EXNREF = 0x69
internal const val TYPE_FORM_FUNCTION = 0x60
internal const val TAG_ATTRIBUTE_EXCEPTION = 0x00

internal const val LIMITS_MIN_ONLY = 0x00
internal const val LIMITS_MIN_AND_MAX = 0x01

internal const val GLOBAL_IMMUTABLE = 0x00
internal const val GLOBAL_MUTABLE = 0x01

internal const val KIND_FUNCTION = 0x00
internal const val KIND_TABLE = 0x01
internal const val KIND_MEMORY = 0x02
internal const val KIND_GLOBAL = 0x03
internal const val KIND_TAG = 0x04

/** Stands in a block type for "no parameters and no results". */
internal const val BLOCK_TYPE_EMPTY = 0x40

// Opcodes of the instructions with their own decoding rule. The operators without one carry their
// opcode in the enums of kwa.module (NumericOp, LoadOp, StoreOp).
internal const val OP_UNREACHABLE = 0x00
internal const val OP_NOP = 0x01
internal const val OP_BLOCK = 0x02
internal const val OP_LOOP = 0x03
internal const val OP_IF = 0x04
internal const val OP_ELSE = 0x05
internal const val OP_THROW = 0x08
internal const val OP_THROW_REF = 0x0A
internal const val OP_END = 0x0B
internal const val OP_BR = 0x0C
internal const val OP_BR_IF = 0x0D
internal const val OP_BR_TABLE = 0x0E
internal const val OP_RETURN = 0x0F
internal const val OP_CALL = 0x10
internal const val OP_CALL_INDIRECT = 0x11
internal const val OP_RETURN_CALL = 0x12
internal const val OP_RETURN_CALL_INDIRECT = 0x13
internal const val OP_DROP = 0x1A
internal const val OP_SELECT = 0x1B
internal const val OP_SELECT_TYPED = 0x1C
internal const val OP_TRY_TABLE = 0x1F
internal const val OP_LOCAL_GET = 0x20
internal const val OP_LOCAL_SET = 0x21
internal const val OP_LOCAL_TEE = 0x22
internal const val OP_GLOBAL_GET = 0x23
internal const val OP_GLOBAL_SET = 0x24
internal const val OP_TABLE_GET = 0x25
internal const val OP_TABLE_SET = 0x26
internal const val OP_MEMORY_SIZE = 0x3F
internal const val OP_MEMORY_GROW = 0x40
internal const val OP_I32_CONST = 0x41
internal const val OP_I64_CONST = 0x42
internal const val OP_F32_CONST = 0x43
internal const val OP_F64_CONST = 0x44
internal const val OP_REF_NULL = 0xD0
internal const val OP_REF_IS_NULL = 0xD1
internal const val OP_REF_FUNC = 0xD2

// The first encoding of exception handling, which the specification replaced and KWA does not run
// (decision 0008). Named so that the decoder can say what it found.
internal const val OP_LEGACY_TRY = 0x06
internal const val OP_LEGACY_CATCH = 0x07
internal const val OP_LEGACY_RETHROW = 0x09
internal const val OP_LEGACY_DELEGATE = 0x18
internal const val OP_LEGACY_CATCH_ALL = 0x19

/** Introduces the instructions numbered by the u32 that follows it. */
internal const val OP_PREFIX_MISC = 0xFC

/** Introduces the vector instructions, which are not supported yet. */
internal const val OP_PREFIX_VECTOR = 0xFD

/** The vector instructions of a shape of their own; the others are in the operator enums. */
internal val VECTOR_STORE = 0x0Bu
internal val VECTOR_CONST = 0x0Cu
internal val VECTOR_SHUFFLE = 0x0Du

// Codes after OP_PREFIX_MISC. The codes below these are the saturating truncations of NumericOp.
internal const val MISC_MEMORY_INIT: UInt = 8u
internal const val MISC_DATA_DROP: UInt = 9u
internal const val MISC_MEMORY_COPY: UInt = 10u
internal const val MISC_MEMORY_FILL: UInt = 11u
internal const val MISC_TABLE_INIT: UInt = 12u
internal const val MISC_ELEM_DROP: UInt = 13u
internal const val MISC_TABLE_COPY: UInt = 14u
internal const val MISC_TABLE_GROW: UInt = 15u
internal const val MISC_TABLE_SIZE: UInt = 16u
internal const val MISC_TABLE_FILL: UInt = 17u

// The forms of a catch clause of `try_table`.
internal const val CATCH = 0x00
internal const val CATCH_REF = 0x01
internal const val CATCH_ALL = 0x02
internal const val CATCH_ALL_REF = 0x03

/** The byte the format reserves where a later version puts a memory index. */
internal const val RESERVED_ZERO = 0x00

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
