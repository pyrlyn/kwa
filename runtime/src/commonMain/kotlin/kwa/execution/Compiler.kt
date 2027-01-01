package kwa.execution

import kwa.module.BlockType
import kwa.module.CatchClause
import kwa.module.FunctionBody
import kwa.module.FunctionType
import kwa.module.Instruction
import kwa.module.LoadOp
import kwa.module.Module
import kwa.module.NumericOp
import kwa.module.StoreOp
import kwa.module.ValueType
import kwa.module.VectorOp

/**
 * The most constants of one function that live in registers of their own. They are copied into
 * every frame of the function on entry, so a function with thousands of distinct constants keeps
 * the rest in the pool and loads them with `const` when they are used.
 */
internal const val MAX_CONSTANT_REGISTERS = 64

/** One catch clause of a `try_table`, for the code positions from [from] up to but not including [to]. */
internal class ExceptionHandler(
    val from: Int,
    val to: Int,
    /** The index of the tag it catches, or null when it catches every exception. */
    val tag: Int?,
    /** Whether the exception itself follows its values. */
    val withReference: Boolean,
    /** The first of the consecutive registers that receive the values. */
    val destination: Int,
) {
    /** Where the code goes on. */
    var target = UNRESOLVED
}

/** A function body, ready for the interpreter. */
internal class CompiledFunction(
    val code: IntArray,
    /** Constants without a register, loaded by `const`. */
    val constants: LongArray,
    val parameterCount: Int,
    val resultCount: Int,
    /**
     * The registers after the parameters, as a frame starts: the declared locals (zero, or a null
     * reference) and then the constant registers.
     */
    val frameInit: LongArray,
    /** How many registers one frame of this function uses: locals, constants and operand slots. */
    val frameSize: Int,
    /** The catch clauses, inner blocks before the blocks around them: the first that matches is the one. */
    val handlers: Array<ExceptionHandler>,
    /** Whether a register of this function may hold a vector, so that its high halves matter. */
    val vectors: Boolean,
)

/** How many locals [body] declares: the sum of its groups, which a few bytes can put in the billions. */
internal fun declaredLocals(body: FunctionBody): Long = body.locals.sumOf { it.count.toLong() }

/** Whether a frame of a function of [type] with [body] can never fit the value stack. */
internal fun exceedsFrame(
    type: FunctionType,
    body: FunctionBody,
): Boolean = type.parameters.size + declaredLocals(body) > MAX_STACK_SLOTS

/**
 * Compiles one validated function body. A function whose parameters and locals alone do not fit
 * the value stack traps with [TrapKind.CallStackExhausted] here, before its locals are expanded.
 */
internal fun compileFunction(
    module: Module,
    type: FunctionType,
    body: FunctionBody,
    metered: Boolean = false,
    interruptible: Boolean = false,
): CompiledFunction {
    if (exceedsFrame(type, body)) throw Trap(TrapKind.CallStackExhausted, "the value stack is full")
    return FunctionCompiler(module, type, body, metered, interruptible).compile()
}

/** Shift amounts use only their low 5 bits for i32. */
private const val I32_SHIFT_MASK = 31

/** Shift amounts use only their low 6 bits for i64. */
private const val I64_SHIFT_MASK = 63

/** The binary operators whose operands can swap places. */
private val COMMUTATIVE =
    setOf(
        NumericOp.I32Add,
        NumericOp.I32Mul,
        NumericOp.I32And,
        NumericOp.I32Or,
        NumericOp.I32Xor,
        NumericOp.I64Add,
        NumericOp.I64Mul,
        NumericOp.I64And,
        NumericOp.I64Or,
        NumericOp.I64Xor,
    )

/** Whether a function of [type] with [body] can hold a `v128` value: everything one can come from. */
private fun handlesVectors(
    module: Module,
    type: FunctionType,
    body: FunctionBody,
): Boolean =
    type.hasVector() || body.locals.any { it.type == ValueType.V128 } ||
        body.instructions.any { instruction ->
            when (instruction) {
                is Instruction.V128Const, is Instruction.Vector, is Instruction.Shuffle, is Instruction.Lane,
                is Instruction.VectorLoad, is Instruction.VectorStore, is Instruction.LaneAccess,
                -> true
                is Instruction.GlobalGet -> module.globalType(instruction.global)!!.valueType == ValueType.V128
                is Instruction.Call -> module.functionType(instruction.function)!!.hasVector()
                is Instruction.CallIndirect -> module.types[instruction.type.toInt()].hasVector()
                is Instruction.TryTable -> instruction.catches.any { catchesVector(module, it) }
                // A throw or a tail call only takes vectors that come from one of the others.
                else -> false
            }
        }

/** Whether [clause] puts a vector of the exception into the frame that catches it. */
private fun catchesVector(
    module: Module,
    clause: CatchClause,
): Boolean = clause.tag?.let { module.tagType(it)!!.hasVector() } ?: false

private fun FunctionType.hasVector(): Boolean = ValueType.V128 in parameters || ValueType.V128 in results

