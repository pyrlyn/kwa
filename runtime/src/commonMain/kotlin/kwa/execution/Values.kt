package kwa.execution

import kwa.module.ValueType

/**
 * A value that crosses the boundary between the host and a guest: an argument or a result of a
 * call, or the content of a global. Inside the engine values are untyped 64-bit slots; this is
 * the typed form the host sees.
 */
public sealed interface Value {
    public val type: ValueType

    public data class I32(
        val value: Int,
    ) : Value {
        override val type: ValueType get() = ValueType.I32
    }

    public data class I64(
        val value: Long,
    ) : Value {
        override val type: ValueType get() = ValueType.I64
    }

    /** The raw bits of the number, so that NaN payloads survive the trip. */
    public data class F32(
        val bits: Int,
    ) : Value {
        override val type: ValueType get() = ValueType.F32

        public val value: Float get() = Float.fromBits(bits)
    }

    public data class F64(
        val bits: Long,
    ) : Value {
        override val type: ValueType get() = ValueType.F64

        public val value: Double get() = Double.fromBits(bits)
    }

    /** A 128-bit vector as its two 64-bit halves; lane 0 is in the low bits of [low]. */
    public data class V128(
        val low: Long,
        val high: Long,
    ) : Value {
        override val type: ValueType get() = ValueType.V128
    }

    /** A function reference; null is `ref.null func`. */
    public data class FuncRef(
        val function: FunctionInstance?,
    ) : Value {
        override val type: ValueType get() = ValueType.FuncRef
    }

    /** An opaque host reference; null is `ref.null extern`. */
    public data class ExternRef(
        val reference: Any?,
    ) : Value {
        override val type: ValueType get() = ValueType.ExternRef
    }

    /** A reference to an exception of a guest; null is `ref.null exn`. */
    public data class ExnRef(
        val exception: ExceptionInstance?,
    ) : Value {
        override val type: ValueType get() = ValueType.ExnRef
    }

    public companion object {
        public fun f32(value: Float): F32 = F32(value.toRawBits())

        public fun f64(value: Double): F64 = F64(value.toRawBits())

        /** The zero of [type]: what a local or a table slot holds before anything is written to it. */
        public fun default(type: ValueType): Value =
            when (type) {
                ValueType.I32 -> I32(0)
                ValueType.I64 -> I64(0)
                ValueType.F32 -> F32(0)
                ValueType.F64 -> F64(0)
                ValueType.FuncRef -> FuncRef(null)
                ValueType.ExternRef -> ExternRef(null)
                ValueType.ExnRef -> ExnRef(null)
                ValueType.V128 -> V128(0, 0)
            }
    }
}

/**
 * Why execution stopped. [message] is the wording of the specification's test suite, so that a
 * runner can compare it with `assert_trap`.
 */
public enum class TrapKind(
    public val message: String,
) {
    Unreachable("unreachable"),
    IntegerDivideByZero("integer divide by zero"),
    IntegerOverflow("integer overflow"),
    InvalidConversionToInteger("invalid conversion to integer"),
    MemoryOutOfBounds("out of bounds memory access"),
    TableOutOfBounds("out of bounds table access"),

    /** `call_indirect` with an index past the end of the table. */
    UndefinedElement("undefined element"),

    /** `call_indirect` on a null table slot. */
    UninitializedElement("uninitialized element"),
    IndirectCallTypeMismatch("indirect call type mismatch"),

    /** Too many nested calls, or a frame that does not fit on the value stack. */
    CallStackExhausted("call stack exhausted"),

    /** A memory or a table larger than this implementation can allocate. */
    ResourceLimit("resource limit exceeded"),

    /** The store's gas ran out ([StoreLimits.gas]). */
    OutOfGas("out of gas"),

    /** A host function threw something other than a [Trap], a [HostExit] or a [GuestException]. */
    HostFunction("host function failed"),

    // Append new kinds: the AOT artifact ABI encodes the existing ordinals.
    /** The host requested cancellation at an interpreter checkpoint. */
    Interrupted("interrupted"),

    /** `throw_ref` on a null `exnref`. */
    NullExceptionReference("null exception reference"),
}

/**
 * A trap: execution of the guest stopped and cannot continue. The guest frames are gone; the
 * store and the instances stay usable, with whatever the guest wrote before the trap.
 */
public class Trap(
    public val kind: TrapKind,
    detail: String? = null,
    cause: Throwable? = null,
) : Exception(if (detail == null) kind.message else "${kind.message}: $detail", cause)

/**
 * Thrown by a host function to end the guest on purpose rather than with a trap, as WASI
 * `proc_exit` does. The engine drops every guest frame and rethrows it, unchanged, to the caller
 * of [Store.invoke]. A guest cannot catch it. Except for [GuestException], any other exception from
 * a host function becomes a [Trap].
 */
public open class HostExit(
    message: String,
) : Exception(message)

/** Why a module could not be linked against its imports. The messages are the test suite's. */
public enum class LinkError(
    public val message: String,
) {
    UnknownImport("unknown import"),
    IncompatibleImportType("incompatible import type"),
}

public class LinkException(
    public val error: LinkError,
    detail: String,
) : Exception("${error.message}: $detail")
