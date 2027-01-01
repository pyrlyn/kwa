package kwa.execution

import kwa.module.LoadOp
import kwa.module.StoreOp
import kwa.module.V128_BYTES
import kwa.module.ValueType
import kwa.module.VectorLoadOp

/** The value stack starts this small and doubles on demand. */
private const val INITIAL_STACK_SLOTS = 1024

/**
 * The most value slots (the registers of every active frame) one invocation may use: 4 Mi slots,
 * 32 MiB. A frame that does not fit traps with "call stack exhausted".
 */
internal const val MAX_STACK_SLOTS = 1 shl 22

private const val INITIAL_FRAMES = 64

/** The most nested calls of guest functions in one invocation. */
internal const val MAX_CALL_DEPTH = 100_000

private const val GROWTH_FACTOR = 2

private const val BYTE_MASK = 0xFF
private const val BITS_PER_BYTE = 8
private const val SECOND_BYTE_SHIFT = 8
private const val THIRD_BYTE_SHIFT = 16
private const val FOURTH_BYTE_SHIFT = 24
private const val I32_SHIFT_MASK = 31
private const val I64_SHIFT_MASK = 63
private const val TRUE = 1L
private const val FALSE = 0L

/** Not a code position: a tail call out of the entry frame has returned, and the results are in place. */
private const val FINISHED = -1

private val EMPTY_SEGMENT = LongArray(0)
private val EMPTY_DATA = ByteArray(0)

/**
 * Runs guest code. One interpreter serves one invocation from the host: it owns the value stack
 * and the call stack of that invocation, and guest-to-guest calls stay inside its loop instead of
 * recursing on the native stack. A host function that calls back into the store starts a new
 * interpreter.
 *
 * The code is register code (decision 0004): every operand names a slot of the running frame,
 * counted from the frame base `fp`. A frame holds its parameters, its other locals, its constants
 * and one slot per operand stack height. A call passes the base of its arguments, which become the
 * callee's parameters in place; the callee returns its results at its own base.
 */