private const val NONE = -1

/** A placeholder for a branch target that is patched when its label is reached. */
private const val UNRESOLVED = -1

private enum class FrameKind { FUNCTION, BLOCK, LOOP, IF, TRY }

/** One open block at compile time. */
private class ControlFrame(
    val kind: FrameKind,
    /** The operand height below the block's parameters. */
    val height: Int,
    val parameters: Int,
    val results: Int,
    /** For a loop: the code position its branches jump to. For a `try_table`: where its code starts. */
    val start: Int,
) {
    /** Code positions of branch targets to patch with the position after `end`. */
    val patches = ArrayList<Int>()

    /** The catch clauses that branch to this label, to patch the same way. */
    val catches = ArrayList<ExceptionHandler>()

    /** For a `try_table`: its clauses, each with the block its label names. */
    var clauses: List<Pair<CatchClause, ControlFrame>> = emptyList()

    /** For an `if`: the position of the target that skips to `else`, until it is patched. */
    var elsePatch = NONE

    /** How many values a branch to this label carries. */
    val branchArity: Int get() = if (kind == FrameKind.LOOP) parameters else results
}

/**
 * Translates the stack code of one function into register code in one pass.
 *
 * Every operand stack height `h` has a register of its own, `slot(h)`. At compile time the
 * compiler tracks, for each value on the stack, which register holds it: its own slot, or a local
 * or constant register when the value is still just `local.get` or a constant ("providers", as in
 * Wasmi). Instructions read their operands straight from those registers, so `local.get` and
 * constants emit no code, and an instruction followed by `local.set` writes the local directly.
 * At every point where control flow merges (block, loop and `if` entry, `else`, `end`) every
 * value is in its own slot, so the state is the same along every path.
 */
