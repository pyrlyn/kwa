package kwa.binary

import kwa.module.BlockType
import kwa.module.CatchClause
import kwa.module.Instruction
import kwa.module.LaneAccessOp
import kwa.module.LaneOp
import kwa.module.LoadOp
import kwa.module.NumericOp
import kwa.module.StoreOp
import kwa.module.VectorLoadOp
import kwa.module.VectorOp

private const val OPCODE_COUNT = 256

// The instructions without immediates, by opcode. One shared object per operator keeps a decoded
// body from allocating for most of its instructions.
private val PLAIN: Array<Instruction?> =
    arrayOfNulls<Instruction>(OPCODE_COUNT).also { table ->
        table[OP_UNREACHABLE] = Instruction.Unreachable
        table[OP_NOP] = Instruction.Nop
        table[OP_RETURN] = Instruction.Return
        table[OP_DROP] = Instruction.Drop
        table[OP_SELECT] = Instruction.Select
        table[OP_REF_IS_NULL] = Instruction.RefIsNull
        table[OP_THROW_REF] = Instruction.ThrowRef
        NumericOp.entries.filterNot { it.prefixed }.forEach { table[it.opcode] = Instruction.Numeric(it) }
    }

private val SATURATING_TRUNCATIONS: Map<UInt, Instruction> =
    NumericOp.entries.filter { it.prefixed }.associate { it.opcode.toUInt() to Instruction.Numeric(it) }

private val LEGACY_EXCEPTION_OPCODES =
    setOf(OP_LEGACY_TRY, OP_LEGACY_CATCH, OP_LEGACY_RETHROW, OP_LEGACY_DELEGATE, OP_LEGACY_CATCH_ALL)

private val LOADS: Map<Int, LoadOp> = LoadOp.entries.associateBy { it.opcode }
private val STORES: Map<Int, StoreOp> = StoreOp.entries.associateBy { it.opcode }

private val VECTOR_OPS: Map<UInt, Instruction> =
    VectorOp.entries.associate { it.opcode.toUInt() to Instruction.Vector(it) }
private val LANE_OPS: Map<UInt, LaneOp> = LaneOp.entries.associateBy { it.opcode.toUInt() }
private val VECTOR_LOADS: Map<UInt, VectorLoadOp> = VectorLoadOp.entries.associateBy { it.opcode.toUInt() }
private val LANE_ACCESSES: Map<UInt, LaneAccessOp> = LaneAccessOp.entries.associateBy { it.opcode.toUInt() }

/**
 * Reads instructions up to the `end` that closes the expression, and returns them without it.
 *
 * Only the shape is checked: opcodes, immediates and the pairing of blocks with `else` and `end`.
 * [dataCountKnown] is false for a function body of a module without a data count section; the
 * format then forbids the instructions that name a data segment, so that a body can be validated
 * before the data section, which follows the code, has been read.
 */
internal fun ByteReader.readExpression(dataCountKnown: Boolean = true): List<Instruction> {
    val instructions = ArrayList<Instruction>()
    // One entry per open block: true while it may still take an `else`, that is for an `if` without one.
    // A list rather than recursion, because the nesting depth is chosen by the input.
    val mayTakeElse = ArrayList<Boolean>()
    while (true) {
        if (isAtEnd) fail(DecodeError.MissingEnd, "unexpected end: an expression is not closed by end")
        val at = offset
        instructions +=
            when (val opcode = readByte()) {
                OP_END -> {
                    if (mayTakeElse.isEmpty()) return instructions
                    mayTakeElse.removeAt(mayTakeElse.lastIndex)
                    Instruction.End
                }
                OP_ELSE -> {
                    if (mayTakeElse.lastOrNull() != true) {
                        fail(DecodeError.MisplacedElse, "else without an if that can take it", at)
                    }
                    mayTakeElse[mayTakeElse.lastIndex] = false
                    Instruction.Else
                }
                OP_BLOCK -> Instruction.Block(readBlockType()).also { mayTakeElse += false }
                OP_LOOP -> Instruction.Loop(readBlockType()).also { mayTakeElse += false }
                OP_IF -> Instruction.If(readBlockType()).also { mayTakeElse += true }
                OP_TRY_TABLE ->
                    Instruction
                        .TryTable(readBlockType(), readVector("catch clauses") { readCatchClause() })
                        .also { mayTakeElse += false }
                else -> readInstruction(opcode, at, dataCountKnown)
            }
    }
}