internal class Interpreter(
    private val store: Store,
) {
    private var stack = LongArray(INITIAL_STACK_SLOTS)

    /**
     * The high halves of the vectors in [stack], position by position; empty until a function that
     * handles vectors runs, so that other code pays nothing. Next to a scalar it holds garbage.
     */
    private var high = EMPTY_SEGMENT

    // The caller's state, saved by each call.
    private var frameFunction = arrayOfNulls<WasmFunction>(INITIAL_FRAMES)
    private var framePc = IntArray(INITIAL_FRAMES)
    private var frameBase = IntArray(INITIAL_FRAMES)
    private var frameTop = 0

    // The running frame.
    private var function: WasmFunction? = null
    private lateinit var compiled: CompiledFunction
    private lateinit var instance: ModuleInstance
    private var fp = 0

    fun run(
        entry: WasmFunction,
        arguments: LongArray,
    ): LongArray {
        ensureStack(arguments.size.toLong())
        setSlots(0, entry.type.parameters, arguments)
        enter(entry, 0, 0)
        store.interpreters += this
        try {
            store.exceptions.collectIfCrowded()
            execute()
        } finally {
            store.interpreters.removeAt(store.interpreters.lastIndex)
        }
        return slots(0, entry.type.results)
    }

    /** The values of [types] in the registers from [base] on, as they cross to the host; see [slotCount]. */
    private fun slots(
        base: Int,
        types: List<ValueType>,
    ): LongArray {
        val slots = stack.copyOfRange(base, base + types.size)
        if (slotCount(types) == types.size) return slots
        return slots + high.copyOfRange(base, base + types.size)
    }

    private fun setSlots(
        base: Int,
        types: List<ValueType>,
        slots: LongArray,
    ) {
        slots.copyInto(stack, base, 0, types.size)
        if (slotCount(types) == types.size) return
        ensureHigh()
        slots.copyInto(high, base, types.size, types.size * 2)
    }

    /** Gives every register a high half. */
    private fun ensureHigh() {
        if (high.size < stack.size) high = high.copyOf(stack.size)
    }

    /** Every register of every active frame. */
    fun forEachSlot(action: (Long) -> Unit) {
        for (at in 0 until fp + compiled.frameSize) action(stack[at])
    }

    private fun ensureStack(needed: Long) {
        if (needed > MAX_STACK_SLOTS) throw Trap(TrapKind.CallStackExhausted, "the value stack is full")
        if (needed > stack.size) {
            stack =
                stack.copyOf(
                    maxOf(needed, stack.size.toLong() * GROWTH_FACTOR).coerceAtMost(MAX_STACK_SLOTS.toLong()).toInt(),
                )
            if (high.isNotEmpty()) ensureHigh()
        }
    }

    /** Calls [callee], whose arguments start at slot [base]; the caller resumes at [returnPc]. */
    private fun enter(
        callee: WasmFunction,
        base: Int,
        returnPc: Int,
    ) {
        if (frameTop == MAX_CALL_DEPTH) throw Trap(TrapKind.CallStackExhausted, "more than $MAX_CALL_DEPTH nested calls")
        if (frameTop == frameFunction.size) {
            val size = frameTop * GROWTH_FACTOR
            frameFunction = frameFunction.copyOf(size)
            framePc = framePc.copyOf(size)
            frameBase = frameBase.copyOf(size)
        }
        frameFunction[frameTop] = function
        framePc[frameTop] = returnPc
        frameBase[frameTop] = fp
        begin(callee, base)
        frameTop++
    }

    /** Makes [callee], whose arguments start at slot [base], the running frame. */
    private fun begin(
        callee: WasmFunction,
        base: Int,
    ) {
        val code = callee.code
        ensureStack(base.toLong() + code.frameSize)
        code.frameInit.copyInto(stack, base + code.parameterCount)
        if (code.vectors) {
            ensureHigh()
            val locals = base + code.parameterCount
            high.fill(0L, locals, locals + code.frameInit.size)
        }
        function = callee
        compiled = code
        instance = callee.instance
        fp = base
    }

    /** Pops the running frame, whose results are at its base; false when it was the entry frame. */
    private fun leave(): Boolean {
        frameTop--
        fp = frameBase[frameTop]
        val caller = frameFunction[frameTop] ?: return false
        frameFunction[frameTop] = null
        function = caller
        compiled = caller.code
        instance = caller.instance
        return true
    }

    /**
     * Calls [callee] with the arguments at slot [base], resuming at [returnPc]. Returns where
     * execution continues: the start of a guest function, or [returnPc] after a host function.
     */
    private fun call(
        callee: FunctionInstance,
        base: Int,
        returnPc: Int,
    ): Int {
        if (callee is WasmFunction && callee.native == null) {
            enter(callee, base, returnPc)
            return 0
        }
        try {
            callOutside(callee, base)
        } catch (thrown: GuestException) {
            return unwind(thrown.exception, returnPc - 1)
        }
        // The results are in registers of the running frame, so an `exnref` among them is found.
        store.exceptions.collectIfCrowded()
        return returnPc
    }

    /** Calls [callee], a host function or one with native code, with the arguments and results at slot [base]. */
    private fun callOutside(
        callee: FunctionInstance,
        base: Int,
    ) {
        val arguments = slots(base, callee.type.parameters)
        when (callee) {
            is WasmFunction -> {
                setSlots(base, callee.type.results, callee.native!!.call(arguments))
            }

            is HostFunction -> {
                setSlots(base, callee.type.results, store.callHost(callee, arguments))
                // The host may have blocked past the embedder's deadline.
                store.checkInterruption()
            }
        }
    }

    /** The function that `call_indirect` or `return_call_indirect` calls. */
    private fun indirectCallee(
        type: Int,
        table: Int,
        element: Int,
    ): FunctionInstance {
        val elements = instance.tables[table].elements
        if (element.toUnsignedLong() >= elements.size) throw Trap(TrapKind.UndefinedElement)
        val reference = elements[element]
        if (reference == NULL_REFERENCE) throw Trap(TrapKind.UninitializedElement)
        val callee = store.functions[reference.toInt()]
        if (callee.type != instance.module.types[type]) throw Trap(TrapKind.IndirectCallTypeMismatch)
        return callee
    }

    /**
     * An instruction that leaves the running frame without returning from it: a throw or a tail
     * call. Returns where execution continues, or [FINISHED].
     */
    private fun leaveFrame(
        op: Int,
        code: IntArray,
        pc: Int,
    ): Int =
        when (op) {
            OP_THROW -> {
                val tag = instance.tags[code[pc + 1]]
                unwind(newException(tag, slots(fp + code[pc + 2], tag.type.parameters)), pc)
            }

            OP_THROW_REF -> {
                val reference = stack[fp + code[pc + 1]]
                unwind(store.exceptions[reference] ?: throw Trap(TrapKind.NullExceptionReference), pc)
            }

            OP_RETURN_CALL -> {
                tailCall(instance.functions[code[pc + 1]], fp + code[pc + 2])
            }

            else -> {
                val callee = indirectCallee(code[pc + 1], code[pc + 2], stack[fp + code[pc + 3]].toInt())
                tailCall(callee, fp + code[pc + 4])
            }
        }

    /** Calls [callee], whose arguments start at slot [from], in place of the running frame. */
    private fun tailCall(
        callee: FunctionInstance,
        from: Int,
    ): Int {
        val base = fp
        val end = from + callee.type.parameters.size
        stack.copyInto(stack, base, from, end)
        // The running frame made the arguments, so if a vector is among them, it has high halves.
        if (compiled.vectors) high.copyInto(high, base, from, end)
        if (callee is WasmFunction && callee.native == null) {
            begin(callee, base)
            return 0
        }
        // The running frame is gone before the call, so that its catch clauses do not apply to it.
        if (leave()) return call(callee, base, framePc[frameTop])
        callOutside(callee, base)
        return FINISHED
    }

    /**
     * Throws [exception] at code position [at]: drops frames until one has a catch clause for it, and
     * returns where that clause goes on, with the exception's values in place. Throws a
     * [GuestException] when no frame of this invocation catches it.
     */
    private fun unwind(
        exception: ExceptionInstance,
        at: Int,
    ): Int {
        var pc = at
        while (true) {
            for (handler in compiled.handlers) {
                val covers = pc >= handler.from && pc < handler.to
                if (!covers || (handler.tag != null && instance.tags[handler.tag] !== exception.tag)) continue
                deliver(exception, handler)
                return handler.target
            }
            if (!leave()) throw GuestException(exception)
            // A caller's frame stands inside its call instruction, whose last position is the one before the return.
            pc = framePc[frameTop] - 1
        }
    }

    private fun deliver(
        exception: ExceptionInstance,
        handler: ExceptionHandler,
    ) {
        store.exceptions.collectIfCrowded()
        var to = fp + handler.destination
        if (handler.tag != null) {
            val types = exception.tag.type.parameters
            for (index in types.indices) {
                stack[to] = exception.slot(index)
                if (types[index] == ValueType.V128) high[to] = exception.high(index)
                to++
            }
        }
        if (handler.withReference) stack[to] = store.exceptions.slotOf(exception)
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    private fun execute() {
        var code = compiled.code
        var regs = stack
        var fp = fp
        var pc = 0
        while (true) {
            when (val op = code[pc]) {
                OP_UNREACHABLE -> {
                    throw Trap(TrapKind.Unreachable)
                }

                OP_BR -> {
                    pc = code[pc + 1]
                }

                OP_BR_NEZ -> {
                    pc = if (regs[fp + code[pc + 1]].toInt() != 0) code[pc + 2] else pc + 3
                }

                OP_BR_EQZ -> {
                    pc = if (regs[fp + code[pc + 1]].toInt() == 0) code[pc + 2] else pc + 3
                }

                OP_BR_I64_NEZ -> {
                    pc = if (regs[fp + code[pc + 1]] != 0L) code[pc + 2] else pc + 3
                }

                OP_BR_I64_EQZ -> {
                    pc = if (regs[fp + code[pc + 1]] == 0L) code[pc + 2] else pc + 3
                }

                OP_BR_TABLE -> {
                    val index = regs[fp + code[pc + 1]].toInt()
                    val count = code[pc + 2]
                    val slot = if (index.toUnsignedLong() < count) index else count
                    pc = code[pc + BR_TABLE_FIXED_OPERANDS + 1 + slot]
                }

                OP_RETURN, OP_RETURN_ONE, OP_RETURN_MANY -> {
                    when (op) {
                        OP_RETURN_ONE -> regs[fp] = regs[fp + code[pc + 1]]
                        OP_RETURN_MANY -> regs.copyInto(regs, fp, fp + code[pc + 1], fp + code[pc + 1] + code[pc + 2])
                    }
                    if (!leave()) return
                    pc = framePc[frameTop]
                    code = compiled.code
                    fp = this.fp
                }

                OP_CALL -> {
                    this.fp = fp
                    pc = call(instance.functions[code[pc + 1]], fp + code[pc + 2], pc + 3)
                    code = compiled.code
                    regs = stack
                    fp = this.fp
                }

                OP_CALL_INDIRECT -> {
                    val callee = indirectCallee(code[pc + 1], code[pc + 2], regs[fp + code[pc + 3]].toInt())
                    this.fp = fp
                    pc = call(callee, fp + code[pc + 4], pc + 5)
                    code = compiled.code
                    regs = stack
                    fp = this.fp
                }

                OP_THROW, OP_THROW_REF, OP_RETURN_CALL, OP_RETURN_CALL_INDIRECT -> {
                    this.fp = fp
                    pc = leaveFrame(op, code, pc)
                    if (pc == FINISHED) return
                    code = compiled.code
                    regs = stack
                    fp = this.fp
                }

                OP_MOVE -> {
                    regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]]
                    pc += 3
                }

                OP_CONST -> {
                    regs[fp + code[pc + 1]] = compiled.constants[code[pc + 2]]
                    pc += 3
                }

                OP_SELECT -> {
                    val chosen = if (regs[fp + code[pc + 4]].toInt() != 0) code[pc + 2] else code[pc + 3]
                    regs[fp + code[pc + 1]] = regs[fp + chosen]
                    pc += 5
                }

                OP_GLOBAL_GET -> {
                    regs[fp + code[pc + 1]] = instance.globals[code[pc + 2]].slot
                    pc += 3
                }

                OP_GLOBAL_SET -> {
                    instance.globals[code[pc + 2]].slot = regs[fp + code[pc + 1]]
                    pc += 3
                }

                OP_I32_LOAD -> {
                    val memory = instance.memories[0]
                    val at = address(regs[fp + code[pc + 2]], code[pc + 3], Int.SIZE_BYTES, memory)
                    regs[fp + code[pc + 1]] = readInt(memory.bytes, at).toLong()
                    pc += 4
                }

                OP_I64_LOAD -> {
                    val memory = instance.memories[0]
                    val at = address(regs[fp + code[pc + 2]], code[pc + 3], Long.SIZE_BYTES, memory)
                    regs[fp + code[pc + 1]] = readLittleEndian(memory.bytes, at, Long.SIZE_BYTES)
                    pc += 4
                }

                OP_I32_LOAD8_U -> {
                    val memory = instance.memories[0]
                    val at = address(regs[fp + code[pc + 2]], code[pc + 3], Byte.SIZE_BYTES, memory)
                    regs[fp + code[pc + 1]] = (memory.bytes[at].toInt() and BYTE_MASK).toLong()
                    pc += 4
                }

                OP_I32_STORE -> {
                    val memory = instance.memories[0]
                    val at = address(regs[fp + code[pc + 1]], code[pc + 3], Int.SIZE_BYTES, memory)
                    writeLittleEndian(memory.bytes, at, Int.SIZE_BYTES, regs[fp + code[pc + 2]])
                    pc += 4
                }

                OP_I64_STORE -> {
                    val memory = instance.memories[0]
                    val at = address(regs[fp + code[pc + 1]], code[pc + 3], Long.SIZE_BYTES, memory)
                    writeLittleEndian(memory.bytes, at, Long.SIZE_BYTES, regs[fp + code[pc + 2]])
                    pc += 4
                }

                OP_I32_STORE8 -> {
                    val memory = instance.memories[0]
                    val at = address(regs[fp + code[pc + 1]], code[pc + 3], Byte.SIZE_BYTES, memory)
                    memory.bytes[at] = regs[fp + code[pc + 2]].toByte()
                    pc += 4
                }

                OP_LOAD -> {
                    load(LOAD_OPS[code[pc + 4]], regs, fp, code[pc + 1], code[pc + 2], code[pc + 3])
                    pc += 5
                }

                OP_STORE -> {
                    store(STORE_OPS[code[pc + 4]], regs[fp + code[pc + 1]], regs[fp + code[pc + 2]], code[pc + 3])
                    pc += 5
                }

                OP_UNARY -> {
                    regs[fp + code[pc + 1]] = unary(NUMERIC_OPS[code[pc + 3]], regs[fp + code[pc + 2]])
                    pc += 4
                }

                OP_BINARY -> {
                    regs[fp + code[pc + 1]] = binary(NUMERIC_OPS[code[pc + 4]], regs[fp + code[pc + 2]], regs[fp + code[pc + 3]])
                    pc += 5
                }

                // Constant operand forms (decision 0005): the frequent ones here, the rest in
                // [other]. Measured: each case added to this `when` costs the whole loop a little.
                OP_I32_MUL_IMM -> {
                    regs[fp + code[pc + 1]] = (regs[fp + code[pc + 2]].toInt() * code[pc + 3]).toLong()
                    pc += 4
                }

                OP_I32_AND_IMM -> {
                    regs[fp + code[pc + 1]] = (regs[fp + code[pc + 2]].toInt() and code[pc + 3]).toLong()
                    pc += 4
                }

                // Immediate shift amounts are masked when compiled.
                OP_I32_SHL_IMM -> {
                    regs[fp + code[pc + 1]] = (regs[fp + code[pc + 2]].toInt() shl code[pc + 3]).toLong()
                    pc += 4
                }

                OP_I32_SHR_U_IMM -> {
                    regs[fp + code[pc + 1]] = (regs[fp + code[pc + 2]].toInt() ushr code[pc + 3]).toLong()
                    pc += 4
                }

                OP_I32_STORE_IMM -> {
                    val memory = instance.memories[0]
                    val at = address(regs[fp + code[pc + 1]], code[pc + 3], Int.SIZE_BYTES, memory)
                    writeLittleEndian(memory.bytes, at, Int.SIZE_BYTES, code[pc + 2].toLong())
                    pc += 4
                }

                OP_GAS -> {
                    val left = store.gasLeft - code[pc + 1]
                    if (left < 0) {
                        store.gasLeft = 0
                        throw Trap(TrapKind.OutOfGas)
                    }
                    store.gasLeft = left
                    pc += 2
                }

                OP_I32_ADD_IMM -> {
                    regs[fp + code[pc + 1]] = (regs[fp + code[pc + 2]].toInt() + code[pc + 3]).toLong()
                    pc += 4
                }

                OP_I64_ADD_IMM -> {
                    regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] + code[pc + 3]
                    pc += 4
                }

                OP_I32_EQZ -> {
                    regs[fp + code[pc + 1]] = if (regs[fp + code[pc + 2]].toInt() == 0) TRUE else FALSE
                    pc += 3
                }

                OP_I64_EQZ -> {
                    regs[fp + code[pc + 1]] = if (regs[fp + code[pc + 2]] == 0L) TRUE else FALSE
                    pc += 3
                }

                OP_I32_WRAP_I64 -> {
                    regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]].toInt().toLong()
                    pc += 3
                }

                OP_I64_EXTEND_I32_S -> {
                    regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]].toInt().toLong()
                    pc += 3
                }

                OP_I64_EXTEND_I32_U -> {
                    regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] and U32_MASK
                    pc += 3
                }

                OP_I32_ADD -> {
                    regs[fp + code[pc + 1]] = (regs[fp + code[pc + 2]].toInt() + regs[fp + code[pc + 3]].toInt()).toLong()
                    pc += 4
                }

                OP_I32_SUB -> {
                    regs[fp + code[pc + 1]] = (regs[fp + code[pc + 2]].toInt() - regs[fp + code[pc + 3]].toInt()).toLong()
                    pc += 4
                }

                OP_I32_MUL -> {
                    regs[fp + code[pc + 1]] = (regs[fp + code[pc + 2]].toInt() * regs[fp + code[pc + 3]].toInt()).toLong()
                    pc += 4
                }

                OP_I32_AND -> {
                    regs[fp + code[pc + 1]] = (regs[fp + code[pc + 2]].toInt() and regs[fp + code[pc + 3]].toInt()).toLong()
                    pc += 4
                }

                OP_I32_OR -> {
                    regs[fp + code[pc + 1]] = (regs[fp + code[pc + 2]].toInt() or regs[fp + code[pc + 3]].toInt()).toLong()
                    pc += 4
                }

                OP_I32_XOR -> {
                    regs[fp + code[pc + 1]] = (regs[fp + code[pc + 2]].toInt() xor regs[fp + code[pc + 3]].toInt()).toLong()
                    pc += 4
                }

                OP_I32_SHL -> {
                    val shift = regs[fp + code[pc + 3]].toInt() and I32_SHIFT_MASK
                    regs[fp + code[pc + 1]] = (regs[fp + code[pc + 2]].toInt() shl shift).toLong()
                    pc += 4
                }

                OP_I32_SHR_S -> {
                    val shift = regs[fp + code[pc + 3]].toInt() and I32_SHIFT_MASK
                    regs[fp + code[pc + 1]] = (regs[fp + code[pc + 2]].toInt() shr shift).toLong()
                    pc += 4
                }

                OP_I32_SHR_U -> {
                    val shift = regs[fp + code[pc + 3]].toInt() and I32_SHIFT_MASK
                    regs[fp + code[pc + 1]] = (regs[fp + code[pc + 2]].toInt() ushr shift).toLong()
                    pc += 4
                }

                OP_I64_ADD -> {
                    regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] + regs[fp + code[pc + 3]]
                    pc += 4
                }

                OP_I64_SUB -> {
                    regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] - regs[fp + code[pc + 3]]
                    pc += 4
                }

                OP_I64_MUL -> {
                    regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] * regs[fp + code[pc + 3]]
                    pc += 4
                }

                OP_I64_AND -> {
                    regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] and regs[fp + code[pc + 3]]
                    pc += 4
                }

                OP_I64_OR -> {
                    regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] or regs[fp + code[pc + 3]]
                    pc += 4
                }

                OP_I64_XOR -> {
                    regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] xor regs[fp + code[pc + 3]]
                    pc += 4
                }

                OP_I64_SHL -> {
                    val shift = regs[fp + code[pc + 3]].toInt() and I64_SHIFT_MASK
                    regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] shl shift
                    pc += 4
                }

                OP_I64_SHR_S -> {
                    val shift = regs[fp + code[pc + 3]].toInt() and I64_SHIFT_MASK
                    regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] shr shift
                    pc += 4
                }

                OP_I64_SHR_U -> {
                    val shift = regs[fp + code[pc + 3]].toInt() and I64_SHIFT_MASK
                    regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] ushr shift
                    pc += 4
                }

                // The hottest compare-and-branch forms; the rest are in [other]. Every branch of
                // this `when` is a constant, so that it compiles to one jump table.
                OP_BR_I32_COMPARE + COMPARE_LT_S -> {
                    pc = if (regs[fp + code[pc + 1]].toInt() < regs[fp + code[pc + 2]].toInt()) code[pc + 3] else pc + 4
                }

                OP_BR_I32_COMPARE + COMPARE_GE_S -> {
                    pc = if (regs[fp + code[pc + 1]].toInt() >= regs[fp + code[pc + 2]].toInt()) code[pc + 3] else pc + 4
                }

                OP_BR_I32_COMPARE + COMPARE_EQ -> {
                    pc = if (regs[fp + code[pc + 1]].toInt() == regs[fp + code[pc + 2]].toInt()) code[pc + 3] else pc + 4
                }

                OP_BR_I32_COMPARE + COMPARE_NE -> {
                    pc = if (regs[fp + code[pc + 1]].toInt() != regs[fp + code[pc + 2]].toInt()) code[pc + 3] else pc + 4
                }

                OP_BR_I32_COMPARE_IMM + COMPARE_LT_S -> {
                    pc = if (regs[fp + code[pc + 1]].toInt() < code[pc + 2]) code[pc + 3] else pc + 4
                }

                OP_BR_I32_COMPARE_IMM + COMPARE_GE_S -> {
                    pc = if (regs[fp + code[pc + 1]].toInt() >= code[pc + 2]) code[pc + 3] else pc + 4
                }

                OP_BR_I32_COMPARE_IMM + COMPARE_EQ -> {
                    pc = if (regs[fp + code[pc + 1]].toInt() == code[pc + 2]) code[pc + 3] else pc + 4
                }

                OP_BR_I32_COMPARE_IMM + COMPARE_NE -> {
                    pc = if (regs[fp + code[pc + 1]].toInt() != code[pc + 2]) code[pc + 3] else pc + 4
                }

                else -> {
                    pc = other(op, code, pc, regs, fp)
                }
            }
        }
    }

    /**
     * The comparisons, the other compare-and-branch forms, the other constant operand forms, the
     * interruption checkpoint, [vector] and [tableOrMemory]; returns the next pc.
     */
    private fun other(
        op: Int,
        code: IntArray,
        pc: Int,
        regs: LongArray,
        fp: Int,
    ): Int =
        when (op) {
            in OP_I32_COMPARE until OP_I64_COMPARE -> {
                val holds = compareI32(op - OP_I32_COMPARE, regs[fp + code[pc + 2]].toInt(), regs[fp + code[pc + 3]].toInt())
                regs[fp + code[pc + 1]] = if (holds) TRUE else FALSE
                pc + 4
            }

            in OP_I64_COMPARE until OP_BR_I32_COMPARE -> {
                val holds = compareI64(op - OP_I64_COMPARE, regs[fp + code[pc + 2]], regs[fp + code[pc + 3]])
                regs[fp + code[pc + 1]] = if (holds) TRUE else FALSE
                pc + 4
            }

            in OP_BR_I32_COMPARE until OP_BR_I64_COMPARE -> {
                val holds = compareI32(op - OP_BR_I32_COMPARE, regs[fp + code[pc + 1]].toInt(), regs[fp + code[pc + 2]].toInt())
                if (holds) code[pc + 3] else pc + 4
            }

            in OP_BR_I64_COMPARE until OP_BR_COMPARE_END -> {
                val holds = compareI64(op - OP_BR_I64_COMPARE, regs[fp + code[pc + 1]], regs[fp + code[pc + 2]])
                if (holds) code[pc + 3] else pc + 4
            }

            OP_I32_OR_IMM -> {
                regs[fp + code[pc + 1]] = (regs[fp + code[pc + 2]].toInt() or code[pc + 3]).toLong()
                pc + 4
            }

            OP_I32_XOR_IMM -> {
                regs[fp + code[pc + 1]] = (regs[fp + code[pc + 2]].toInt() xor code[pc + 3]).toLong()
                pc + 4
            }

            OP_I32_SHR_S_IMM -> {
                regs[fp + code[pc + 1]] = (regs[fp + code[pc + 2]].toInt() shr code[pc + 3]).toLong()
                pc + 4
            }

            OP_I64_MUL_IMM -> {
                regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] * code[pc + 3].toLong()
                pc + 4
            }

            OP_I64_AND_IMM -> {
                regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] and code[pc + 3].toLong()
                pc + 4
            }

            OP_I64_OR_IMM -> {
                regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] or code[pc + 3].toLong()
                pc + 4
            }

            OP_I64_XOR_IMM -> {
                regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] xor code[pc + 3].toLong()
                pc + 4
            }

            OP_I64_SHL_IMM -> {
                regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] shl code[pc + 3]
                pc + 4
            }

            OP_I64_SHR_S_IMM -> {
                regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] shr code[pc + 3]
                pc + 4
            }

            OP_I64_SHR_U_IMM -> {
                regs[fp + code[pc + 1]] = regs[fp + code[pc + 2]] ushr code[pc + 3]
                pc + 4
            }

            in OP_I32_COMPARE_IMM until OP_I64_COMPARE_IMM -> {
                val holds = compareI32(op - OP_I32_COMPARE_IMM, regs[fp + code[pc + 2]].toInt(), code[pc + 3])
                regs[fp + code[pc + 1]] = if (holds) TRUE else FALSE
                pc + 4
            }

            in OP_I64_COMPARE_IMM until OP_BR_I32_COMPARE_IMM -> {
                val holds = compareI64(op - OP_I64_COMPARE_IMM, regs[fp + code[pc + 2]], code[pc + 3].toLong())
                regs[fp + code[pc + 1]] = if (holds) TRUE else FALSE
                pc + 4
            }

            in OP_BR_I32_COMPARE_IMM until OP_BR_I64_COMPARE_IMM -> {
                val holds = compareI32(op - OP_BR_I32_COMPARE_IMM, regs[fp + code[pc + 1]].toInt(), code[pc + 2])
                if (holds) code[pc + 3] else pc + 4
            }

            in OP_BR_I64_COMPARE_IMM until OP_I32_STORE_IMM -> {
                val holds = compareI64(op - OP_BR_I64_COMPARE_IMM, regs[fp + code[pc + 1]], code[pc + 2].toLong())
                if (holds) code[pc + 3] else pc + 4
            }

            OP_I64_STORE_IMM -> {
                val memory = instance.memories[0]
                val at = address(regs[fp + code[pc + 1]], code[pc + 3], Long.SIZE_BYTES, memory)
                writeLittleEndian(memory.bytes, at, Long.SIZE_BYTES, code[pc + 2].toLong())
                pc + 4
            }

            OP_INTERRUPT -> {
                store.checkInterruption()
                pc + 1
            }

            in OP_VECTOR_MOVE until OPCODE_COUNT -> {
                vector(op, code, pc, fp)
                pc + 1 + operandCount(op)
            }

            else -> {
                tableOrMemory(op, code, pc, regs, fp)
                pc + 1 + operandCount(op)
            }
        }

    /** A vector instruction at [pc]; its operands follow it in [code]. */
    private fun vector(
        op: Int,
        code: IntArray,
        pc: Int,
        fp: Int,
    ) {
        val low = stack
        val high = high
        val first = fp + code[pc + 1]
        val second = fp + code[pc + 2]
        when (op) {
            OP_VECTOR_MOVE -> {
                low[first] = low[second]
                high[first] = high[second]
            }

            OP_VECTOR_CONST -> {
                low[first] = joined(code, pc + 2)
                high[first] = joined(code, pc + 4)
            }

            OP_VECTOR_SELECT -> {
                val chosen = if (low[fp + code[pc + 4]].toInt() != 0) second else fp + code[pc + 3]
                low[first] = low[chosen]
                high[first] = high[chosen]
            }

            OP_VECTOR_GLOBAL_GET -> {
                val global = instance.globals[code[pc + 2]]
                low[first] = global.slot
                high[first] = global.high
            }

            OP_VECTOR_GLOBAL_SET -> {
                val global = instance.globals[code[pc + 2]]
                global.slot = low[first]
                global.high = high[first]
            }

            OP_VECTOR_RESULTS -> {
                high.copyInto(high, fp, first, first + code[pc + 2])
            }

            OP_VECTOR -> {
                executeVector(VECTOR_OPS[code[pc + 5]], low, high, first, second, fp + code[pc + 3], fp + code[pc + 4])
            }

            OP_VECTOR_SHUFFLE -> {
                executeShuffle(low, high, first, second, fp + code[pc + 3], joined(code, pc + 4), joined(code, pc + 6))
            }

            OP_EXTRACT_LANE -> {
                val lane = LANE_OPS[code[pc + 4]]
                low[first] = laneSlot(lane, extractLane(low[second], high[second], lane.laneBits, code[pc + 3]))
            }

            OP_REPLACE_LANE -> {
                val lane = LANE_OPS[code[pc + 5]]
                replaceLane(low, high, first, second, lane.laneBits, code[pc + 4], low[fp + code[pc + 3]])
            }

            OP_VECTOR_LOAD -> {
                loadVector(VECTOR_LOAD_OPS[code[pc + 4]], first, low[second], code[pc + 3])
            }

            OP_VECTOR_STORE -> {
                val memory = memory
                val at = address(low[first], code[pc + 3], V128_BYTES, memory)
                writeLittleEndian(memory.bytes, at, Long.SIZE_BYTES, low[second])
                writeLittleEndian(memory.bytes, at + Long.SIZE_BYTES, Long.SIZE_BYTES, high[second])
            }

            OP_LOAD_LANE -> {
                val memory = memory
                val bytes = code[pc + 6]
                val at = address(low[second], code[pc + 4], bytes, memory)
                val value = readLittleEndian(memory.bytes, at, bytes)
                replaceLane(low, high, first, fp + code[pc + 3], bytes * BITS_PER_BYTE, code[pc + 5], value)
            }

            OP_STORE_LANE -> {
                val memory = memory
                val bytes = code[pc + 5]
                val at = address(low[first], code[pc + 3], bytes, memory)
                val value = extractLane(low[second], high[second], bytes * BITS_PER_BYTE, code[pc + 4])
                writeLittleEndian(memory.bytes, at, bytes, value)
            }
        }
    }

    private fun loadVector(
        op: VectorLoadOp,
        to: Int,
        address: Long,
        offset: Int,
    ) {
        val memory = memory
        val at = address(address, offset, op.bytes, memory)
        if (op == VectorLoadOp.V128Load) {
            stack[to] = readLittleEndian(memory.bytes, at, Long.SIZE_BYTES)
            high[to] = readLittleEndian(memory.bytes, at + Long.SIZE_BYTES, Long.SIZE_BYTES)
        } else {
            executeVectorLoad(op, stack, high, to, readLittleEndian(memory.bytes, at, op.bytes))
        }
    }

    private val memory: MemoryInstance get() = instance.memories[0]

    private fun load(
        op: LoadOp,
        regs: LongArray,
        fp: Int,
        destination: Int,
        address: Int,
        offset: Int,
    ) {
        val memory = memory
        val at = address(regs[fp + address], offset, op.bytes, memory)
        val raw = readLittleEndian(memory.bytes, at, op.bytes)
        regs[fp + destination] =
            when (op) {
                LoadOp.I32Load, LoadOp.F32Load, LoadOp.I64Load32S -> raw.toInt().toLong()
                LoadOp.I64Load, LoadOp.F64Load, LoadOp.I64Load32U -> raw
                LoadOp.I32Load8S, LoadOp.I64Load8S -> raw.toByte().toLong()
                LoadOp.I32Load16S, LoadOp.I64Load16S -> raw.toShort().toLong()
                LoadOp.I32Load8U, LoadOp.I32Load16U, LoadOp.I64Load8U, LoadOp.I64Load16U -> raw
            }
    }

    private fun store(
        op: StoreOp,
        address: Long,
        value: Long,
        offset: Int,
    ) {
        val memory = memory
        val at = address(address, offset, op.bytes, memory)
        writeLittleEndian(memory.bytes, at, op.bytes, value)
    }

    /** A table, reference or bulk memory instruction at [pc]; its operands follow it in [code]. */
    private fun tableOrMemory(
        op: Int,
        code: IntArray,
        pc: Int,
        regs: LongArray,
        fp: Int,
    ) {
        val first = if (operandCount(op) > 0) code[pc + 1] else 0
        val second = if (operandCount(op) > 1) code[pc + 2] else 0
        val third = if (operandCount(op) > 2) code[pc + 3] else 0
        when (op) {
            OP_REF_NULL -> {
                regs[fp + first] = NULL_REFERENCE
            }

            OP_REF_IS_NULL -> {
                regs[fp + first] = if (regs[fp + second] == NULL_REFERENCE) TRUE else FALSE
            }

            OP_REF_FUNC -> {
                regs[fp + first] = instance.functions[second].address.toLong()
            }

            OP_TABLE_GET -> {
                val table = instance.tables[third]
                val index = regs[fp + second].toInt()
                if (index.toUnsignedLong() >= table.elements.size) throw Trap(TrapKind.TableOutOfBounds)
                regs[fp + first] = table.elements[index]
            }

            OP_TABLE_SET -> {
                val table = instance.tables[third]
                val index = regs[fp + first].toInt()
                if (index.toUnsignedLong() >= table.elements.size) throw Trap(TrapKind.TableOutOfBounds)
                table.elements[index] = regs[fp + second]
            }

            OP_TABLE_SIZE -> {
                regs[fp + first] = instance.tables[second].elements.size.toLong()
            }

            OP_TABLE_GROW -> {
                val delta = regs[fp + third].toInt().toUnsignedLong()
                regs[fp + first] = instance.tables[code[pc + 4]].grow(delta, regs[fp + second]).toLong()
            }

            OP_TABLE_FILL -> {
                val table = instance.tables[code[pc + 4]]
                val start = regs[fp + first].toInt()
                val count = regs[fp + third].toInt()
                if (outOfRange(start, count, table.elements.size)) throw Trap(TrapKind.TableOutOfBounds)
                table.elements.fill(regs[fp + second], start, start + count)
            }

            OP_TABLE_COPY -> {
                val destination = instance.tables[code[pc + 4]]
                val source = instance.tables[code[pc + 5]]
                val to = regs[fp + first].toInt()
                val from = regs[fp + second].toInt()
                val count = regs[fp + third].toInt()
                if (outOfRange(from, count, source.elements.size) || outOfRange(to, count, destination.elements.size)) {
                    throw Trap(TrapKind.TableOutOfBounds)
                }
                source.elements.copyInto(destination.elements, to, from, from + count)
            }

            OP_TABLE_INIT -> {
                val segment = instance.elements[code[pc + 4]] ?: EMPTY_SEGMENT
                val table = instance.tables[code[pc + 5]]
                initTable(table, segment, regs[fp + first].toInt(), regs[fp + second].toInt(), regs[fp + third].toInt())
            }

            OP_ELEM_DROP -> {
                instance.elements[first] = null
            }

            OP_MEMORY_SIZE -> {
                regs[fp + first] = memory.pages.toLong()
            }

            OP_MEMORY_GROW -> {
                regs[fp + first] = memory.grow(regs[fp + second].toInt().toUnsignedLong()).toLong()
            }

            OP_MEMORY_FILL -> {
                val memory = memory
                val start = regs[fp + first].toInt()
                val count = regs[fp + third].toInt()
                if (outOfRange(start, count, memory.bytes.size)) throw Trap(TrapKind.MemoryOutOfBounds)
                memory.bytes.fill(regs[fp + second].toInt().toByte(), start, start + count)
            }

            OP_MEMORY_COPY -> {
                val memory = memory
                val to = regs[fp + first].toInt()
                val from = regs[fp + second].toInt()
                val count = regs[fp + third].toInt()
                if (outOfRange(from, count, memory.bytes.size) || outOfRange(to, count, memory.bytes.size)) {
                    throw Trap(TrapKind.MemoryOutOfBounds)
                }
                memory.bytes.copyInto(memory.bytes, to, from, from + count)
            }

            OP_MEMORY_INIT -> {
                val data = instance.data[code[pc + 4]] ?: EMPTY_DATA
                initMemory(memory, data, regs[fp + first].toInt(), regs[fp + second].toInt(), regs[fp + third].toInt())
            }

            OP_DATA_DROP -> {
                instance.data[first] = null
            }

            else -> {
                throw IllegalStateException("unknown internal opcode ${opcodeName(op)}")
            }
        }
    }
}

