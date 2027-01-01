package kwa.validation

/** Why a module was rejected. Each value names one rule of the specification's validation chapter. */
public enum class ValidationError {
    /** An operand, a result or a constant expression has another type than its context requires. */
    TypeMismatch,
    UnknownType,
    UnknownFunction,
    UnknownTable,
    UnknownMemory,
    UnknownGlobal,
    UnknownLocal,
    UnknownLabel,
    UnknownElementSegment,
    UnknownDataSegment,
    UnknownTag,

    /** A minimum above its maximum. */
    InvalidLimits,

    /** A memory of more than 65536 pages, which is 4 GiB. */
    MemoryTooLarge,
    MultipleMemories,

    /** `global.set` on a global that is not mutable. */
    ImmutableGlobal,

    /** An initializer or an offset uses an instruction or a global that is not constant. */
    ConstantExpressionRequired,

    /** `ref.func` names a function that no element segment, global or export of the module mentions. */
    UndeclaredFunctionReference,

    /** A load or store asks for an alignment above the width of its access. */
    AlignmentTooLarge,

    /** A vector instruction names a lane past the last one of its operand. */
    InvalidLaneIndex,
    DuplicateExportName,

    /** The start function takes parameters or returns results. */
    InvalidStartFunction,

    /** A `select` annotated with other than exactly one type. */
    InvalidResultArity,

    /**
     * The module breaks a rule the binary format already enforces, so it was not made by the
     * decoder: unbalanced blocks, a function without a body, a number where a reference type belongs.
     */
    InvalidStructure,

    /** The module is valid, but beyond a limit of this implementation. */
    ImplementationLimit,

    /** The function type used by an exception tag has results. */
    InvalidTagType,
}

/** A module that is well formed but not valid. The message says where the broken rule was found. */
public class ModuleValidationException(
    public val error: ValidationError,
    detail: String,
) : Exception(detail)
