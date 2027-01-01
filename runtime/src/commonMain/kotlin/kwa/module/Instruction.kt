package kwa.module

/** What a `block`, `loop` or `if` takes from the stack and leaves on it. */
public sealed interface BlockType {
    /** No parameters and no results. */
    public data object Empty : BlockType

    /** No parameters and one result. */
    public data class Value(
        val type: ValueType,
    ) : BlockType

    /** The parameters and results of the function type at [typeIndex]. */
    public data class Function(
        val typeIndex: UInt,
    ) : BlockType
}

/**
 * One clause of a `try_table`: `catch` and `catch_ref` with the tag at index [tag], `catch_all` and
 * `catch_all_ref` with null. A match branches to [label] with the exception's values, if it names a
 * tag, and then the exception itself, if [withReference].
 */
public data class CatchClause(
    val tag: UInt?,
    val withReference: Boolean,
    val label: UInt,
)

/**
 * One instruction of a function body or a constant expression, in the order of the binary format.
 *
 * The sequence is flat: `block`, `loop` and `if` are followed by their content and closed by a
 * matching [End], with an optional [Else] in between. The `end` that closes the whole expression is
 * not stored. Index operands are not resolved; validation checks them.
 */
public sealed interface Instruction {
    public data object Unreachable : Instruction

    public data object Nop : Instruction

    public data class Block(
        val type: BlockType,
    ) : Instruction

    public data class Loop(
        val type: BlockType,
    ) : Instruction

    public data class If(
        val type: BlockType,
    ) : Instruction

    /**
     * A block whose exceptions go to [catches], the first clause that matches winning. The labels of
     * the clauses count from outside the block: 0 is the block around the `try_table`.
     */
    public data class TryTable(
        val type: BlockType,
        val catches: List<CatchClause>,
    ) : Instruction

    /** Throws an exception with the tag at index [tag]; the operands are what the tag's type takes. */
    public data class Throw(
        val tag: UInt,
    ) : Instruction

    /** Throws the exception of an `exnref` again. */
    public data object ThrowRef : Instruction

    public data object Else : Instruction

    public data object End : Instruction

    /** [label] counts enclosing blocks outwards; 0 is the innermost. */
    public data class Br(
        val label: UInt,
    ) : Instruction

    public data class BrIf(
        val label: UInt,
    ) : Instruction

    public data class BrTable(
        val labels: List<UInt>,
        val default: UInt,
    ) : Instruction

    public data object Return : Instruction

    public data class Call(
        val function: UInt,
    ) : Instruction

    public data class CallIndirect(
        val type: UInt,
        val table: UInt,
    ) : Instruction

    /** `return_call`: calls [function] in place of the running function. */
    public data class ReturnCall(
        val function: UInt,
    ) : Instruction

    /** `return_call_indirect`: calls through a table in place of the running function. */
    public data class ReturnCallIndirect(
        val type: UInt,
        val table: UInt,
    ) : Instruction

    public data class RefNull(
        val type: ValueType,
    ) : Instruction

    public data object RefIsNull : Instruction

    public data class RefFunc(
        val function: UInt,
    ) : Instruction

    public data object Drop : Instruction

    /** `select` without a type annotation; its operands must be numeric or vector values. */
    public data object Select : Instruction

    /** `select` annotated with the type of its operands. */
    public data class SelectTyped(
        val types: List<ValueType>,
    ) : Instruction

    public data class LocalGet(
        val local: UInt,
    ) : Instruction

    public data class LocalSet(
        val local: UInt,
    ) : Instruction

    public data class LocalTee(
        val local: UInt,
    ) : Instruction

    public data class GlobalGet(
        val global: UInt,
    ) : Instruction

    public data class GlobalSet(
        val global: UInt,
    ) : Instruction

    public data class TableGet(
        val table: UInt,
    ) : Instruction

    public data class TableSet(
        val table: UInt,
    ) : Instruction

    public data class TableInit(
        val element: UInt,
        val table: UInt,
    ) : Instruction

    public data class ElemDrop(
        val element: UInt,
    ) : Instruction

    public data class TableCopy(
        val destination: UInt,
        val source: UInt,
    ) : Instruction

    public data class TableGrow(
        val table: UInt,
    ) : Instruction

    public data class TableSize(
        val table: UInt,
    ) : Instruction

    public data class TableFill(
        val table: UInt,
    ) : Instruction

    /** [align] is the base-2 logarithm of the alignment hint; [offset] is added to the address operand. */
    public data class Load(
        val op: LoadOp,
        val align: UInt,
        val offset: UInt,
    ) : Instruction

    public data class Store(
        val op: StoreOp,
        val align: UInt,
        val offset: UInt,
    ) : Instruction

    public data object MemorySize : Instruction

    public data object MemoryGrow : Instruction

    public data class MemoryInit(
        val data: UInt,
    ) : Instruction

    public data class DataDrop(
        val data: UInt,
    ) : Instruction

    public data object MemoryCopy : Instruction

    public data object MemoryFill : Instruction

    public data class I32Const(
        val value: Int,
    ) : Instruction

    public data class I64Const(
        val value: Long,
    ) : Instruction

    /** The raw bits of the constant, so that NaN payloads survive. */
    public data class F32Const(
        val bits: Int,
    ) : Instruction

    public data class F64Const(
        val bits: Long,
    ) : Instruction

    /** A test, comparison, arithmetic or conversion operator: it only pops operands and pushes one result. */
    public data class Numeric(
        val op: NumericOp,
    ) : Instruction

    /** A `v128` constant as its two 64-bit halves; lane 0 is in the low bits of [low]. */
    public data class V128Const(
        val low: Long,
        val high: Long,
    ) : Instruction

    /** A vector operator without immediates. */
    public data class Vector(
        val op: VectorOp,
    ) : Instruction

    /** `i8x16.shuffle`: sixteen lane indices, one in each byte, lane 0 in the low byte of [low]. */
    public data class Shuffle(
        val low: Long,
        val high: Long,
    ) : Instruction

    public data class Lane(
        val op: LaneOp,
        val lane: Int,
    ) : Instruction

    public data class VectorLoad(
        val op: VectorLoadOp,
        val align: UInt,
        val offset: UInt,
    ) : Instruction

    public data class VectorStore(
        val align: UInt,
        val offset: UInt,
    ) : Instruction

    public data class LaneAccess(
        val op: LaneAccessOp,
        val align: UInt,
        val offset: UInt,
        val lane: Int,
    ) : Instruction
}

/** A constant expression: the initializer of a global, or the offset or an item of a segment. */
public data class ConstExpression(
    val instructions: List<Instruction>,
)