/** The 64-bit number that [code] holds at [at], low 32 bits first. */
private fun joined(
    code: IntArray,
    at: Int,
): Long = code[at].toUnsignedLong() or (code[at + 1].toLong() shl Int.SIZE_BITS)

/** The effective address of an access of [bytes] bytes at [base] plus [offset], both unsigned; traps when it is out of bounds. */
private fun address(
    base: Long,
    offset: Int,
    bytes: Int,
    memory: MemoryInstance,
): Int {
    val effective = base.toInt().toUnsignedLong() + offset.toUnsignedLong()
    if (effective + bytes > memory.bytes.size) throw Trap(TrapKind.MemoryOutOfBounds)
    return effective.toInt()
}

private fun readInt(
    bytes: ByteArray,
    at: Int,
): Int =
    (bytes[at].toInt() and BYTE_MASK) or
        ((bytes[at + 1].toInt() and BYTE_MASK) shl SECOND_BYTE_SHIFT) or
        ((bytes[at + 2].toInt() and BYTE_MASK) shl THIRD_BYTE_SHIFT) or
        ((bytes[at + 3].toInt() and BYTE_MASK) shl FOURTH_BYTE_SHIFT)

/** Reads [count] bytes (at most 8) at [at] as a little-endian unsigned number. */
private fun readLittleEndian(
    bytes: ByteArray,
    at: Int,
    count: Int,
): Long {
    var value = 0L
    for (index in count - 1 downTo 0) {
        value = (value shl BITS_PER_BYTE) or (bytes[at + index].toInt() and BYTE_MASK).toLong()
    }
    return value
}

