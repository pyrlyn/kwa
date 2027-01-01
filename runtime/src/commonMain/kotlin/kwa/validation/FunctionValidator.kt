package kwa.validation

import kwa.module.BlockType
import kwa.module.CatchClause
import kwa.module.ElementSegment
import kwa.module.FunctionBody
import kwa.module.FunctionType
import kwa.module.Instruction
import kwa.module.LocalGroup
import kwa.module.Module
import kwa.module.TableType
import kwa.module.V128_BYTES
import kwa.module.ValueType
import kwa.module.at

/**
 * No real function keeps this many operands; the limit keeps a few bytes of calls to a function
 * with many results from growing the stack without bound.
 */
internal const val MAX_OPERAND_STACK_HEIGHT = 1 shl 20

/** The memory the memory instructions work on; the format has no way to name another one yet. */
private const val MEMORY_INDEX: UInt = 0u

private const val ADDRESS_OPERANDS_OF_BULK_INSTRUCTION = 3

private const val BYTE_MASK = 0xFF

private val NO_TYPES: List<ValueType> = emptyList()
private val EMPTY_BLOCK = FunctionType(NO_TYPES, NO_TYPES)
private val SINGLE_RESULT_BLOCKS: List<FunctionType> = ValueType.entries.map { FunctionType(NO_TYPES, listOf(it)) }

private enum class FrameKind { Function, Block, Loop, If, Else, TryTable }

/** An open block: its type, and where on the operand stack its operands begin. */
private class Frame(
    val kind: FrameKind,
    val type: FunctionType,
    val height: Int,
) {
    /** Set once the rest of the block cannot be reached; its operand stack then yields anything. */
    var unreachable = false

    /** What a branch to this block must supply: a loop restarts, any other block is left. */
    val labelTypes: List<ValueType> get() = if (kind == FrameKind.Loop) type.parameters else type.results
}

/** The locals of a function: its parameters, then the declared groups. */
private class Locals(
    private val parameters: List<ValueType>,
    private val groups: List<LocalGroup>,
) {
    // A group may declare billions of locals in a few bytes, so the groups are searched, never expanded.
    private val ends = LongArray(groups.size)

    init {
        var end = 0L
        groups.forEachIndexed { index, group ->
            end += group.count.toLong()
            ends[index] = end
        }
    }

    fun typeOf(index: UInt): ValueType? {
        val position = index.toLong()
        if (position < parameters.size) return parameters[position.toInt()]
        val declared = position - parameters.size
        // The first group that ends after the local.
        var low = 0
        var high = ends.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (ends[middle] > declared) high = middle else low = middle + 1
        }
        return if (low < groups.size) groups[low].type else null
    }
}

/**
 * Type-checks function bodies with the algorithm of the specification's appendix: one pass over
 * the instructions with a stack of operand types and a stack of open blocks. A null operand type
 * is the unknown type of unreachable code, which matches every expectation.
 */