private fun ByteReader.readBlockType(): BlockType {
    val at = offset
    val first = peekByte()
    if (first == BLOCK_TYPE_EMPTY) {
        readByte()
        return BlockType.Empty
    }
    valueTypeOf(first)?.let { type ->
        readByte()
        return BlockType.Value(type)
    }
    // A type index is stored as a signed number, so that its first byte never looks like a value type.
    val index = readS33()
    if (index < 0) fail(DecodeError.InvalidBlockType, "malformed block type", at)
    return BlockType.Function(index.toUInt())
}

private fun ByteReader.readCatchClause(): CatchClause {
    val at = offset
    return when (val form = readByte()) {
        CATCH -> CatchClause(tag = readU32(), withReference = false, label = readU32())
        CATCH_REF -> CatchClause(tag = readU32(), withReference = true, label = readU32())
        CATCH_ALL -> CatchClause(tag = null, withReference = false, label = readU32())
        CATCH_ALL_REF -> CatchClause(tag = null, withReference = true, label = readU32())
        else -> fail(DecodeError.InvalidCatchClause, "malformed catch clause ${hex(form)}", at)
    }
}

private fun ByteReader.readReservedZero() {
    val at = offset
    val byte = readByte()
    if (byte != RESERVED_ZERO) fail(DecodeError.ZeroByteExpected, "zero byte expected, found ${hex(byte)}", at)
}

// The official tests call a larger exponent malformed rather than invalid: the alignment it stands for
// is not a 32-bit number.
private fun ByteReader.readAlignment(): UInt {
    val at = offset
    val exponent = readU32()
    if (exponent >= UInt.SIZE_BITS.toUInt()) fail(DecodeError.InvalidAlignment, "malformed memop flags", at)
    return exponent
}

// Arguments are read in the order they are written here, which is the order of the binary format.
private fun ByteReader.readInstruction(
    opcode: Int,
    at: Int,
    dataCountKnown: Boolean,
): Instruction =
    when (opcode) {
        OP_BR -> Instruction.Br(readU32())
        OP_BR_IF -> Instruction.BrIf(readU32())
        OP_BR_TABLE -> Instruction.BrTable(labels = readVector("branch targets") { readU32() }, default = readU32())
        OP_CALL -> Instruction.Call(readU32())
        OP_CALL_INDIRECT -> Instruction.CallIndirect(type = readU32(), table = readU32())
        OP_RETURN_CALL -> Instruction.ReturnCall(readU32())
        OP_RETURN_CALL_INDIRECT -> Instruction.ReturnCallIndirect(type = readU32(), table = readU32())
        OP_THROW -> Instruction.Throw(readU32())
        in LEGACY_EXCEPTION_OPCODES ->
            fail(
                DecodeError.InvalidOpcode,
                "illegal opcode ${hex(opcode)}: " +
                    "the legacy exception handling encoding is not supported, only try_table",
                at,
            )
        OP_SELECT_TYPED -> Instruction.SelectTyped(readVector("select types") { readValueType() })
        OP_LOCAL_GET -> Instruction.LocalGet(readU32())
        OP_LOCAL_SET -> Instruction.LocalSet(readU32())
        OP_LOCAL_TEE -> Instruction.LocalTee(readU32())
        OP_GLOBAL_GET -> Instruction.GlobalGet(readU32())
        OP_GLOBAL_SET -> Instruction.GlobalSet(readU32())
        OP_TABLE_GET -> Instruction.TableGet(readU32())
        OP_TABLE_SET -> Instruction.TableSet(readU32())
        OP_MEMORY_SIZE -> Instruction.MemorySize.also { readReservedZero() }
        OP_MEMORY_GROW -> Instruction.MemoryGrow.also { readReservedZero() }
        OP_I32_CONST -> Instruction.I32Const(readS32())
        OP_I64_CONST -> Instruction.I64Const(readS64())
        OP_F32_CONST -> Instruction.F32Const(readF32Bits())
        OP_F64_CONST -> Instruction.F64Const(readF64Bits())
        OP_REF_NULL -> Instruction.RefNull(readReferenceType())
        OP_REF_FUNC -> Instruction.RefFunc(readU32())
        OP_PREFIX_MISC -> readMiscInstruction(at, dataCountKnown)
        OP_PREFIX_VECTOR -> readVectorInstruction(at)
        else ->
            PLAIN[opcode]
                ?: LOADS[opcode]?.let { Instruction.Load(it, align = readAlignment(), offset = readU32()) }
                ?: STORES[opcode]?.let { Instruction.Store(it, align = readAlignment(), offset = readU32()) }
                ?: fail(DecodeError.InvalidOpcode, "illegal opcode ${hex(opcode)}", at)
    }

