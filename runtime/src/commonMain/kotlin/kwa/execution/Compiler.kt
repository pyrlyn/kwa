package kwa.execution

import kwa.module.BlockType
import kwa.module.FunctionBody
import kwa.module.FunctionType
import kwa.module.Instruction
import kwa.module.LoadOp
import kwa.module.Module
import kwa.module.NumericOp
import kwa.module.StoreOp

// The interpreter's code: a flat IntArray of opcodes, each followed by its immediates. Branch
// targets are resolved to code positions, so the interpreter never scans for a matching `end`.
// 64-bit constants live in a side pool and the code holds their index.

internal const val OP_UNREACHABLE = 0

/** `block params results after-end` */
internal const val OP_BLOCK = 1

/** `loop params` */
internal const val OP_LOOP = 2

/** `if params results else-start after-end`; else-start is [NO_ELSE] when there is no `else`. */
internal const val OP_IF = 3

/** `else after-end`: reached at the end of the `then` branch. */
internal const val OP_ELSE = 4
internal const val OP_END = 5

/** `br depth` */
internal const val OP_BR = 6
internal const val OP_BR_IF = 7

/** `br_table count depth... default` */
internal const val OP_BR_TABLE = 8
internal const val OP_RETURN = 9

/** `call function` */
internal const val OP_CALL = 10

/** `call_indirect type table` */
internal const val OP_CALL_INDIRECT = 11
internal const val OP_REF_NULL = 12
internal const val OP_REF_IS_NULL = 13

/** `ref.func function` */
internal const val OP_REF_FUNC = 14
internal const val OP_DROP = 15
internal const val OP_SELECT = 16
internal const val OP_LOCAL_GET = 17
internal const val OP_LOCAL_SET = 18
internal const val OP_LOCAL_TEE = 19
internal const val OP_GLOBAL_GET = 20
internal const val OP_GLOBAL_SET = 21
internal const val OP_TABLE_GET = 22
internal const val OP_TABLE_SET = 23

/** `table.init element table` */
internal const val OP_TABLE_INIT = 24
internal const val OP_ELEM_DROP = 25

/** `table.copy destination source` */
internal const val OP_TABLE_COPY = 26
internal const val OP_TABLE_GROW = 27
internal const val OP_TABLE_SIZE = 28
internal const val OP_TABLE_FILL = 29
internal const val OP_MEMORY_SIZE = 30
internal const val OP_MEMORY_GROW = 31
internal const val OP_MEMORY_INIT = 32
internal const val OP_DATA_DROP = 33
internal const val OP_MEMORY_COPY = 34
internal const val OP_MEMORY_FILL = 35
internal const val OP_I32_CONST = 36

/** `i64.const pool-index`; f64 constants use it too, by their bits. */
internal const val OP_I64_CONST = 37

/** `load offset`, opcode `OP_LOAD + LoadOp.ordinal`. */
internal const val OP_LOAD = 64

/** `store offset`, opcode `OP_STORE + StoreOp.ordinal`. */
internal const val OP_STORE = 96

/** Numeric operators, opcode `OP_NUMERIC + NumericOp.ordinal`. */
internal const val OP_NUMERIC = 128

internal const val NO_ELSE = -1

/** A function body, ready for the interpreter. */
internal class CompiledFunction(
    val code: IntArray,
    val constants: LongArray,
    val parameterCount: Int,
    val resultCount: Int,
    /** The initial slots of the locals that are not parameters: zero, or a null reference. */
    val localDefaults: LongArray,
    /** An upper bound on the operand stack height above the locals. */
    val maxOperands: Int,
    /** An upper bound on the labels open at once, the function's own label included. */
    val maxLabels: Int,
    /** Where the final `return` is, which is also the target of a branch to the function label. */
    val returnPosition: Int,
)

/** Compiles one validated function body. */
internal fun compileFunction(
    module: Module,
    type: FunctionType,
    body: FunctionBody,
): CompiledFunction = FunctionCompiler(module).compile(type, body)

