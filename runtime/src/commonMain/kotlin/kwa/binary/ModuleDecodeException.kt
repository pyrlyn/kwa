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

    /** A constant expression uses an instruction this decoder does not accept there. */
    UnsupportedConstInstruction,
    FunctionCodeCountMismatch,
    DataCountMismatch,
    TooManyLocals,

    /** A function body does not finish with `end`. */
    MissingEnd,
}

/** A binary that is not a well-formed module. [offset] is the byte position of the offending item. */
public class ModuleDecodeException(
    public val error: DecodeError,
    public val offset: Int,
    detail: String,
) : Exception("$detail (at byte $offset)")