private class FunctionCompiler(
    private val module: Module,
    private val type: FunctionType,
    private val body: FunctionBody,
    /** Whether to charge gas: then every straight-line run of code starts with `gas` (decision 0005). */
    private val metered: Boolean,
    /** Whether to emit `interrupt` at the function entry and at every loop header. */
    private val interruptible: Boolean,
) {
    private var code = IntArray(INITIAL_CODE_SIZE)

    /** Where the amount of the open run's `gas` is, or [NONE]. */
    private var gasAt = NONE

    /** How many Wasm instructions the open run has so far. */
    private var gasCount = 0
    private var size = 0

    /** Whether moves have to copy both halves of a register. */
    private val vectors = handlesVectors(module, type, body)
    private val pool = ArrayList<Long>()
    private val poolIndex = HashMap<Long, Int>()

    private val localCount: Int =
        run {
            val total = type.parameters.size.toLong() + body.locals.sumOf { it.count.toLong() }
            if (total > MAX_STACK_SLOTS) throw Trap(TrapKind.CallStackExhausted, "the value stack is full")
            total.toInt()
        }
    private val constantRegisters = LinkedHashMap<Long, Int>()
    private val constantValues: LongArray

    /** The register of operand height 0. */
    private val base: Int

    /** For each operand stack height, the register that holds the value. */
    private var operands = IntArray(INITIAL_OPERANDS)
    private var height = 0
    private var maxHeight = 0

    private val frames = ArrayList<ControlFrame>()
    private val handlers = ArrayList<ExceptionHandler>()

    /** True after an unconditional branch until the end of the block: such code is skipped. */
    private var unreachable = false

    /** While [unreachable]: how many blocks opened inside the skipped code are still open. */
    private var skippedDepth = 0

    /**
     * The code position of the destination operand of the last instruction, when it wrote the
     * slot of the top value; a following `local.set` or `local.tee` rewrites it to the local.
     */
    private var lastDestination = NONE

    init {
        for (instruction in body.instructions) {
            if (constantRegisters.size == MAX_CONSTANT_REGISTERS) break
            val value = constantSlot(instruction) ?: continue
            if (value !in constantRegisters) constantRegisters[value] = localCount + constantRegisters.size
        }
        constantValues = constantRegisters.keys.toLongArray()
        base = localCount + constantValues.size
    }

    fun compile(): CompiledFunction {
        frames += ControlFrame(FrameKind.FUNCTION, 0, 0, type.results.size, NONE)
        startCheckedRun()
        val instructions = body.instructions
        var index = 0
        while (index < instructions.size) {
            val instruction = instructions[index++]
            val fusable = lastDestination
            lastDestination = NONE
            if (unreachable) {
                skip(instruction)
                continue
            }
            gasCount++
            if (instruction is Instruction.Numeric && index < instructions.size && fuseCondition(instruction.op, instructions[index])) {
                index++
                continue
            }
            compile(instruction, fusable)
        }
        // The function's own `end`, which the decoder does not list.
        if (!unreachable) {
            gasCount++
            emitReturn()
        }
        closeRun()
        compileCaughtReturn()

        val locals = body.locals.flatMap { group -> List(group.count.toInt()) { group.type } }
        val frameInit = LongArray(locals.size + constantValues.size)
        for (index in locals.indices) frameInit[index] = if (locals[index].isReference) NULL_REFERENCE else 0L
        constantValues.copyInto(frameInit, locals.size)
        return CompiledFunction(
            code = code.copyOf(size),
            constants = pool.toLongArray(),
            parameterCount = type.parameters.size,
            resultCount = type.results.size,
            frameInit = frameInit,
            frameSize = base + maxHeight,
            handlers = handlers.toTypedArray(),
            vectors = vectors,
        )
    }

    // Code emission.

    private fun emit(value: Int) {
        if (size == code.size) code = code.copyOf(size * CODE_GROWTH_FACTOR)
        code[size++] = value
    }

    private fun emit(
        op: Int,
        first: Int,
    ) {
        emit(op)
        emit(first)
    }

    private fun emit(
        op: Int,
        first: Int,
        second: Int,
    ) {
        emit(op, first)
        emit(second)
    }

    private fun emit(
        op: Int,
        first: Int,
        second: Int,
        third: Int,
    ) {
        emit(op, first, second)
        emit(third)
    }

    /** Emits [op] with the destination register of a new top value, and records it for `local.set`. */
    /**
     * Starts a straight-line run of code and returns where it starts, the place for a label there.
     * Unmetered code has no runs and starts at the current position. A run with nothing in it yet
     * is kept, so labels in a row share one `gas`.
     */
    private fun startRun(): Int {
        if (!metered) return size
        if (gasAt != NONE && gasAt == size - 1 && gasCount == 0) return gasAt - 1
        closeRun()
        emit(OP_GAS, 0)
        gasAt = size - 1
        gasCount = 0
        return gasAt - 1
    }

    /**
     * Like [startRun], for the function entry and loop headers: every endless execution passes one
     * of them again and again, so there an interruptible store checks for a request.
     */
    private fun startCheckedRun(): Int {
        val start = startRun()
        if (interruptible) emit(OP_INTERRUPT)
        return start
    }

    /** Writes the open run's instruction count into its `gas`. */
    private fun closeRun() {
        if (gasAt != NONE) code[gasAt] = gasCount
    }

    private fun emitProducer(op: Int) {
        emit(op)
        val destination = push(slot(height))
        lastDestination = size
        emit(destination)
    }

    private fun emitMove(
        destination: Int,
        source: Int,
    ) = emit(if (vectors) OP_VECTOR_MOVE else OP_MOVE, destination, source)

    private fun emitHalf(half: Long) {
        emit(half.toInt())
        emit((half ushr Int.SIZE_BITS).toInt())
    }

    private fun poolConstant(value: Long): Int = poolIndex.getOrPut(value) { pool.add(value).let { pool.size - 1 } }

    // The compile-time operand stack.

    private fun slot(height: Int): Int = base + height

    private fun push(register: Int): Int {
        if (height == operands.size) operands = operands.copyOf(height * CODE_GROWTH_FACTOR)
        operands[height++] = register
        if (height > maxHeight) maxHeight = height
        return register
    }

    private fun pop(): Int = operands[--height]

    private fun isConstant(register: Int): Boolean = register in localCount until base

    private fun constantValue(register: Int): Long = constantValues[register - localCount]

    /** Moves the value at [at] into its own slot, if it is elsewhere. */
    private fun materialize(at: Int) {
        val register = operands[at]
        if (register != slot(at)) {
            emitMove(slot(at), register)
            operands[at] = slot(at)
        }
    }

    private fun materializeAll() {
        for (at in 0 until height) materialize(at)
    }

    /** Before local [local] is written: moves every value still read from it into its own slot. */
    private fun preserve(local: Int) {
        for (at in 0 until height) if (operands[at] == local) materialize(at)
    }

    private fun references(local: Int): Boolean {
        for (at in 0 until height) if (operands[at] == local) return true
        return false
    }

    /** Resets the values from [from] up to [height] to their own slots, as they are after a merge. */
    private fun resetTo(
        from: Int,
        newHeight: Int,
    ) {
        height = from
        while (height < newHeight) push(slot(height))
    }

    // Control flow.

    private fun arity(type: BlockType): Pair<Int, Int> =
        when (type) {
            BlockType.Empty -> 0 to 0
            is BlockType.Value -> 0 to 1
            is BlockType.Function -> module.types[type.typeIndex.toInt()].let { it.parameters.size to it.results.size }
        }

    private fun label(depth: Int): ControlFrame = frames[frames.size - 1 - depth]

    /** Whether the top [count] values are not all in the slots from [to] on. */
    private fun needsTransfer(
        count: Int,
        to: Int,
    ): Boolean {
        for (index in 0 until count) if (operands[height - count + index] != slot(to + index)) return true
        return false
    }

    /**
     * Copies the top [count] values into the slots from [to] on, without changing the compile-time
     * state: used on branch paths that leave the current code. Ascending order is safe because a
     * value never sits below its destination.
     */
    private fun emitTransfer(
        count: Int,
        to: Int,
    ) {
        for (index in 0 until count) {
            val source = operands[height - count + index]
            if (source != slot(to + index)) emitMove(slot(to + index), source)
        }
    }

    /** Records that the target at code position [at] goes to [frame]'s label. */
    private fun target(
        frame: ControlFrame,
        at: Int,
    ) {
        if (frame.kind == FrameKind.LOOP) code[at] = frame.start else frame.patches += at
    }

    /** An unconditional branch to [frame]'s label, values included; does not change the state. */
    private fun emitBranch(frame: ControlFrame) {
        if (frame.kind == FrameKind.FUNCTION) {
            emitReturn()
            return
        }
        emitTransfer(frame.branchArity, frame.height)
        emit(OP_BR)
        val at = size
        emit(UNRESOLVED)
        target(frame, at)
    }

    /** Returns the function's results, the top values; does not change the state. */
    private fun emitReturn() {
        val count = type.results.size
        when (count) {
            0 -> {
                emit(OP_RETURN)
            }

            1 -> {
                if (vectors) emit(OP_VECTOR_RESULTS, operands[height - 1], 1)
                emit(OP_RETURN_ONE, operands[height - 1])
            }

            else -> {
                emitTransfer(count, height - count)
                if (vectors) emit(OP_VECTOR_RESULTS, slot(height - count), count)
                emit(OP_RETURN_MANY, slot(height - count), count)
            }
        }
    }

    /** Emits the conditional branch [op] on [first] (and [second]) and returns the position of its target. */
    private fun emitConditional(
        op: Int,
        first: Int,
        second: Int,
    ): Int {
        emit(op, first)
        if (op >= OP_BR_I32_COMPARE) emit(second)
        val at = size
        emit(UNRESOLVED)
        return at
    }

    /** `br_if`: branches to the label [depth] levels out when condition [op] holds. */
    private fun branchIf(
        depth: Int,
        op: Int,
        first: Int,
        second: Int,
    ) {
        val frame = label(depth)
        if (frame.kind != FrameKind.FUNCTION && !needsTransfer(frame.branchArity, frame.height)) {
            target(frame, emitConditional(op, first, second))
            startRun()
            return
        }
        // Values to move first: skip over the moves and the branch when the condition fails.
        val skip = emitConditional(negatedBranch(op), first, second)
        emitBranch(frame)
        code[skip] = size
        startRun()
    }

    /** `if`: opens the block and skips to its `else` (or `end`) unless condition [op] holds. */
    private fun openIf(
        blockType: BlockType,
        op: Int,
        first: Int,
        second: Int,
    ) {
        val (parameters, results) = arity(blockType)
        materializeAll()
        val frame = ControlFrame(FrameKind.IF, height - parameters, parameters, results, NONE)
        frame.elsePatch = emitConditional(negatedBranch(op), first, second)
        frames += frame
        startRun()
    }

    /**
     * Fuses a comparison (or `eqz`) with the `br_if` or `if` that follows it into one
     * compare-and-branch instruction. Returns false, emitting nothing, when they do not fuse.
     */
    private fun fuseCondition(
        op: NumericOp,
        next: Instruction,
    ): Boolean {
        if (next !is Instruction.BrIf && next !is Instruction.If) return false
        val branch: Int
        var second = NONE
        val first: Int
        val comparison = comparisonOf(op)
        when {
            comparison >= 0 -> {
                val i64 = op.ordinal >= NumericOp.I64Eq.ordinal
                val right = pop()
                val left = pop()
                val rightImmediate = immediateOf(right, i64)
                val leftImmediate = immediateOf(left, i64)
                when {
                    rightImmediate != null -> {
                        branch = (if (i64) OP_BR_I64_COMPARE_IMM else OP_BR_I32_COMPARE_IMM) + comparison
                        first = left
                        second = rightImmediate
                    }

                    leftImmediate != null -> {
                        branch = (if (i64) OP_BR_I64_COMPARE_IMM else OP_BR_I32_COMPARE_IMM) + SWAPPED_COMPARISON[comparison]
                        first = right
                        second = leftImmediate
                    }

                    else -> {
                        branch = (if (i64) OP_BR_I64_COMPARE else OP_BR_I32_COMPARE) + comparison
                        first = left
                        second = right
                    }
                }
            }

            op == NumericOp.I32Eqz -> {
                branch = OP_BR_EQZ
                first = pop()
            }

            op == NumericOp.I64Eqz -> {
                branch = OP_BR_I64_EQZ
                first = pop()
            }

            else -> {
                return false
            }
        }
        // The fused `br_if` or `if` is a Wasm instruction of the run too.
        gasCount++
        when (next) {
            is Instruction.BrIf -> branchIf(next.label.toInt(), branch, first, second)
            is Instruction.If -> openIf(next.type, branch, first, second)
        }
        return true
    }

    private fun skip(instruction: Instruction) {
        when (instruction) {
            is Instruction.Block, is Instruction.Loop, is Instruction.If, is Instruction.TryTable -> {
                skippedDepth++
            }

            Instruction.Else -> {
                if (skippedDepth == 0) compileElse()
            }

            Instruction.End -> {
                if (skippedDepth == 0) compileEnd() else skippedDepth--
            }

            else -> {
                // Unreachable code emits nothing.
            }
        }
    }

    private fun compileElse() {
        val frame = frames.last()
        if (!unreachable) {
            emitTransfer(frame.results, frame.height)
            emit(OP_BR)
            frame.patches += size
            emit(UNRESOLVED)
        }
        // startRun may grow (replace) the code array, so it must run before the write.
        val label = startRun()
        code[frame.elsePatch] = label
        frame.elsePatch = NONE
        resetTo(frame.height, frame.height + frame.parameters)
        unreachable = false
    }

    private fun compileEnd() {
        val frame = frames.removeAt(frames.lastIndex)
        for ((clause, target) in frame.clauses) addHandler(frame, clause, target)
        if (!unreachable) emitTransfer(frame.results, frame.height)
        // Only a label that branches reach starts a run; straight fall-through continues one.
        val targeted = frame.elsePatch != NONE || frame.patches.isNotEmpty() || frame.catches.isNotEmpty()
        val label = if (targeted) startRun() else size
        if (frame.elsePatch != NONE) code[frame.elsePatch] = label
        for (at in frame.patches) code[at] = label
        for (handler in frame.catches) handler.target = label
        resetTo(frame.height, frame.height + frame.results)
        unreachable = false
    }

    // Exceptions. A `try_table` costs nothing when nothing is thrown: its clauses are entries in a
    // side table, looked up by code position, and the block itself is a plain block. Every value
    // below a label is in its own slot from the start of the labelled block on, so a clause only has
    // to put the exception's values above them.

    private fun compileTryTable(instruction: Instruction.TryTable) {
        // The labels of the clauses count from outside the block.
        val clauses = instruction.catches.map { it to label(it.label.toInt()) }
        val (parameters, results) = arity(instruction.type)
        materializeAll()
        val frame = ControlFrame(FrameKind.TRY, height - parameters, parameters, results, size)
        frame.clauses = clauses
        frames += frame
    }

    /** Adds the handler of [clause] for the code of [block], which ends here, branching to [target]. */
    private fun addHandler(
        block: ControlFrame,
        clause: CatchClause,
        target: ControlFrame,
    ) {
        val destination = slot(target.height)
        val handler = ExceptionHandler(block.start, size, clause.tag?.toInt(), clause.withReference, destination)
        if (target.kind == FrameKind.LOOP) handler.target = target.start else target.catches += handler
        handlers += handler
    }

    /** The code that returns the values of an exception, for the clauses whose label is the function's own. */
    private fun compileCaughtReturn() {
        val function = frames.first()
        if (function.catches.isEmpty()) return
        for (handler in function.catches) handler.target = size
        resetTo(0, function.results)
        emitReturn()
    }

    // Instructions.

    private fun compile(
        instruction: Instruction,
        fusable: Int,
    ) {
        when (instruction) {
            Instruction.Unreachable -> {
                emit(OP_UNREACHABLE)
                unreachable = true
            }

            Instruction.Nop -> {
                // Nothing to execute.
            }

            is Instruction.Block -> {
                val (parameters, results) = arity(instruction.type)
                materializeAll()
                frames += ControlFrame(FrameKind.BLOCK, height - parameters, parameters, results, NONE)
            }

            is Instruction.Loop -> {
                val (parameters, results) = arity(instruction.type)
                materializeAll()
                frames += ControlFrame(FrameKind.LOOP, height - parameters, parameters, results, startCheckedRun())
            }

            is Instruction.If -> {
                openIf(instruction.type, OP_BR_NEZ, pop(), NONE)
            }

            is Instruction.TryTable -> {
                compileTryTable(instruction)
            }

            is Instruction.Throw -> {
                emit(OP_THROW, instruction.tag.toInt(), arguments(module.tagType(instruction.tag)!!.parameters.size))
                unreachable = true
            }

            Instruction.ThrowRef -> {
                emit(OP_THROW_REF, pop())
                unreachable = true
            }

            Instruction.Else -> {
                compileElse()
            }

            Instruction.End -> {
                compileEnd()
            }

            is Instruction.Br -> {
                emitBranch(label(instruction.label.toInt()))
                unreachable = true
            }

            is Instruction.BrIf -> {
                branchIf(instruction.label.toInt(), OP_BR_NEZ, pop(), NONE)
            }

            is Instruction.BrTable -> {
                compileBrTable(instruction)
            }

            Instruction.Return -> {
                emitReturn()
                unreachable = true
            }

            is Instruction.Call -> {
                val callee = module.functionType(instruction.function)!!
                emit(OP_CALL, instruction.function.toInt(), arguments(callee.parameters.size))
                repeat(callee.results.size) { push(slot(height)) }
            }

            is Instruction.CallIndirect -> {
                val callee = module.types[instruction.type.toInt()]
                val index = pop()
                val frame = arguments(callee.parameters.size)
                emit(OP_CALL_INDIRECT, instruction.type.toInt(), instruction.table.toInt(), index)
                emit(frame)
                repeat(callee.results.size) { push(slot(height)) }
            }

            is Instruction.ReturnCall -> {
                val callee = module.functionType(instruction.function)!!
                emit(OP_RETURN_CALL, instruction.function.toInt(), arguments(callee.parameters.size))
                unreachable = true
            }

            is Instruction.ReturnCallIndirect -> {
                val callee = module.types[instruction.type.toInt()]
                val index = pop()
                val arguments = arguments(callee.parameters.size)
                emit(OP_RETURN_CALL_INDIRECT, instruction.type.toInt(), instruction.table.toInt(), index)
                emit(arguments)
                unreachable = true
            }

            is Instruction.RefNull -> {
                emitProducer(OP_REF_NULL)
            }

            Instruction.RefIsNull -> {
                val source = pop()
                emitProducer(OP_REF_IS_NULL)
                emit(source)
            }

            is Instruction.RefFunc -> {
                emitProducer(OP_REF_FUNC)
                emit(instruction.function.toInt())
            }

            Instruction.Drop -> {
                pop()
            }

            Instruction.Select, is Instruction.SelectTyped -> {
                val condition = pop()
                val second = pop()
                val first = pop()
                emitProducer(if (vectors) OP_VECTOR_SELECT else OP_SELECT)
                emit(first)
                emit(second)
                emit(condition)
            }

            is Instruction.LocalGet -> {
                push(instruction.local.toInt())
            }

            is Instruction.LocalSet -> {
                setLocal(instruction.local.toInt(), fusable)
            }

            is Instruction.LocalTee -> {
                val local = instruction.local.toInt()
                setLocal(local, fusable)
                push(local)
            }

            is Instruction.GlobalGet -> {
                emitProducer(if (isVectorGlobal(instruction.global)) OP_VECTOR_GLOBAL_GET else OP_GLOBAL_GET)
                emit(instruction.global.toInt())
            }

            is Instruction.GlobalSet -> {
                val op = if (isVectorGlobal(instruction.global)) OP_VECTOR_GLOBAL_SET else OP_GLOBAL_SET
                emit(op, pop(), instruction.global.toInt())
            }

            is Instruction.TableGet -> {
                val index = pop()
                emitProducer(OP_TABLE_GET)
                emit(index)
                emit(instruction.table.toInt())
            }

            is Instruction.TableSet -> {
                val value = pop()
                emit(OP_TABLE_SET, pop(), value, instruction.table.toInt())
            }

            is Instruction.TableInit -> {
                val count = pop()
                val from = pop()
                emit(OP_TABLE_INIT, pop(), from, count)
                emit(instruction.element.toInt())
                emit(instruction.table.toInt())
            }

            is Instruction.ElemDrop -> {
                emit(OP_ELEM_DROP, instruction.element.toInt())
            }

            is Instruction.TableCopy -> {
                val count = pop()
                val from = pop()
                emit(OP_TABLE_COPY, pop(), from, count)
                emit(instruction.destination.toInt())
                emit(instruction.source.toInt())
            }

            is Instruction.TableGrow -> {
                val delta = pop()
                val initial = pop()
                emitProducer(OP_TABLE_GROW)
                emit(initial)
                emit(delta)
                emit(instruction.table.toInt())
            }

            is Instruction.TableSize -> {
                emitProducer(OP_TABLE_SIZE)
                emit(instruction.table.toInt())
            }

            is Instruction.TableFill -> {
                val count = pop()
                val value = pop()
                emit(OP_TABLE_FILL, pop(), value, count)
                emit(instruction.table.toInt())
            }

            is Instruction.Load -> {
                compileLoad(instruction.op, instruction.offset.toInt())
            }

            is Instruction.Store -> {
                compileStore(instruction.op, instruction.offset.toInt())
            }

            Instruction.MemorySize -> {
                emitProducer(OP_MEMORY_SIZE)
            }

            Instruction.MemoryGrow -> {
                val delta = pop()
                emitProducer(OP_MEMORY_GROW)
                emit(delta)
            }

            is Instruction.MemoryInit -> {
                val count = pop()
                val from = pop()
                emit(OP_MEMORY_INIT, pop(), from, count)
                emit(instruction.data.toInt())
            }

            is Instruction.DataDrop -> {
                emit(OP_DATA_DROP, instruction.data.toInt())
            }

            Instruction.MemoryCopy -> {
                val count = pop()
                val from = pop()
                emit(OP_MEMORY_COPY, pop(), from, count)
            }

            Instruction.MemoryFill -> {
                val count = pop()
                val value = pop()
                emit(OP_MEMORY_FILL, pop(), value, count)
            }

            is Instruction.I32Const, is Instruction.I64Const, is Instruction.F32Const, is Instruction.F64Const -> {
                val value = constantSlot(instruction)!!
                val register = constantRegisters[value]
                if (register != null) {
                    push(register)
                } else {
                    emitProducer(OP_CONST)
                    emit(poolConstant(value))
                }
            }

            is Instruction.Numeric -> {
                compileNumeric(instruction.op)
            }

            is Instruction.V128Const -> {
                emitProducer(OP_VECTOR_CONST)
                emitHalf(instruction.low)
                emitHalf(instruction.high)
            }

            is Instruction.Vector -> {
                compileVector(instruction.op)
            }

            is Instruction.Shuffle -> {
                val second = pop()
                val first = pop()
                emitProducer(OP_VECTOR_SHUFFLE)
                emit(first)
                emit(second)
                emitHalf(instruction.low)
                emitHalf(instruction.high)
            }

            is Instruction.Lane -> {
                val value = if (instruction.op.replaces) pop() else NONE
                val vector = pop()
                emitProducer(if (instruction.op.replaces) OP_REPLACE_LANE else OP_EXTRACT_LANE)
                emit(vector)
                if (instruction.op.replaces) emit(value)
                emit(instruction.lane)
                emit(instruction.op.ordinal)
            }

            is Instruction.VectorLoad -> {
                val address = pop()
                emitProducer(OP_VECTOR_LOAD)
                emit(address)
                emit(instruction.offset.toInt())
                emit(instruction.op.ordinal)
            }

            is Instruction.VectorStore -> {
                val value = pop()
                emit(OP_VECTOR_STORE, pop(), value, instruction.offset.toInt())
            }

            is Instruction.LaneAccess -> {
                val vector = pop()
                val address = pop()
                if (instruction.op.stores) emit(OP_STORE_LANE) else emitProducer(OP_LOAD_LANE)
                emit(address)
                emit(vector)
                emit(instruction.offset.toInt())
                emit(instruction.lane)
                emit(instruction.op.bytes)
            }
        }
    }

    private fun isVectorGlobal(global: UInt): Boolean = module.globalType(global)!!.valueType == ValueType.V128

    private fun compileVector(op: VectorOp) {
        val count = op.shape.operands.size
        val third = if (count > 2) pop() else NONE
        val second = if (count > 1) pop() else NONE
        val first = pop()
        emitProducer(OP_VECTOR)
        emit(first)
        emit(if (second == NONE) first else second)
        emit(if (third == NONE) first else third)
        emit(op.ordinal)
    }

    /** Puts the top [count] values in their own slots for a call and returns the first one, the callee's frame base. */
    private fun arguments(count: Int): Int {
        for (at in height - count until height) materialize(at)
        height -= count
        return slot(height)
    }

    private fun setLocal(
        local: Int,
        fusable: Int,
    ) {
        val top = height - 1
        val value = pop()
        if (value == local) return
        if (fusable != NONE && value == slot(top) && !references(local)) {
            // The instruction before wrote the value to its slot: let it write the local instead.
            code[fusable] = local
            return
        }
        preserve(local)
        emitMove(local, value)
    }

    private fun compileBrTable(instruction: Instruction.BrTable) {
        val index = pop()
        val depths = instruction.labels.map { it.toInt() } + instruction.default.toInt()
        emit(OP_BR_TABLE, index, instruction.labels.size)
        val first = size
        repeat(depths.size) { emit(UNRESOLVED) }
        for ((position, depth) in depths.withIndex()) {
            val frame = label(depth)
            val at = first + position
            if (frame.kind != FrameKind.FUNCTION && !needsTransfer(frame.branchArity, frame.height)) {
                target(frame, at)
            } else {
                code[at] = size
                emitBranch(frame)
            }
        }
        unreachable = true
    }

    private fun compileLoad(
        op: LoadOp,
        offset: Int,
    ) {
        val address = pop()
        when (op) {
            LoadOp.I32Load -> emitProducer(OP_I32_LOAD)
            LoadOp.I64Load -> emitProducer(OP_I64_LOAD)
            LoadOp.I32Load8U -> emitProducer(OP_I32_LOAD8_U)
            else -> emitProducer(OP_LOAD)
        }
        emit(address)
        emit(offset)
        if (op != LoadOp.I32Load && op != LoadOp.I64Load && op != LoadOp.I32Load8U) emit(op.ordinal)
    }

    private fun compileStore(
        op: StoreOp,
        offset: Int,
    ) {
        val value = pop()
        val address = pop()
        if (op == StoreOp.I32Store || op == StoreOp.I64Store) {
            val immediate = immediateOf(value, op == StoreOp.I64Store)
            if (immediate != null) {
                emit(if (op == StoreOp.I32Store) OP_I32_STORE_IMM else OP_I64_STORE_IMM, address, immediate, offset)
                return
            }
        }
        when (op) {
            StoreOp.I32Store -> emit(OP_I32_STORE, address, value, offset)
            StoreOp.I64Store -> emit(OP_I64_STORE, address, value, offset)
            StoreOp.I32Store8 -> emit(OP_I32_STORE8, address, value, offset)
            else -> {
                emit(OP_STORE, address, value, offset)
                emit(op.ordinal)
            }
        }
    }

    private fun compileNumeric(op: NumericOp) {
        if (op.operandCount == 1) {
            val source = pop()
            val specialized =
                when (op) {
                    NumericOp.I32Eqz -> OP_I32_EQZ
                    NumericOp.I64Eqz -> OP_I64_EQZ
                    NumericOp.I32WrapI64 -> OP_I32_WRAP_I64
                    NumericOp.I64ExtendI32S -> OP_I64_EXTEND_I32_S
                    NumericOp.I64ExtendI32U -> OP_I64_EXTEND_I32_U
                    else -> NONE
                }
            if (specialized != NONE) {
                emitProducer(specialized)
                emit(source)
            } else {
                emitProducer(OP_UNARY)
                emit(source)
                emit(op.ordinal)
            }
            return
        }
        var second = pop()
        var first = pop()
        if (op in COMMUTATIVE && isConstant(first) && !isConstant(second)) {
            val swapped = first
            first = second
            second = swapped
        }
        val immediate = immediateAddend(op, second)
        if (immediate != null) {
            emitProducer(if (op == NumericOp.I32Add || op == NumericOp.I32Sub) OP_I32_ADD_IMM else OP_I64_ADD_IMM)
            emit(first)
            emit(immediate)
            return
        }
        val comparison = comparisonOf(op)
        if (compileImmediate(op, comparison, first, second)) return
        val specialized = SPECIALIZED_BINARY.indexOf(op)
        when {
            comparison >= 0 -> {
                emitProducer((if (op.ordinal >= NumericOp.I64Eq.ordinal) OP_I64_COMPARE else OP_I32_COMPARE) + comparison)
            }

            specialized >= 0 -> {
                emitProducer(OP_FIRST_SPECIALIZED_BINARY + specialized)
            }

            else -> {
                emitProducer(OP_BINARY)
            }
        }
        emit(first)
        emit(second)
        if (comparison < 0 && specialized < 0) emit(op.ordinal)
    }

    /**
     * For an addition or subtraction of a constant register [second] that fits the immediate of
     * `add_imm`: the 32-bit addend. Subtraction adds the negated constant, which wraps the same.
     */
    /**
     * Emits [op] with a constant operand as an immediate, if it has such a form and the constant
     * fits; a comparison with the constant on the left swaps. Returns whether it emitted.
     */
    private fun compileImmediate(
        op: NumericOp,
        comparison: Int,
        first: Int,
        second: Int,
    ): Boolean {
        val i64 = op.operand == ValueType.I64
        if (comparison >= 0) {
            val compare = if (i64) OP_I64_COMPARE_IMM else OP_I32_COMPARE_IMM
            val rightImmediate = immediateOf(second, i64)
            val leftImmediate = immediateOf(first, i64)
            when {
                rightImmediate != null -> {
                    emitProducer(compare + comparison)
                    emit(first)
                    emit(rightImmediate)
                }

                leftImmediate != null -> {
                    emitProducer(compare + SWAPPED_COMPARISON[comparison])
                    emit(second)
                    emit(leftImmediate)
                }

                else -> {
                    return false
                }
            }
            return true
        }
        val index = IMMEDIATE_BINARY.indexOf(op)
        if (index < 0) return false
        var immediate = immediateOf(second, i64) ?: return false
        when (op) {
            NumericOp.I32Shl, NumericOp.I32ShrS, NumericOp.I32ShrU -> immediate = immediate and I32_SHIFT_MASK
            NumericOp.I64Shl, NumericOp.I64ShrS, NumericOp.I64ShrU -> immediate = immediate and I64_SHIFT_MASK
            else -> {}
        }
        emitProducer(OP_FIRST_IMMEDIATE_BINARY + index)
        emit(first)
        emit(immediate)
        return true
    }

    /** The value of constant [register] as an immediate: always for i32, for i64 when it fits 32 bits. */
    private fun immediateOf(
        register: Int,
        i64: Boolean,
    ): Int? {
        if (!isConstant(register)) return null
        val value = constantValue(register)
        return if (!i64 || value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else null
    }

    private fun immediateAddend(
        op: NumericOp,
        second: Int,
    ): Int? {
        if (!isConstant(second)) return null
        val value = constantValue(second)
        return when (op) {
            NumericOp.I32Add -> value.toInt()
            NumericOp.I32Sub -> -value.toInt()
            NumericOp.I64Add -> if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else null
            NumericOp.I64Sub -> if (-value in Int.MIN_VALUE..Int.MAX_VALUE && value != Long.MIN_VALUE) (-value).toInt() else null
            else -> null
        }
    }

    private companion object {
        const val INITIAL_CODE_SIZE = 64
        const val INITIAL_OPERANDS = 16
        const val CODE_GROWTH_FACTOR = 2
    }
}

/** The slot value of a constant instruction, or null for any other instruction. */
private fun constantSlot(instruction: Instruction): Long? =
    when (instruction) {
        is Instruction.I32Const -> instruction.value.toLong()
        is Instruction.I64Const -> instruction.value
        is Instruction.F32Const -> instruction.bits.toLong()
        is Instruction.F64Const -> instruction.bits
        else -> null
    }
