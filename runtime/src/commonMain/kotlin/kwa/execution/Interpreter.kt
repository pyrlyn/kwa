package kwa.execution

import kwa.module.LoadOp
import kwa.module.StoreOp

/** The value stack starts this small and doubles on demand. */
private const val INITIAL_STACK_SLOTS = 1024

/**
 * The most value slots (locals and operands of every active frame) one invocation may use: 4 Mi
 * slots, 32 MiB. A frame that does not fit traps with "call stack exhausted".
 */
internal const val MAX_STACK_SLOTS = 1 shl 22

private const val INITIAL_FRAMES = 64

/** The most nested calls of guest functions in one invocation. */
internal const val MAX_CALL_DEPTH = 100_000

private const val INITIAL_LABELS = 256
private const val GROWTH_FACTOR = 2

private const val BYTE_MASK = 0xFF
private const val BITS_PER_BYTE = 8

private val EMPTY_SEGMENT = LongArray(0)
private val EMPTY_DATA = ByteArray(0)

/**
 * Runs guest code. One interpreter serves one invocation from the host: it owns the value stack,
 * the label stack and the call stack of that invocation, and guest-to-guest calls stay inside its
 * loop instead of recursing on the native stack. A host function that calls back into the store
 * starts a new interpreter.
 *
 * Every frame keeps its locals at the bottom of its part of the value stack (parameters first),
 * then its operands. A label records the operand height its branch restores, how many values the
 * branch carries and where it continues.
 */