private fun ByteReader.readMiscInstruction(
    at: Int,
    dataCountKnown: Boolean,
): Instruction {
    fun dataIndex(): UInt {
        if (!dataCountKnown) fail(DecodeError.DataCountRequired, "data count section required", at)
        return readU32()
    }

    return when (val code = readU32()) {
        MISC_MEMORY_INIT -> Instruction.MemoryInit(dataIndex()).also { readReservedZero() }
        MISC_DATA_DROP -> Instruction.DataDrop(dataIndex())
        MISC_MEMORY_COPY -> {
            // Destination and source memory.
            readReservedZero()
            readReservedZero()
            Instruction.MemoryCopy
        }
        MISC_MEMORY_FILL -> Instruction.MemoryFill.also { readReservedZero() }
        MISC_TABLE_INIT -> Instruction.TableInit(element = readU32(), table = readU32())
        MISC_ELEM_DROP -> Instruction.ElemDrop(readU32())
        MISC_TABLE_COPY -> Instruction.TableCopy(destination = readU32(), source = readU32())
        MISC_TABLE_GROW -> Instruction.TableGrow(readU32())
        MISC_TABLE_SIZE -> Instruction.TableSize(readU32())
        MISC_TABLE_FILL -> Instruction.TableFill(readU32())
        else ->
            SATURATING_TRUNCATIONS[code]
                ?: fail(DecodeError.InvalidOpcode, "illegal opcode ${hex(OP_PREFIX_MISC)} $code", at)
    }
}

// A lane index past the last lane is a byte like any other here; validation rejects it.
private fun ByteReader.readVectorInstruction(at: Int): Instruction =
    when (val code = readU32()) {
        VECTOR_CONST -> Instruction.V128Const(low = readF64Bits(), high = readF64Bits())
        VECTOR_SHUFFLE -> Instruction.Shuffle(low = readF64Bits(), high = readF64Bits())
        VECTOR_STORE -> Instruction.VectorStore(align = readAlignment(), offset = readU32())
        else ->
            VECTOR_OPS[code]
                ?: LANE_OPS[code]?.let { Instruction.Lane(it, lane = readByte()) }
                ?: VECTOR_LOADS[code]?.let { Instruction.VectorLoad(it, align = readAlignment(), offset = readU32()) }
                ?: LANE_ACCESSES[code]?.let {
                    Instruction.LaneAccess(it, align = readAlignment(), offset = readU32(), lane = readByte())
                }
                ?: fail(DecodeError.InvalidOpcode, "illegal opcode ${hex(OP_PREFIX_VECTOR)} $code", at)
    }