private class FunctionCompiler(
    private val module: Module,
) {
    private var code = IntArray(INITIAL_CODE_SIZE)
    private var size = 0
    private val constants = ArrayList<Long>()
    private val constantIndex = HashMap<Long, Int>()

    private fun emit(value: Int) {
        if (size == code.size) code = code.copyOf(size * CODE_GROWTH_FACTOR)
        code[size++] = value
    }

    private fun constant(value: Long): Int =
        constantIndex.getOrPut(value) {
            constants.add(value).let {
                constants.size -
                    1
            }
        }

    private fun arity(type: BlockType): Pair<Int, Int> =
        when (type) {
            BlockType.Empty -> 0 to 0
            is BlockType.Value -> 0 to 1
            is BlockType.Function -> module.types[type.typeIndex.toInt()].let { it.parameters.size to it.results.size }
        }

    fun compile(
        type: FunctionType,
        body: FunctionBody,
    ): CompiledFunction {
        // Positions of immediates to patch when the matching `else` or `end` is reached.
        val elseSlots = ArrayList<Int>()
        val endSlots = ArrayList<IntArray>()
        var maxOperands = 0
        var maxLabels = 1
        for (instruction in body.instructions) {
            maxOperands += pushes(instruction)
            when (instruction) {
                Instruction.Unreachable -> {
                    emit(OP_UNREACHABLE)
                }

                Instruction.Nop -> {
                    // Nothing to execute.
                }

                is Instruction.Block -> {
                    val (parameters, results) = arity(instruction.type)
                    emit(OP_BLOCK)
                    emit(parameters)
                    emit(results)
                    endSlots += intArrayOf(size)
                    elseSlots += NO_ELSE
                    emit(0)
                    maxLabels++
                }

                is Instruction.Loop -> {
                    emit(OP_LOOP)
                    emit(arity(instruction.type).first)
                    endSlots += IntArray(0)
                    elseSlots += NO_ELSE
                    maxLabels++
                }

                is Instruction.If -> {
                    val (parameters, results) = arity(instruction.type)
                    emit(OP_IF)
                    emit(parameters)
                    emit(results)
                    elseSlots += size
                    emit(NO_ELSE)
                    endSlots += intArrayOf(size)
                    emit(0)
                    maxLabels++
                }

                Instruction.Else -> {
                    emit(OP_ELSE)
                    endSlots[endSlots.lastIndex] = endSlots.last() + size
                    emit(0)
                    code[elseSlots.last()] = size
                }

                Instruction.End -> {
                    emit(OP_END)
                    for (slot in endSlots.removeAt(endSlots.lastIndex)) code[slot] = size
                    elseSlots.removeAt(elseSlots.lastIndex)
                }

                is Instruction.Br -> {
                    emit2(OP_BR, instruction.label.toInt())
                }

                is Instruction.BrIf -> {
                    emit2(OP_BR_IF, instruction.label.toInt())
                }

                is Instruction.BrTable -> {
                    emit2(OP_BR_TABLE, instruction.labels.size)
                    instruction.labels.forEach { emit(it.toInt()) }
                    emit(instruction.default.toInt())
                }

                Instruction.Return -> {
                    emit(OP_RETURN)
                }

                is Instruction.Call -> {
                    emit2(OP_CALL, instruction.function.toInt())
                }

                is Instruction.CallIndirect -> {
                    emit2(OP_CALL_INDIRECT, instruction.type.toInt())
                    emit(instruction.table.toInt())
                }

                is Instruction.RefNull -> {
                    emit(OP_REF_NULL)
                }

                Instruction.RefIsNull -> {
                    emit(OP_REF_IS_NULL)
                }

                is Instruction.RefFunc -> {
                    emit2(OP_REF_FUNC, instruction.function.toInt())
                }

                Instruction.Drop -> {
                    emit(OP_DROP)
                }

                Instruction.Select, is Instruction.SelectTyped -> {
                    emit(OP_SELECT)
                }

                is Instruction.LocalGet -> {
                    emit2(OP_LOCAL_GET, instruction.local.toInt())
                }

                is Instruction.LocalSet -> {
                    emit2(OP_LOCAL_SET, instruction.local.toInt())
                }

                is Instruction.LocalTee -> {
                    emit2(OP_LOCAL_TEE, instruction.local.toInt())
                }

                is Instruction.GlobalGet -> {
                    emit2(OP_GLOBAL_GET, instruction.global.toInt())
                }

                is Instruction.GlobalSet -> {
                    emit2(OP_GLOBAL_SET, instruction.global.toInt())
                }

                is Instruction.TableGet -> {
                    emit2(OP_TABLE_GET, instruction.table.toInt())
                }

                is Instruction.TableSet -> {
                    emit2(OP_TABLE_SET, instruction.table.toInt())
                }

                is Instruction.TableInit -> {
                    emit2(OP_TABLE_INIT, instruction.element.toInt())
                    emit(instruction.table.toInt())
                }

                is Instruction.ElemDrop -> {
                    emit2(OP_ELEM_DROP, instruction.element.toInt())
                }

                is Instruction.TableCopy -> {
                    emit2(OP_TABLE_COPY, instruction.destination.toInt())
                    emit(instruction.source.toInt())
                }

                is Instruction.TableGrow -> {
                    emit2(OP_TABLE_GROW, instruction.table.toInt())
                }

                is Instruction.TableSize -> {
                    emit2(OP_TABLE_SIZE, instruction.table.toInt())
                }

                is Instruction.TableFill -> {
                    emit2(OP_TABLE_FILL, instruction.table.toInt())
                }

                is Instruction.Load -> {
                    emit2(OP_LOAD + instruction.op.ordinal, instruction.offset.toInt())
                }

                is Instruction.Store -> {
                    emit2(OP_STORE + instruction.op.ordinal, instruction.offset.toInt())
                }

                Instruction.MemorySize -> {
                    emit(OP_MEMORY_SIZE)
                }

                Instruction.MemoryGrow -> {
                    emit(OP_MEMORY_GROW)
                }

                is Instruction.MemoryInit -> {
                    emit2(OP_MEMORY_INIT, instruction.data.toInt())
                }

                is Instruction.DataDrop -> {
                    emit2(OP_DATA_DROP, instruction.data.toInt())
                }

                Instruction.MemoryCopy -> {
                    emit(OP_MEMORY_COPY)
                }

                Instruction.MemoryFill -> {
                    emit(OP_MEMORY_FILL)
                }

                is Instruction.I32Const -> {
                    emit2(OP_I32_CONST, instruction.value)
                }

                is Instruction.I64Const -> {
                    emit2(OP_I64_CONST, constant(instruction.value))
                }

                is Instruction.F32Const -> {
                    emit2(OP_I32_CONST, instruction.bits)
                }

                is Instruction.F64Const -> {
                    emit2(OP_I64_CONST, constant(instruction.bits))
                }

                is Instruction.Numeric -> {
                    emit(OP_NUMERIC + instruction.op.ordinal)
                }
            }
        }
        val returnPosition = size
        emit(OP_RETURN)

        val locals = body.locals.flatMap { group -> List(group.count.toInt()) { group.type } }
        return CompiledFunction(
            code = code.copyOf(size),
            constants = constants.toLongArray(),
            parameterCount = type.parameters.size,
            resultCount = type.results.size,
            localDefaults = LongArray(locals.size) { if (locals[it].isReference) NULL_REFERENCE else 0L },
            maxOperands = maxOperands + type.results.size,
            maxLabels = maxLabels,
            returnPosition = returnPosition,
        )
    }

    private fun emit2(
        op: Int,
        immediate: Int,
    ) {
        emit(op)
        emit(immediate)
    }

    /**
     * At most how many values [instruction] adds to the stack. Only calls push more than one;
     * branches and block ends move values down and never raise the height.
     */
    private fun pushes(instruction: Instruction): Int =
        when (instruction) {
            is Instruction.Call -> module.functionType(instruction.function)!!.results.size
            is Instruction.CallIndirect -> module.types[instruction.type.toInt()].results.size
            else -> 1
        }

    private companion object {
        const val INITIAL_CODE_SIZE = 64
        const val CODE_GROWTH_FACTOR = 2
    }
}

/** The loads and stores in opcode order, for the interpreter's dispatch. */
internal val LOAD_OPS: Array<LoadOp> = LoadOp.entries.toTypedArray()
internal val STORE_OPS: Array<StoreOp> = StoreOp.entries.toTypedArray()
internal val NUMERIC_OPS: Array<NumericOp> = NumericOp.entries.toTypedArray()