internal class Interpreter(
    private val store: Store,
) {
    private var stack = LongArray(INITIAL_STACK_SLOTS)
    private var sp = 0

    private var labelHeight = IntArray(INITIAL_LABELS)
    private var labelArity = IntArray(INITIAL_LABELS)
    private var labelTarget = IntArray(INITIAL_LABELS)
    private var labelTop = 0

    // The caller's state, saved by each call.
    private var frameFunction = arrayOfNulls<WasmFunction>(INITIAL_FRAMES)
    private var framePc = IntArray(INITIAL_FRAMES)
    private var frameLocals = IntArray(INITIAL_FRAMES)
    private var frameLabels = IntArray(INITIAL_FRAMES)
    private var frameTop = 0

    // The running frame.
    private var function: WasmFunction? = null
    private lateinit var compiled: CompiledFunction
    private lateinit var instance: ModuleInstance
    private var locals = 0

    fun run(
        entry: WasmFunction,
        arguments: LongArray,
    ): LongArray {
        ensureStack(arguments.size.toLong())
        arguments.copyInto(stack)
        sp = arguments.size
        enter(entry, 0)
        execute()
        return stack.copyOf(entry.type.results.size)
    }

    private fun ensureStack(needed: Long) {
        if (needed > MAX_STACK_SLOTS) throw Trap(TrapKind.CallStackExhausted, "the value stack is full")
        if (needed > stack.size) {
            stack =
                stack.copyOf(
                    maxOf(needed, stack.size.toLong() * GROWTH_FACTOR).coerceAtMost(MAX_STACK_SLOTS.toLong()).toInt(),
                )
        }
    }

    private fun ensureLabels(needed: Int) {
        if (needed <= labelHeight.size) return
        val size = maxOf(needed, labelHeight.size * GROWTH_FACTOR)
        labelHeight = labelHeight.copyOf(size)
        labelArity = labelArity.copyOf(size)
        labelTarget = labelTarget.copyOf(size)
    }

    private fun pushLabel(
        height: Int,
        arity: Int,
        target: Int,
    ) {
        labelHeight[labelTop] = height
        labelArity[labelTop] = arity
        labelTarget[labelTop] = target
        labelTop++
    }

    /** Calls [callee], whose arguments are on top of the stack; the caller resumes at [returnPc]. */
    private fun enter(
        callee: WasmFunction,
        returnPc: Int,
    ) {
        if (frameTop ==
            MAX_CALL_DEPTH
        ) {
            throw Trap(TrapKind.CallStackExhausted, "more than $MAX_CALL_DEPTH nested calls")
        }
        val code = callee.code
        val base = sp - code.parameterCount
        ensureStack(sp.toLong() + code.localDefaults.size + code.maxOperands)
        code.localDefaults.copyInto(stack, sp)
        sp += code.localDefaults.size

        if (frameTop == frameFunction.size) {
            val size = frameTop * GROWTH_FACTOR
            frameFunction = frameFunction.copyOf(size)
            framePc = framePc.copyOf(size)
            frameLocals = frameLocals.copyOf(size)
            frameLabels = frameLabels.copyOf(size)
        }
        frameFunction[frameTop] = function
        framePc[frameTop] = returnPc
        frameLocals[frameTop] = locals
        frameLabels[frameTop] = labelTop
        frameTop++

        ensureLabels(labelTop + code.maxLabels)
        pushLabel(sp, code.resultCount, code.returnPosition)
        function = callee
        compiled = code
        instance = callee.instance
        locals = base
    }

    /** Pops the running frame; false when it was the entry frame. Results go where its locals were. */
    private fun leave(): Boolean {
        val results = compiled.resultCount
        stack.copyInto(stack, locals, sp - results, sp)
        sp = locals + results
        frameTop--
        labelTop = frameLabels[frameTop]
        locals = frameLocals[frameTop]
        val caller = frameFunction[frameTop] ?: return false
        frameFunction[frameTop] = null
        function = caller
        compiled = caller.code
        instance = caller.instance
        return true
    }

    /** Takes the branch to the label [depth] levels out and returns where execution continues. */
    private fun branch(depth: Int): Int {
        val label = labelTop - 1 - depth
        val arity = labelArity[label]
        val height = labelHeight[label]
        if (arity != 0) stack.copyInto(stack, height, sp - arity, sp)
        sp = height + arity
        labelTop = label
        return labelTarget[label]
    }

    private fun pop(): Long = stack[--sp]

    private fun popInt(): Int = stack[--sp].toInt()

    private fun push(value: Long) {
        stack[sp++] = value
    }

    /**
     * Calls [callee] from the running frame, resuming at [returnPc]. Returns where execution
     * continues: the start of a guest function, or [returnPc] after a host function.
     */
    private fun call(
        callee: FunctionInstance,
        returnPc: Int,
    ): Int =
        when (callee) {
            is WasmFunction -> {
                enter(callee, returnPc)
                0
            }

            is HostFunction -> {
                val count = callee.type.parameters.size
                val arguments = stack.copyOfRange(sp - count, sp)
                sp -= count
                val results = store.callHost(callee, arguments)
                results.copyInto(stack, sp)
                sp += results.size
                returnPc
            }
        }

    private fun execute() {
        var code = compiled.code
        var pc = 0
        while (true) {
            val op = code[pc]
            when (op) {
                OP_UNREACHABLE -> {
                    throw Trap(TrapKind.Unreachable)
                }

                OP_BLOCK -> {
                    pushLabel(sp - code[pc + 1], code[pc + 2], code[pc + 3])
                    pc += 4
                }

                OP_LOOP -> {
                    val parameters = code[pc + 1]
                    pushLabel(sp - parameters, parameters, pc)
                    pc += 2
                }

                OP_IF -> {
                    val parameters = code[pc + 1]
                    val results = code[pc + 2]
                    val elseStart = code[pc + 3]
                    val afterEnd = code[pc + 4]
                    if (popInt() != 0) {
                        pushLabel(sp - parameters, results, afterEnd)
                        pc += 5
                    } else if (elseStart != NO_ELSE) {
                        pushLabel(sp - parameters, results, afterEnd)
                        pc = elseStart
                    } else {
                        pc = afterEnd
                    }
                }

                OP_ELSE -> {
                    labelTop--
                    pc = code[pc + 1]
                }

                OP_END -> {
                    labelTop--
                    pc++
                }

                OP_BR -> {
                    pc = branch(code[pc + 1])
                }

                OP_BR_IF -> {
                    pc = if (popInt() != 0) branch(code[pc + 1]) else pc + 2
                }

                OP_BR_TABLE -> {
                    val count = code[pc + 1]
                    val index = popInt()
                    val slot = if (index.toUnsignedLong() < count) index else count
                    pc = branch(code[pc + 2 + slot])
                }

                OP_RETURN -> {
                    if (!leave()) return
                    pc = framePc[frameTop]
                    code = compiled.code
                }

                OP_CALL -> {
                    pc = call(instance.functions[code[pc + 1]], pc + 2)
                    code = compiled.code
                }

                OP_CALL_INDIRECT -> {
                    val expected = instance.module.types[code[pc + 1]]
                    val table = instance.tables[code[pc + 2]]
                    val index = popInt()
                    if (index.toUnsignedLong() >= table.elements.size) throw Trap(TrapKind.UndefinedElement)
                    val reference = table.elements[index]
                    if (reference == NULL_REFERENCE) throw Trap(TrapKind.UninitializedElement)
                    val callee = store.functions[reference.toInt()]
                    if (callee.type != expected) throw Trap(TrapKind.IndirectCallTypeMismatch)
                    pc = call(callee, pc + 3)
                    code = compiled.code
                }

                OP_REF_NULL -> {
                    push(NULL_REFERENCE)
                    pc++
                }

                OP_REF_IS_NULL -> {
                    stack[sp - 1] = if (stack[sp - 1] == NULL_REFERENCE) 1L else 0L
                    pc++
                }

                OP_REF_FUNC -> {
                    push(instance.functions[code[pc + 1]].address.toLong())
                    pc += 2
                }

                OP_DROP -> {
                    sp--
                    pc++
                }

                OP_SELECT -> {
                    val condition = popInt()
                    val second = pop()
                    if (condition == 0) stack[sp - 1] = second
                    pc++
                }

                OP_LOCAL_GET -> {
                    push(stack[locals + code[pc + 1]])
                    pc += 2
                }

                OP_LOCAL_SET -> {
                    stack[locals + code[pc + 1]] = pop()
                    pc += 2
                }

                OP_LOCAL_TEE -> {
                    stack[locals + code[pc + 1]] = stack[sp - 1]
                    pc += 2
                }

                OP_GLOBAL_GET -> {
                    push(instance.globals[code[pc + 1]].slot)
                    pc += 2
                }

                OP_GLOBAL_SET -> {
                    instance.globals[code[pc + 1]].slot = pop()
                    pc += 2
                }

                OP_I32_CONST -> {
                    push(code[pc + 1].toLong())
                    pc += 2
                }

                OP_I64_CONST -> {
                    push(compiled.constants[code[pc + 1]])
                    pc += 2
                }

                else -> {
                    when {
                        op >= OP_NUMERIC -> numeric(op)
                        op >= OP_STORE -> store(STORE_OPS[op - OP_STORE], code[pc + 1])
                        op >= OP_LOAD -> load(LOAD_OPS[op - OP_LOAD], code[pc + 1])
                        else -> tableOrMemory(op, code, pc)
                    }
                    pc += width(op)
                }
            }
        }
    }

    /** The size, immediates included, of an instruction that does not change the control flow. */
    private fun width(op: Int): Int =
        when (op) {
            OP_TABLE_INIT, OP_TABLE_COPY -> THREE_WORDS
            OP_MEMORY_SIZE, OP_MEMORY_GROW, OP_MEMORY_COPY, OP_MEMORY_FILL -> 1
            else -> if (op >= OP_NUMERIC) 1 else 2
        }

    private fun numeric(op: Int) {
        val operator = NUMERIC_OPS[op - OP_NUMERIC]
        if (operator.operandCount == 1) {
            stack[sp - 1] = unary(operator, stack[sp - 1])
        } else {
            val b = pop()
            stack[sp - 1] = binary(operator, stack[sp - 1], b)
        }
    }

    private val memory: MemoryInstance get() = instance.memories[0]

    /** The address of an access of [bytes] bytes, popped from the stack and offset; traps when it is out of bounds. */
    private fun address(
        offset: Int,
        bytes: Int,
        memory: MemoryInstance,
    ): Int {
        val effective = popInt().toUnsignedLong() + offset.toUnsignedLong()
        if (effective + bytes > memory.bytes.size) throw Trap(TrapKind.MemoryOutOfBounds)
        return effective.toInt()
    }

    private fun load(
        op: LoadOp,
        offset: Int,
    ) {
        val memory = memory
        val at = address(offset, op.bytes, memory)
        val raw = readLittleEndian(memory.bytes, at, op.bytes)
        push(
            when (op) {
                LoadOp.I32Load, LoadOp.F32Load, LoadOp.I64Load32S -> raw.toInt().toLong()
                LoadOp.I64Load, LoadOp.F64Load, LoadOp.I64Load32U -> raw
                LoadOp.I32Load8S, LoadOp.I64Load8S -> raw.toByte().toLong()
                LoadOp.I32Load16S, LoadOp.I64Load16S -> raw.toShort().toLong()
                LoadOp.I32Load8U, LoadOp.I32Load16U, LoadOp.I64Load8U, LoadOp.I64Load16U -> raw
            },
        )
    }

    private fun store(
        op: StoreOp,
        offset: Int,
    ) {
        val value = pop()
        val memory = memory
        val at = address(offset, op.bytes, memory)
        val bytes = memory.bytes
        for (index in 0 until op.bytes) bytes[at + index] = (value ushr (index * BITS_PER_BYTE)).toByte()
    }

    /** A table or bulk memory instruction at [pc]; its immediates, if any, follow it in [code]. */
    private fun tableOrMemory(
        op: Int,
        code: IntArray,
        pc: Int,
    ) {
        val first = if (width(op) > 1) code[pc + 1] else 0
        val second = if (width(op) > 2) code[pc + 2] else 0
        when (op) {
            OP_TABLE_GET -> {
                val table = instance.tables[first]
                val index = popInt()
                if (index.toUnsignedLong() >= table.elements.size) throw Trap(TrapKind.TableOutOfBounds)
                push(table.elements[index])
            }

            OP_TABLE_SET -> {
                val table = instance.tables[first]
                val value = pop()
                val index = popInt()
                if (index.toUnsignedLong() >= table.elements.size) throw Trap(TrapKind.TableOutOfBounds)
                table.elements[index] = value
            }

            OP_TABLE_SIZE -> {
                push(
                    instance.tables[first]
                        .elements.size
                        .toLong(),
                )
            }

            OP_TABLE_GROW -> {
                val delta = popInt().toUnsignedLong()
                val initial = pop()
                push(instance.tables[first].grow(delta, initial).toLong())
            }

            OP_TABLE_FILL -> {
                val table = instance.tables[first]
                val count = popInt()
                val value = pop()
                val start = popInt()
                if (outOfRange(start, count, table.elements.size)) throw Trap(TrapKind.TableOutOfBounds)
                table.elements.fill(value, start, start + count)
            }

            OP_TABLE_COPY -> {
                val destination = instance.tables[first]
                val source = instance.tables[second]
                val count = popInt()
                val from = popInt()
                val to = popInt()
                if (outOfRange(from, count, source.elements.size) || outOfRange(to, count, destination.elements.size)) {
                    throw Trap(TrapKind.TableOutOfBounds)
                }
                source.elements.copyInto(destination.elements, to, from, from + count)
            }

            OP_TABLE_INIT -> {
                val count = popInt()
                val from = popInt()
                val to = popInt()
                initTable(instance.tables[second], instance.elements[first] ?: EMPTY_SEGMENT, to, from, count)
            }

            OP_ELEM_DROP -> {
                instance.elements[first] = null
            }

            OP_MEMORY_SIZE -> {
                push(memory.pages.toLong())
            }

            OP_MEMORY_GROW -> {
                push(memory.grow(popInt().toUnsignedLong()).toLong())
            }

            OP_MEMORY_FILL -> {
                val memory = memory
                val count = popInt()
                val value = popInt().toByte()
                val start = popInt()
                if (outOfRange(start, count, memory.bytes.size)) throw Trap(TrapKind.MemoryOutOfBounds)
                memory.bytes.fill(value, start, start + count)
            }

            OP_MEMORY_COPY -> {
                val memory = memory
                val count = popInt()
                val from = popInt()
                val to = popInt()
                if (outOfRange(from, count, memory.bytes.size) || outOfRange(to, count, memory.bytes.size)) {
                    throw Trap(TrapKind.MemoryOutOfBounds)
                }
                memory.bytes.copyInto(memory.bytes, to, from, from + count)
            }

            OP_MEMORY_INIT -> {
                val count = popInt()
                val from = popInt()
                val to = popInt()
                initMemory(memory, instance.data[first] ?: EMPTY_DATA, to, from, count)
            }

            OP_DATA_DROP -> {
                instance.data[first] = null
            }

            else -> {
                throw IllegalStateException("unknown internal opcode $op")
            }
        }
    }

    private companion object {
        const val THREE_WORDS = 3
    }
}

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