/** Writes the low [count] bytes of [value] at [at], little-endian. */
private fun writeLittleEndian(
    bytes: ByteArray,
    at: Int,
    count: Int,
    value: Long,
) {
    for (index in 0 until count) bytes[at + index] = (value ushr (index * BITS_PER_BYTE)).toByte()
}

/** Integer comparison number [comparison] (see [COMPARE_EQ]) of two i32 values. */
private fun compareI32(
    comparison: Int,
    a: Int,
    b: Int,
): Boolean =
    when (comparison) {
        COMPARE_EQ -> a == b
        COMPARE_NE -> a != b
        COMPARE_LT_S -> a < b
        COMPARE_LT_U -> a.toUInt() < b.toUInt()
        COMPARE_GT_S -> a > b
        COMPARE_GT_U -> a.toUInt() > b.toUInt()
        COMPARE_LE_S -> a <= b
        COMPARE_LE_U -> a.toUInt() <= b.toUInt()
        COMPARE_GE_S -> a >= b
        else -> a.toUInt() >= b.toUInt()
    }

/** Integer comparison number [comparison] (see [COMPARE_EQ]) of two i64 values. */
private fun compareI64(
    comparison: Int,
    a: Long,
    b: Long,
): Boolean =
    when (comparison) {
        COMPARE_EQ -> a == b
        COMPARE_NE -> a != b
        COMPARE_LT_S -> a < b
        COMPARE_LT_U -> a.toULong() < b.toULong()
        COMPARE_GT_S -> a > b
        COMPARE_GT_U -> a.toULong() > b.toULong()
        COMPARE_LE_S -> a <= b
        COMPARE_LE_U -> a.toULong() <= b.toULong()
        COMPARE_GE_S -> a >= b
        else -> a.toULong() >= b.toULong()
    }