internal class FunctionValidator(
    private val module: Module,
    private val declaredFunctions: Set<UInt>,
) {
    private val values = ArrayList<ValueType?>()
    private val frames = ArrayList<Frame>()
    private var locals = Locals(NO_TYPES, emptyList())
    private var results: List<ValueType> = NO_TYPES
    private var function = 0
    private var position = 0

    fun validate(
        function: Int,
        type: FunctionType,
        body: FunctionBody,
    ) {
        this.function = function
        values.clear()
        frames.clear()
        locals = Locals(type.parameters, body.locals)
        results = type.results
        frames += Frame(FrameKind.Function, FunctionType(NO_TYPES, type.results), height = 0)
        body.instructions.forEachIndexed { index, instruction ->
            position = index
            check(instruction)
        }
        // The `end` that closes the body is not stored; it closes the function's own frame.
        position = body.instructions.size
        if (frames.size != 1) fail(ValidationError.InvalidStructure, "${frames.size - 1} blocks are not closed")
        popFrame()
    }

    private fun fail(
        error: ValidationError,
        detail: String,
    ): Nothing = throw ModuleValidationException(error, "function $function, instruction $position: $detail")

    // The operand stack

    private fun push(type: ValueType?) {
        if (values.size >= MAX_OPERAND_STACK_HEIGHT) {
            fail(ValidationError.ImplementationLimit, "more than $MAX_OPERAND_STACK_HEIGHT operands on the stack")
        }
        values += type
    }

    private fun pushAll(types: List<ValueType>) = types.forEach { push(it) }

    private fun pop(): ValueType? {
        val frame = frames.last()
        if (values.size == frame.height) {
            if (frame.unreachable) return null
            fail(ValidationError.TypeMismatch, "type mismatch: an operand is missing")
        }
        return values.removeAt(values.lastIndex)
    }

    private fun pop(expected: ValueType): ValueType? {
        val frame = frames.last()
        if (values.size == frame.height) {
            if (frame.unreachable) return null
            fail(ValidationError.TypeMismatch, "type mismatch: expected ${expected.text}, but the operand is missing")
        }
        val actual = values.removeAt(values.lastIndex)
        if (actual != null && actual != expected) mismatch(expected, actual)
        return actual
    }

    private fun mismatch(
        expected: ValueType,
        actual: ValueType,
    ): Nothing = fail(ValidationError.TypeMismatch, "type mismatch: expected ${expected.text}, found ${actual.text}")

    private fun popAll(types: List<ValueType>) {
        for (index in types.indices.reversed()) pop(types[index])
    }

    private fun popI32s(count: Int) = repeat(count) { pop(ValueType.I32) }

    /** Checks that [types] are on top of the stack, and leaves them there. */
    private fun expectOnTop(types: List<ValueType>) {
        val frame = frames.last()
        types.forEachIndexed { index, expected ->
            val depth = values.size - types.size + index
            if (depth >= frame.height) {
                val actual = values[depth]
                if (actual != null && actual != expected) mismatch(expected, actual)
            } else if (!frame.unreachable) {
                fail(
                    ValidationError.TypeMismatch,
                    "type mismatch: expected ${expected.text}, but the operand is missing",
                )
            }
        }
    }

    /** The rest of the current block cannot be reached: forget its operands and stop counting them. */
    private fun markUnreachable() {
        val frame = frames.last()
        while (values.size > frame.height) values.removeAt(values.lastIndex)
        frame.unreachable = true
    }

    // Blocks

    private fun blockType(type: BlockType): FunctionType =
        when (type) {
            BlockType.Empty -> EMPTY_BLOCK
            is BlockType.Value -> SINGLE_RESULT_BLOCKS[type.type.ordinal]
            is BlockType.Function ->
                module.types.at(type.typeIndex) ?: fail(ValidationError.UnknownType, "unknown type ${type.typeIndex}")
        }

    private fun enter(
        kind: FrameKind,
        type: FunctionType,
    ) {
        popAll(type.parameters)
        pushFrame(kind, type)
    }

    private fun pushFrame(
        kind: FrameKind,
        type: FunctionType,
    ) {
        frames += Frame(kind, type, values.size)
        pushAll(type.parameters)
    }

    private fun popFrame(): Frame {
        val frame = frames.last()
        popAll(frame.type.results)
        if (values.size != frame.height) {
            val extra = values.size - frame.height
            fail(ValidationError.TypeMismatch, "type mismatch: $extra operands are left at the end of a block")
        }
        frames.removeAt(frames.lastIndex)
        return frame
    }

    private fun label(index: UInt): List<ValueType> {
        if (index.toLong() >= frames.size) fail(ValidationError.UnknownLabel, "unknown label $index")
        return frames[frames.lastIndex - index.toInt()].labelTypes
    }

    // Index spaces

    private fun table(index: UInt): TableType =
        module.tableType(index) ?: fail(ValidationError.UnknownTable, "unknown table $index")

    private fun requireMemory() {
        module.memoryType(MEMORY_INDEX) ?: fail(ValidationError.UnknownMemory, "unknown memory $MEMORY_INDEX")
    }

    private fun local(index: UInt): ValueType =
        locals.typeOf(index) ?: fail(ValidationError.UnknownLocal, "unknown local $index")

    private fun requireDataSegment(index: UInt) {
        if (index.toLong() >= module.data.size) fail(ValidationError.UnknownDataSegment, "unknown data segment $index")
    }

    private fun checkAlignment(
        align: UInt,
        bytes: Int,
    ) {
        // The alignment is stored as a power of two, and may not exceed the bytes the access covers.
        if (align >= UInt.SIZE_BITS.toUInt() || (1u shl align.toInt()) > bytes.toUInt()) {
            fail(
                ValidationError.AlignmentTooLarge,
                "alignment must not be larger than natural: 2^$align for $bytes bytes",
            )
        }
    }

    private fun checkLane(
        lane: Int,
        lanes: Int,
    ) {
        if (lane !in 0 until lanes) {
            fail(ValidationError.InvalidLaneIndex, "invalid lane index: $lane of $lanes lanes")
        }
    }

    private fun checkShuffle(indices: Long) {
        for (shift in 0 until Long.SIZE_BITS step Byte.SIZE_BITS) {
            checkLane((indices ushr shift).toInt() and BYTE_MASK, V128_BYTES * 2)
        }
    }

    // Instructions

    private fun check(instruction: Instruction) {
        when (instruction) {
            Instruction.Unreachable -> markUnreachable()
            Instruction.Nop -> Unit
            is Instruction.Block -> enter(FrameKind.Block, blockType(instruction.type))
            is Instruction.Loop -> enter(FrameKind.Loop, blockType(instruction.type))
            is Instruction.If -> {
                val type = blockType(instruction.type)
                pop(ValueType.I32)
                enter(FrameKind.If, type)
            }
            is Instruction.TryTable -> {
                val type = blockType(instruction.type)
                instruction.catches.forEach { checkCatch(it) }
                enter(FrameKind.TryTable, type)
            }
            is Instruction.Throw -> {
                popAll(tag(instruction.tag))
                markUnreachable()
            }
            Instruction.ThrowRef -> {
                pop(ValueType.ExnRef)
                markUnreachable()
            }
            Instruction.Else -> {
                if (frames.last().kind != FrameKind.If) fail(ValidationError.InvalidStructure, "else outside an if")
                pushFrame(FrameKind.Else, popFrame().type)
            }
            Instruction.End -> checkEnd()
            is Instruction.Br -> {
                popAll(label(instruction.label))
                markUnreachable()
            }
            is Instruction.BrIf -> {
                pop(ValueType.I32)
                // The operands stay for the code that follows when the branch is not taken.
                val types = label(instruction.label)
                popAll(types)
                pushAll(types)
            }
            is Instruction.BrTable -> checkBranchTable(instruction)
            Instruction.Return -> {
                popAll(results)
                markUnreachable()
            }
            is Instruction.Call -> {
                val type = callee(instruction.function)
                popAll(type.parameters)
                pushAll(type.results)
            }
            is Instruction.CallIndirect -> {
                val type = indirectCallee(instruction.type, instruction.table)
                popAll(type.parameters)
                pushAll(type.results)
            }
            is Instruction.ReturnCall -> checkTailCall(callee(instruction.function))
            is Instruction.ReturnCallIndirect -> checkTailCall(indirectCallee(instruction.type, instruction.table))
            is Instruction.RefNull -> {
                if (!instruction.type.isReference) {
                    fail(ValidationError.InvalidStructure, "${instruction.type.text} is not a reference type")
                }
                push(instruction.type)
            }
            Instruction.RefIsNull -> {
                val operand = pop()
                if (operand != null && !operand.isReference) {
                    fail(ValidationError.TypeMismatch, "type mismatch: expected a reference, found ${operand.text}")
                }
                push(ValueType.I32)
            }
            is Instruction.RefFunc -> {
                val index = instruction.function
                module.functionSpace.at(index) ?: fail(ValidationError.UnknownFunction, "unknown function $index")
                if (index !in declaredFunctions) {
                    fail(ValidationError.UndeclaredFunctionReference, "undeclared function reference $index")
                }
                push(ValueType.FuncRef)
            }
            Instruction.Drop -> pop()
            Instruction.Select -> checkSelect()
            is Instruction.SelectTyped -> {
                val type =
                    instruction.types.singleOrNull()
                        ?: fail(ValidationError.InvalidResultArity, "invalid result arity: ${instruction.types.size}")
                pop(ValueType.I32)
                pop(type)
                pop(type)
                push(type)
            }
            is Instruction.LocalGet -> push(local(instruction.local))
            is Instruction.LocalSet -> pop(local(instruction.local))
            is Instruction.LocalTee -> {
                val type = local(instruction.local)
                pop(type)
                push(type)
            }
            is Instruction.GlobalGet -> push(global(instruction.global).valueType)
            is Instruction.GlobalSet -> {
                val type = global(instruction.global)
                if (!type.mutable) fail(ValidationError.ImmutableGlobal, "global ${instruction.global} is immutable")
                pop(type.valueType)
            }
            is Instruction.Load -> {
                requireMemory()
                checkAlignment(instruction.align, instruction.op.bytes)
                pop(ValueType.I32)
                push(instruction.op.type)
            }
            is Instruction.Store -> {
                requireMemory()
                checkAlignment(instruction.align, instruction.op.bytes)
                pop(instruction.op.type)
                pop(ValueType.I32)
            }
            Instruction.MemorySize -> {
                requireMemory()
                push(ValueType.I32)
            }
            Instruction.MemoryGrow -> {
                requireMemory()
                pop(ValueType.I32)
                push(ValueType.I32)
            }
            is Instruction.MemoryInit -> {
                requireMemory()
                requireDataSegment(instruction.data)
                popI32s(ADDRESS_OPERANDS_OF_BULK_INSTRUCTION)
            }
            is Instruction.DataDrop -> requireDataSegment(instruction.data)
            Instruction.MemoryCopy, Instruction.MemoryFill -> {
                requireMemory()
                popI32s(ADDRESS_OPERANDS_OF_BULK_INSTRUCTION)
            }
            is Instruction.I32Const -> push(ValueType.I32)
            is Instruction.I64Const -> push(ValueType.I64)
            is Instruction.F32Const -> push(ValueType.F32)
            is Instruction.F64Const -> push(ValueType.F64)
            is Instruction.Numeric -> {
                val op = instruction.op
                repeat(op.operandCount) { pop(op.operand) }
                push(op.result)
            }
            is Instruction.V128Const -> push(ValueType.V128)
            is Instruction.Vector -> {
                popAll(instruction.op.shape.operands)
                push(instruction.op.shape.result)
            }
            is Instruction.Shuffle -> {
                checkShuffle(instruction.low)
                checkShuffle(instruction.high)
                repeat(2) { pop(ValueType.V128) }
                push(ValueType.V128)
            }
            is Instruction.Lane -> {
                val op = instruction.op
                checkLane(instruction.lane, op.lanes)
                if (op.replaces) pop(op.scalar)
                pop(ValueType.V128)
                push(if (op.replaces) ValueType.V128 else op.scalar)
            }
            is Instruction.VectorLoad -> {
                requireMemory()
                checkAlignment(instruction.align, instruction.op.bytes)
                pop(ValueType.I32)
                push(ValueType.V128)
            }
            is Instruction.VectorStore -> {
                requireMemory()
                checkAlignment(instruction.align, V128_BYTES)
                pop(ValueType.V128)
                pop(ValueType.I32)
            }
            is Instruction.LaneAccess -> {
                val op = instruction.op
                requireMemory()
                checkAlignment(instruction.align, op.bytes)
                checkLane(instruction.lane, op.lanes)
                pop(ValueType.V128)
                pop(ValueType.I32)
                if (!op.stores) push(ValueType.V128)
            }
            is Instruction.TableGet -> {
                val type = table(instruction.table).elementType
                pop(ValueType.I32)
                push(type)
            }
            is Instruction.TableSet -> {
                pop(table(instruction.table).elementType)
                pop(ValueType.I32)
            }
            is Instruction.TableSize -> {
                table(instruction.table)
                push(ValueType.I32)
            }
            is Instruction.TableGrow -> {
                val type = table(instruction.table).elementType
                pop(ValueType.I32)
                pop(type)
                push(ValueType.I32)
            }
            is Instruction.TableFill -> {
                val type = table(instruction.table).elementType
                pop(ValueType.I32)
                pop(type)
                pop(ValueType.I32)
            }
            is Instruction.TableCopy -> {
                val destination = table(instruction.destination).elementType
                val source = table(instruction.source).elementType
                if (destination != source) mismatch(destination, source)
                popI32s(ADDRESS_OPERANDS_OF_BULK_INSTRUCTION)
            }
            is Instruction.TableInit -> {
                val type = table(instruction.table).elementType
                val segment = elementSegment(instruction.element)
                if (segment.type != type) mismatch(type, segment.type)
                popI32s(ADDRESS_OPERANDS_OF_BULK_INSTRUCTION)
            }
            is Instruction.ElemDrop -> elementSegment(instruction.element)
        }
    }

    private fun elementSegment(index: UInt): ElementSegment =
        module.elements.at(index) ?: fail(ValidationError.UnknownElementSegment, "unknown elem segment $index")

    private fun global(index: UInt) = module.globalType(index) ?: fail(
        ValidationError.UnknownGlobal,
        "unknown global $index",
    )

    private fun checkEnd() {
        if (frames.size == 1) fail(ValidationError.InvalidStructure, "end without a block to close")
        val frame = popFrame()
        // Without an else, a false condition skips the block, so the operands must already be the results.
        if (frame.kind == FrameKind.If && frame.type.parameters != frame.type.results) {
            fail(ValidationError.TypeMismatch, "type mismatch: an if without else must leave what it takes")
        }
        pushAll(frame.type.results)
    }

    private fun checkBranchTable(instruction: Instruction.BrTable) {
        pop(ValueType.I32)
        val default = label(instruction.default)
        for (target in instruction.labels) {
            val types = label(target)
            if (types.size != default.size) {
                fail(
                    ValidationError.TypeMismatch,
                    "type mismatch: label $target takes ${types.size} operands, the default label ${default.size}",
                )
            }
            // The operands are not consumed here: the next target must find them too.
            expectOnTop(types)
        }
        popAll(default)
        markUnreachable()
    }

    private fun callee(index: UInt): FunctionType =
        module.functionType(index) ?: fail(ValidationError.UnknownFunction, "unknown function $index")

    /** The type of a call through [tableIndex]; pops the index into the table. */
    private fun indirectCallee(
        typeIndex: UInt,
        tableIndex: UInt,
    ): FunctionType {
        if (table(tableIndex).elementType != ValueType.FuncRef) {
            fail(ValidationError.TypeMismatch, "type mismatch: table $tableIndex does not hold functions")
        }
        val type = module.types.at(typeIndex) ?: fail(ValidationError.UnknownType, "unknown type $typeIndex")
        pop(ValueType.I32)
        return type
    }

    /** The callee returns to this function's caller, so it must return what this function does. */
    private fun checkTailCall(type: FunctionType) {
        if (type.results != results) {
            fail(ValidationError.TypeMismatch, "type mismatch: a tail call to a function with other results")
        }
        popAll(type.parameters)
        markUnreachable()
    }

    private fun tag(index: UInt): List<ValueType> =
        module.tagType(index)?.parameters ?: fail(ValidationError.UnknownTag, "unknown tag $index")

    /** Checks a clause before its `try_table` is entered: its label counts from outside the block. */
    private fun checkCatch(clause: CatchClause) {
        val values = clause.tag?.let { tag(it) } ?: NO_TYPES
        val supplied = if (clause.withReference) values + ValueType.ExnRef else values
        val taken = label(clause.label)
        if (taken != supplied) {
            fail(
                ValidationError.TypeMismatch,
                "type mismatch: a catch clause supplies [${supplied.joinToString(" ") { it.text }}], " +
                    "label ${clause.label} takes [${taken.joinToString(" ") { it.text }}]",
            )
        }
    }

    private fun checkSelect() {
        pop(ValueType.I32)
        val first = pop()
        val second = pop()
        // Without an annotation the operand type is read off the stack, which only numbers allow.
        for (operand in listOf(first, second)) {
            if (operand != null && operand.isReference) {
                fail(ValidationError.TypeMismatch, "type mismatch: select without a type cannot take ${operand.text}")
            }
        }
        if (first != null && second != null && first != second) mismatch(first, second)
        push(first ?: second)
    }
}
