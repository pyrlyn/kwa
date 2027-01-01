package kwa.binary

/** Why a binary was rejected. Each value names one rule of the binary format. */
public enum class DecodeError {
    /** The input, a section or a function body ended before the item being read was complete. */
    UnexpectedEnd,
    BadMagic,
    UnsupportedVersion,
    InvalidSectionId,

    /** A non-custom section appears twice or before a section that must precede it. */
    SectionOutOfOrder,

    /** A section's content is shorter than its declared size. */
    SectionSizeMismatch,

    /** A LEB128 integer uses more bytes than its type allows. */
    IntegerTooLong,

    /** A LEB128 integer sets bits beyond its type's width. */
    IntegerTooLarge,
    InvalidUtf8,
    InvalidTypeForm,
    InvalidValueType,
    InvalidReferenceType,
    InvalidLimits,
    InvalidMutability,
    InvalidExternalKind,
    InvalidElementKind,
    InvalidSegmentFlags,
    FunctionCodeCountMismatch,
    DataCountMismatch,
    TooManyLocals,

    /** A function body or a constant expression ends before the `end` that closes it. */
    MissingEnd,

    /** A function body has bytes left after the `end` that closes it. */
    FunctionSizeMismatch,

    /** An opcode this decoder does not know, including those of features it does not support yet. */
    InvalidOpcode,

    /** A block type that is neither empty, nor a value type, nor a type index. */
    InvalidBlockType,

    /** A byte the format reserves is not zero. */
    ZeroByteExpected,

    /** A load or store whose alignment, a power of two stored as its exponent, does not fit in 32 bits. */
    InvalidAlignment,

    /** An `else` outside an `if`, or a second `else` in one. */
    MisplacedElse,

    /** A function body names a data segment, but the module has no data count section. */
    DataCountRequired,

    /** A tag uses an attribute other than the defined exception attribute. */
    InvalidTagAttribute,

    /** A clause of a `try_table` is none of the four catch forms. */
    InvalidCatchClause,
}

/** A binary that is not a well-formed module. [offset] is the byte position of the offending item. */
public class ModuleDecodeException(
    public val error: DecodeError,
    public val offset: Int,
    detail: String,
) : Exception("$detail (at byte $offset)")
