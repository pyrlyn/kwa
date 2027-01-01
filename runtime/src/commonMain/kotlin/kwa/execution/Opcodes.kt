package kwa.execution

import kwa.module.LaneOp
import kwa.module.LoadOp
import kwa.module.NumericOp
import kwa.module.StoreOp
import kwa.module.VectorLoadOp
import kwa.module.VectorOp

// The interpreter's register bytecode (decision 0004). A compiled function is a flat IntArray: an
// opcode followed by its operands. A register operand is a slot index relative to the running
// frame's base: the parameters and locals come first, then the function's constants, then one
// slot per operand stack height. Branch targets are code positions. The comment above each opcode
// lists its operands in order; `r` marks a register.

internal const val OP_UNREACHABLE = 0

/** `target` */
internal const val OP_BR = 1

/** `r-condition target`: taken when the i32 is not zero. */
internal const val OP_BR_NEZ = 2

/** `r-condition target`: taken when the i32 is zero. */
internal const val OP_BR_EQZ = 3

/** `r-condition target`: taken when the i64 is not zero. */
internal const val OP_BR_I64_NEZ = 4

/** `r-condition target`: taken when the i64 is zero. */
internal const val OP_BR_I64_EQZ = 5

/** `r-index count target... default-target` */
internal const val OP_BR_TABLE = 6

/** Returns from a function without results. */
internal const val OP_RETURN = 7

/** `r-result` */
internal const val OP_RETURN_ONE = 8

/** `r-first count`: the results are in consecutive registers. */
internal const val OP_RETURN_MANY = 9

/** `function r-frame`: the arguments are in consecutive registers from `r-frame`, which becomes the callee's frame base; the results land there too. */
internal const val OP_CALL = 10

/** `type table r-index r-frame` */
internal const val OP_CALL_INDIRECT = 11

/** `r-destination r-source` */
internal const val OP_MOVE = 12

/** `r-destination pool-index`: a constant that did not get a register. */
internal const val OP_CONST = 13

/** `r-destination r-first r-second r-condition` */
internal const val OP_SELECT = 14

/** `r-destination global` */
internal const val OP_GLOBAL_GET = 15

/** `r-source global` */
internal const val OP_GLOBAL_SET = 16

/** `r-destination` */
internal const val OP_REF_NULL = 17

/** `r-destination r-source` */
internal const val OP_REF_IS_NULL = 18

/** `r-destination function` */
internal const val OP_REF_FUNC = 19

/** `r-destination r-index table` */
internal const val OP_TABLE_GET = 20

/** `r-index r-value table` */
internal const val OP_TABLE_SET = 21

/** `r-destination table` */
internal const val OP_TABLE_SIZE = 22

/** `r-destination r-initial r-delta table` */
internal const val OP_TABLE_GROW = 23

/** `r-start r-value r-count table` */
internal const val OP_TABLE_FILL = 24

/** `r-to r-from r-count destination-table source-table` */
internal const val OP_TABLE_COPY = 25

/** `r-to r-from r-count element table` */
internal const val OP_TABLE_INIT = 26

/** `element` */
internal const val OP_ELEM_DROP = 27

/** `r-destination` */
internal const val OP_MEMORY_SIZE = 28

/** `r-destination r-delta` */
internal const val OP_MEMORY_GROW = 29

/** `r-start r-value r-count` */
internal const val OP_MEMORY_FILL = 30

/** `r-to r-from r-count` */
internal const val OP_MEMORY_COPY = 31

/** `r-to r-from r-count data` */
internal const val OP_MEMORY_INIT = 32

/** `data` */
internal const val OP_DATA_DROP = 33

/** `r-destination r-address offset load-op`: any load, by [LoadOp] ordinal. */
internal const val OP_LOAD = 34

/** `r-address r-value offset store-op`: any store, by [StoreOp] ordinal. */
internal const val OP_STORE = 35

/** `r-destination r-address offset` */
internal const val OP_I32_LOAD = 36
internal const val OP_I64_LOAD = 37
internal const val OP_I32_LOAD8_U = 38

/** `r-address r-value offset` */
internal const val OP_I32_STORE = 39
internal const val OP_I64_STORE = 40
internal const val OP_I32_STORE8 = 41

/** `r-destination r-source numeric-op`: any unary operator, by [NumericOp] ordinal. */
internal const val OP_UNARY = 42

/** `r-destination r-first r-second numeric-op`: any binary operator, by [NumericOp] ordinal. */
internal const val OP_BINARY = 43

/** `r-destination r-source immediate`: `i32.add` of a constant (`i32.sub` with the constant negated). */
internal const val OP_I32_ADD_IMM = 44

/** `r-destination r-source immediate`: `i64.add` of a constant that fits 32 bits, sign-extended. */
internal const val OP_I64_ADD_IMM = 45

/** `r-destination r-source` */
internal const val OP_I32_EQZ = 46
internal const val OP_I64_EQZ = 47
internal const val OP_I32_WRAP_I64 = 48
internal const val OP_I64_EXTEND_I32_S = 49
internal const val OP_I64_EXTEND_I32_U = 50

/** `r-destination r-first r-second`: the specialized binary operators, in [SPECIALIZED_BINARY] order. */
internal const val OP_FIRST_SPECIALIZED_BINARY = 51

/** The binary operators with an opcode of their own, from [OP_FIRST_SPECIALIZED_BINARY] on. */
internal val SPECIALIZED_BINARY: List<NumericOp> =
    listOf(
        NumericOp.I32Add,
        NumericOp.I32Sub,
        NumericOp.I32Mul,
        NumericOp.I32And,
        NumericOp.I32Or,
        NumericOp.I32Xor,
        NumericOp.I32Shl,
        NumericOp.I32ShrS,
        NumericOp.I32ShrU,
        NumericOp.I64Add,
        NumericOp.I64Sub,
        NumericOp.I64Mul,
        NumericOp.I64And,
        NumericOp.I64Or,
        NumericOp.I64Xor,
        NumericOp.I64Shl,
        NumericOp.I64ShrS,
        NumericOp.I64ShrU,
    )

internal const val OP_I32_ADD = OP_FIRST_SPECIALIZED_BINARY
internal const val OP_I32_SUB = OP_I32_ADD + 1
internal const val OP_I32_MUL = OP_I32_SUB + 1
internal const val OP_I32_AND = OP_I32_MUL + 1
internal const val OP_I32_OR = OP_I32_AND + 1
internal const val OP_I32_XOR = OP_I32_OR + 1
internal const val OP_I32_SHL = OP_I32_XOR + 1
internal const val OP_I32_SHR_S = OP_I32_SHL + 1
internal const val OP_I32_SHR_U = OP_I32_SHR_S + 1
internal const val OP_I64_ADD = OP_I32_SHR_U + 1
internal const val OP_I64_SUB = OP_I64_ADD + 1
internal const val OP_I64_MUL = OP_I64_SUB + 1
internal const val OP_I64_AND = OP_I64_MUL + 1
internal const val OP_I64_OR = OP_I64_AND + 1
internal const val OP_I64_XOR = OP_I64_OR + 1
internal const val OP_I64_SHL = OP_I64_XOR + 1
internal const val OP_I64_SHR_S = OP_I64_SHL + 1
internal const val OP_I64_SHR_U = OP_I64_SHR_S + 1

/**
 * The ten comparisons of one integer type, in the order of [NumericOp]: eq, ne, lt_s, lt_u, gt_s,
 * gt_u, le_s, le_u, ge_s, ge_u. Comparison `c` of i32 is opcode `OP_I32_COMPARE + c`, and so on.
 */
internal const val COMPARISONS = 10

/** `r-destination r-first r-second`: the i32 comparisons. */
internal const val OP_I32_COMPARE = OP_I64_SHR_U + 1

/** `r-destination r-first r-second`: the i64 comparisons. */
internal const val OP_I64_COMPARE = OP_I32_COMPARE + COMPARISONS

/** `r-first r-second target`: compare and branch when true, i32. */
internal const val OP_BR_I32_COMPARE = OP_I64_COMPARE + COMPARISONS

/** `r-first r-second target`: compare and branch when true, i64. */
internal const val OP_BR_I64_COMPARE = OP_BR_I32_COMPARE + COMPARISONS

/** End of the register-register compare-and-branch forms. */
internal const val OP_BR_COMPARE_END = OP_BR_I64_COMPARE + COMPARISONS

// Constant operand variants (decision 0005): the same operations with the second operand an
// immediate in the code instead of a register, as wasm3 has for its "constant" operand forms. An
// i64 immediate is 32 bits, sign-extended; a larger constant keeps the register form.

/** `r-destination r-source immediate`: the binary operators of [IMMEDIATE_BINARY] with an immediate. */
internal const val OP_FIRST_IMMEDIATE_BINARY = OP_BR_COMPARE_END

/** The binary operators with an immediate variant, from [OP_FIRST_IMMEDIATE_BINARY] on; add and sub use `add_imm`. */
internal val IMMEDIATE_BINARY: List<NumericOp> =
    listOf(
        NumericOp.I32Mul,
        NumericOp.I32And,
        NumericOp.I32Or,
        NumericOp.I32Xor,
        NumericOp.I32Shl,
        NumericOp.I32ShrS,
        NumericOp.I32ShrU,
        NumericOp.I64Mul,
        NumericOp.I64And,
        NumericOp.I64Or,
        NumericOp.I64Xor,
        NumericOp.I64Shl,
        NumericOp.I64ShrS,
        NumericOp.I64ShrU,
    )

internal const val OP_I32_MUL_IMM = OP_FIRST_IMMEDIATE_BINARY
internal const val OP_I32_AND_IMM = OP_I32_MUL_IMM + 1
internal const val OP_I32_OR_IMM = OP_I32_AND_IMM + 1
internal const val OP_I32_XOR_IMM = OP_I32_OR_IMM + 1
internal const val OP_I32_SHL_IMM = OP_I32_XOR_IMM + 1
internal const val OP_I32_SHR_S_IMM = OP_I32_SHL_IMM + 1
internal const val OP_I32_SHR_U_IMM = OP_I32_SHR_S_IMM + 1
internal const val OP_I64_MUL_IMM = OP_I32_SHR_U_IMM + 1
internal const val OP_I64_AND_IMM = OP_I64_MUL_IMM + 1
internal const val OP_I64_OR_IMM = OP_I64_AND_IMM + 1
internal const val OP_I64_XOR_IMM = OP_I64_OR_IMM + 1
internal const val OP_I64_SHL_IMM = OP_I64_XOR_IMM + 1
internal const val OP_I64_SHR_S_IMM = OP_I64_SHL_IMM + 1
internal const val OP_I64_SHR_U_IMM = OP_I64_SHR_S_IMM + 1

/** `r-destination r-source immediate`: the i32 comparisons with an immediate. */
internal const val OP_I32_COMPARE_IMM = OP_I64_SHR_U_IMM + 1

/** `r-destination r-source immediate`: the i64 comparisons with an immediate. */
internal const val OP_I64_COMPARE_IMM = OP_I32_COMPARE_IMM + COMPARISONS

/** `r-source immediate target`: compare with an immediate and branch when true, i32. */
internal const val OP_BR_I32_COMPARE_IMM = OP_I64_COMPARE_IMM + COMPARISONS

/** `r-source immediate target`: compare with an immediate and branch when true, i64. */
internal const val OP_BR_I64_COMPARE_IMM = OP_BR_I32_COMPARE_IMM + COMPARISONS

/** `r-address immediate offset`: stores a constant. */
internal const val OP_I32_STORE_IMM = OP_BR_I64_COMPARE_IMM + COMPARISONS
internal const val OP_I64_STORE_IMM = OP_I32_STORE_IMM + 1

/** `amount`: charges gas for the straight-line code that follows; only in metered code (decision 0005). */
internal const val OP_GAS = OP_I64_STORE_IMM + 1

/** Traps when the host has requested an interruption; only in the code of an interruptible store. */
internal const val OP_INTERRUPT = OP_GAS + 1

// Instructions that leave the running frame other than by a return.

/** `tag r-first`: throws; the values are in consecutive registers. */
internal const val OP_THROW = OP_INTERRUPT + 1

/** `r-exception` */
internal const val OP_THROW_REF = OP_THROW + 1

/** `function r-arguments`: calls with the arguments in consecutive registers, in place of the running frame. */
internal const val OP_RETURN_CALL = OP_THROW_REF + 1

/** `type table r-index r-arguments` */
internal const val OP_RETURN_CALL_INDIRECT = OP_RETURN_CALL + 1

// The vector instructions (decision 0010). A vector is in one register like any other value, with
// its high half at the same position of a second array.

/** `r-result r-source`: copies both halves. Every move of a function that handles vectors. */
internal const val OP_VECTOR_MOVE = OP_RETURN_CALL_INDIRECT + 1

/** `r-result low-0 low-1 high-0 high-1`: a constant, 32 bits at a time. */
internal const val OP_VECTOR_CONST = OP_VECTOR_MOVE + 1

/** `r-result r-first r-second r-condition`: like `select`, both halves. */
internal const val OP_VECTOR_SELECT = OP_VECTOR_CONST + 1

/** `r-result global`, `r-source global`. */
internal const val OP_VECTOR_GLOBAL_GET = OP_VECTOR_SELECT + 1
internal const val OP_VECTOR_GLOBAL_SET = OP_VECTOR_GLOBAL_GET + 1

/** `r-first count`: copies the high halves of the results to the frame base, before the `return` that copies the low ones. */
internal const val OP_VECTOR_RESULTS = OP_VECTOR_GLOBAL_SET + 1

/** `r-result r-a r-b r-c operator`: a [VectorOp]; unused operands repeat the first. */
internal const val OP_VECTOR = OP_VECTOR_RESULTS + 1

/** `r-result r-first r-second indices-0 indices-1 indices-2 indices-3`. */
internal const val OP_VECTOR_SHUFFLE = OP_VECTOR + 1

/** `r-result r-vector lane operator`. */
internal const val OP_EXTRACT_LANE = OP_VECTOR_SHUFFLE + 1

/** `r-result r-vector r-value lane operator`. */
internal const val OP_REPLACE_LANE = OP_EXTRACT_LANE + 1

/** `r-result r-address offset operator`. */
internal const val OP_VECTOR_LOAD = OP_REPLACE_LANE + 1

/** `r-address r-value offset`. */
internal const val OP_VECTOR_STORE = OP_VECTOR_LOAD + 1

/** `r-result r-address r-vector offset lane bytes`. */
internal const val OP_LOAD_LANE = OP_VECTOR_STORE + 1

/** `r-address r-vector offset lane bytes`. */
internal const val OP_STORE_LANE = OP_LOAD_LANE + 1

/** One past the last opcode. */
internal const val OPCODE_COUNT = OP_STORE_LANE + 1

/** The comparison that holds for `(b, a)` exactly when comparison `c` holds for `(a, b)`. */
internal val SWAPPED_COMPARISON: IntArray =
    IntArray(COMPARISONS).also {
        it[COMPARE_EQ] = COMPARE_EQ
        it[COMPARE_NE] = COMPARE_NE
        it[COMPARE_LT_S] = COMPARE_GT_S
        it[COMPARE_GT_S] = COMPARE_LT_S
        it[COMPARE_LT_U] = COMPARE_GT_U
        it[COMPARE_GT_U] = COMPARE_LT_U
        it[COMPARE_LE_S] = COMPARE_GE_S
        it[COMPARE_GE_S] = COMPARE_LE_S
        it[COMPARE_LE_U] = COMPARE_GE_U
        it[COMPARE_GE_U] = COMPARE_LE_U
    }

// Comparison numbers, offsets from the first comparison of a type.
internal const val COMPARE_EQ = 0
internal const val COMPARE_NE = 1
internal const val COMPARE_LT_S = 2
internal const val COMPARE_LT_U = 3
internal const val COMPARE_GT_S = 4
internal const val COMPARE_GT_U = 5
internal const val COMPARE_LE_S = 6
internal const val COMPARE_LE_U = 7
internal const val COMPARE_GE_S = 8
internal const val COMPARE_GE_U = 9

/** The comparison that is true exactly when comparison `c` is false. */
internal val NEGATED_COMPARISON: IntArray =
    IntArray(COMPARISONS).also {
        it[COMPARE_EQ] = COMPARE_NE
        it[COMPARE_NE] = COMPARE_EQ
        it[COMPARE_LT_S] = COMPARE_GE_S
        it[COMPARE_GE_S] = COMPARE_LT_S
        it[COMPARE_LT_U] = COMPARE_GE_U
        it[COMPARE_GE_U] = COMPARE_LT_U
        it[COMPARE_GT_S] = COMPARE_LE_S
        it[COMPARE_LE_S] = COMPARE_GT_S
        it[COMPARE_GT_U] = COMPARE_LE_U
        it[COMPARE_LE_U] = COMPARE_GT_U
    }

/** The comparison number of [op], or -1 when it is not an integer comparison. */
internal fun comparisonOf(op: NumericOp): Int =
    when (op.ordinal) {
        in NumericOp.I32Eq.ordinal..NumericOp.I32GeU.ordinal -> op.ordinal - NumericOp.I32Eq.ordinal
        in NumericOp.I64Eq.ordinal..NumericOp.I64GeU.ordinal -> op.ordinal - NumericOp.I64Eq.ordinal
        else -> -1
    }

/** The conditional branch taken exactly when [op] is not. */
internal fun negatedBranch(op: Int): Int =
    when (op) {
        OP_BR_NEZ -> OP_BR_EQZ
        OP_BR_EQZ -> OP_BR_NEZ
        OP_BR_I64_NEZ -> OP_BR_I64_EQZ
        OP_BR_I64_EQZ -> OP_BR_I64_NEZ
        in OP_BR_I32_COMPARE until OP_BR_I64_COMPARE -> OP_BR_I32_COMPARE + NEGATED_COMPARISON[op - OP_BR_I32_COMPARE]
        in OP_BR_I64_COMPARE until OP_BR_COMPARE_END -> OP_BR_I64_COMPARE + NEGATED_COMPARISON[op - OP_BR_I64_COMPARE]
        in OP_BR_I32_COMPARE_IMM until OP_BR_I64_COMPARE_IMM -> OP_BR_I32_COMPARE_IMM + NEGATED_COMPARISON[op - OP_BR_I32_COMPARE_IMM]
        in OP_BR_I64_COMPARE_IMM until OP_I32_STORE_IMM -> OP_BR_I64_COMPARE_IMM + NEGATED_COMPARISON[op - OP_BR_I64_COMPARE_IMM]
        else -> throw IllegalArgumentException("not a conditional branch: $op")
    }

private val COMPARISON_NAMES = listOf("eq", "ne", "lt_s", "lt_u", "gt_s", "gt_u", "le_s", "le_u", "ge_s", "ge_u")

/** How many operands follow [op] in the code; [OP_BR_TABLE] has a variable count and is not covered. */
internal fun operandCount(op: Int): Int =
    when (op) {
        OP_UNREACHABLE, OP_RETURN, OP_INTERRUPT -> 0
        OP_BR, OP_RETURN_ONE, OP_REF_NULL, OP_ELEM_DROP, OP_MEMORY_SIZE, OP_DATA_DROP, OP_GAS, OP_THROW_REF -> 1
        OP_BR_NEZ, OP_BR_EQZ, OP_BR_I64_NEZ, OP_BR_I64_EQZ, OP_RETURN_MANY, OP_CALL, OP_MOVE, OP_CONST,
        OP_GLOBAL_GET, OP_GLOBAL_SET, OP_REF_IS_NULL, OP_REF_FUNC, OP_TABLE_SIZE, OP_MEMORY_GROW,
        OP_I32_EQZ, OP_I64_EQZ, OP_I32_WRAP_I64, OP_I64_EXTEND_I32_S, OP_I64_EXTEND_I32_U, OP_THROW, OP_RETURN_CALL,
        -> 2
        OP_TABLE_GET, OP_TABLE_SET, OP_MEMORY_FILL, OP_MEMORY_COPY, OP_I32_LOAD, OP_I64_LOAD, OP_I32_LOAD8_U,
        OP_I32_STORE, OP_I64_STORE, OP_I32_STORE8, OP_UNARY, OP_I32_ADD_IMM, OP_I64_ADD_IMM,
        -> 3
        OP_CALL_INDIRECT, OP_SELECT, OP_TABLE_GROW, OP_TABLE_FILL, OP_MEMORY_INIT, OP_LOAD, OP_STORE, OP_BINARY,
        OP_RETURN_CALL_INDIRECT,
        -> 4
        OP_TABLE_COPY, OP_TABLE_INIT -> 5
        in OP_FIRST_SPECIALIZED_BINARY until OP_GAS -> 3
        OP_VECTOR_MOVE, OP_VECTOR_GLOBAL_GET, OP_VECTOR_GLOBAL_SET, OP_VECTOR_RESULTS -> 2
        OP_VECTOR_STORE -> 3
        OP_VECTOR_SELECT, OP_EXTRACT_LANE, OP_VECTOR_LOAD -> 4
        OP_VECTOR_CONST, OP_VECTOR, OP_REPLACE_LANE, OP_STORE_LANE -> 5
        OP_LOAD_LANE -> 6
        OP_VECTOR_SHUFFLE -> 7
        else -> throw IllegalArgumentException("unknown opcode $op")
    }

/** A readable name of [op], for [disassemble] and error messages. */
internal fun opcodeName(op: Int): String =
    when (op) {
        OP_UNREACHABLE -> "unreachable"
        OP_BR -> "br"
        OP_BR_NEZ -> "br_nez"
        OP_BR_EQZ -> "br_eqz"
        OP_BR_I64_NEZ -> "br_i64_nez"
        OP_BR_I64_EQZ -> "br_i64_eqz"
        OP_BR_TABLE -> "br_table"
        OP_RETURN -> "return"
        OP_RETURN_ONE -> "return_one"
        OP_RETURN_MANY -> "return_many"
        OP_CALL -> "call"
        OP_CALL_INDIRECT -> "call_indirect"
        OP_MOVE -> "move"
        OP_CONST -> "const"
        OP_SELECT -> "select"
        OP_GLOBAL_GET -> "global.get"
        OP_GLOBAL_SET -> "global.set"
        OP_REF_NULL -> "ref.null"
        OP_REF_IS_NULL -> "ref.is_null"
        OP_REF_FUNC -> "ref.func"
        OP_TABLE_GET -> "table.get"
        OP_TABLE_SET -> "table.set"
        OP_TABLE_SIZE -> "table.size"
        OP_TABLE_GROW -> "table.grow"
        OP_TABLE_FILL -> "table.fill"
        OP_TABLE_COPY -> "table.copy"
        OP_TABLE_INIT -> "table.init"
        OP_ELEM_DROP -> "elem.drop"
        OP_MEMORY_SIZE -> "memory.size"
        OP_MEMORY_GROW -> "memory.grow"
        OP_MEMORY_FILL -> "memory.fill"
        OP_MEMORY_COPY -> "memory.copy"
        OP_MEMORY_INIT -> "memory.init"
        OP_DATA_DROP -> "data.drop"
        OP_LOAD -> "load"
        OP_STORE -> "store"
        OP_I32_LOAD -> "i32.load"
        OP_I64_LOAD -> "i64.load"
        OP_I32_LOAD8_U -> "i32.load8_u"
        OP_I32_STORE -> "i32.store"
        OP_I64_STORE -> "i64.store"
        OP_I32_STORE8 -> "i32.store8"
        OP_UNARY -> "unary"
        OP_BINARY -> "binary"
        OP_I32_ADD_IMM -> "i32.add_imm"
        OP_I64_ADD_IMM -> "i64.add_imm"
        OP_I32_EQZ -> "i32.eqz"
        OP_I64_EQZ -> "i64.eqz"
        OP_I32_WRAP_I64 -> "i32.wrap_i64"
        OP_I64_EXTEND_I32_S -> "i64.extend_i32_s"
        OP_I64_EXTEND_I32_U -> "i64.extend_i32_u"
        in OP_FIRST_SPECIALIZED_BINARY until OP_I32_COMPARE -> SPECIALIZED_BINARY[op - OP_FIRST_SPECIALIZED_BINARY].mnemonic
        in OP_I32_COMPARE until OP_I64_COMPARE -> "i32." + COMPARISON_NAMES[op - OP_I32_COMPARE]
        in OP_I64_COMPARE until OP_BR_I32_COMPARE -> "i64." + COMPARISON_NAMES[op - OP_I64_COMPARE]
        in OP_BR_I32_COMPARE until OP_BR_I64_COMPARE -> "br_i32_" + COMPARISON_NAMES[op - OP_BR_I32_COMPARE]
        in OP_BR_I64_COMPARE until OP_BR_COMPARE_END -> "br_i64_" + COMPARISON_NAMES[op - OP_BR_I64_COMPARE]
        in OP_FIRST_IMMEDIATE_BINARY until OP_I32_COMPARE_IMM -> IMMEDIATE_BINARY[op - OP_FIRST_IMMEDIATE_BINARY].mnemonic + "_imm"
        in OP_I32_COMPARE_IMM until OP_I64_COMPARE_IMM -> "i32." + COMPARISON_NAMES[op - OP_I32_COMPARE_IMM] + "_imm"
        in OP_I64_COMPARE_IMM until OP_BR_I32_COMPARE_IMM -> "i64." + COMPARISON_NAMES[op - OP_I64_COMPARE_IMM] + "_imm"
        in OP_BR_I32_COMPARE_IMM until OP_BR_I64_COMPARE_IMM -> "br_i32_" + COMPARISON_NAMES[op - OP_BR_I32_COMPARE_IMM] + "_imm"
        in OP_BR_I64_COMPARE_IMM until OP_I32_STORE_IMM -> "br_i64_" + COMPARISON_NAMES[op - OP_BR_I64_COMPARE_IMM] + "_imm"
        OP_I32_STORE_IMM -> "i32.store_imm"
        OP_I64_STORE_IMM -> "i64.store_imm"
        OP_GAS -> "gas"
        OP_INTERRUPT -> "interrupt"
        OP_THROW -> "throw"
        OP_THROW_REF -> "throw_ref"
        OP_RETURN_CALL -> "return_call"
        OP_RETURN_CALL_INDIRECT -> "return_call_indirect"
        OP_VECTOR_MOVE -> "v128.move"
        OP_VECTOR_CONST -> "v128.const"
        OP_VECTOR_SELECT -> "v128.select"
        OP_VECTOR_GLOBAL_GET -> "v128.global.get"
        OP_VECTOR_GLOBAL_SET -> "v128.global.set"
        OP_VECTOR_RESULTS -> "v128.results"
        OP_VECTOR -> "vector"
        OP_VECTOR_SHUFFLE -> "i8x16.shuffle"
        OP_EXTRACT_LANE -> "extract_lane"
        OP_REPLACE_LANE -> "replace_lane"
        OP_VECTOR_LOAD -> "v128.load"
        OP_VECTOR_STORE -> "v128.store"
        OP_LOAD_LANE -> "v128.load_lane"
        OP_STORE_LANE -> "v128.store_lane"
        else -> "unknown($op)"
    }

/**
 * The code of [function] as one line per instruction: its position, its name and its operands,
 * for tests and debugging. A generic numeric, load or store instruction names its operator.
 */
internal fun disassemble(function: CompiledFunction): List<String> {
    val code = function.code
    val lines = ArrayList<String>()
    var pc = 0
    while (pc < code.size) {
        val op = code[pc]
        val count = if (op == OP_BR_TABLE) code[pc + 2] + BR_TABLE_FIXED_OPERANDS + 1 else operandCount(op)
        val operands = (1..count).map { code[pc + it] }
        val name =
            when (op) {
                OP_UNARY, OP_BINARY -> NUMERIC_OPS[operands.last()].mnemonic
                OP_LOAD -> LOAD_OPS[operands.last()].mnemonic
                OP_STORE -> STORE_OPS[operands.last()].mnemonic
                OP_VECTOR -> VECTOR_OPS[operands.last()].mnemonic
                OP_EXTRACT_LANE, OP_REPLACE_LANE -> LANE_OPS[operands.last()].mnemonic
                OP_VECTOR_LOAD -> VECTOR_LOAD_OPS[operands.last()].mnemonic
                else -> opcodeName(op)
            }
        val shown = if (namesOperator(op)) operands.dropLast(1) else operands
        lines += "$pc: $name" + if (shown.isEmpty()) "" else " " + shown.joinToString(" ")
        pc += 1 + count
    }
    return lines
}

/** Whether the last operand of [op] is an operator rather than a register or a number. */
private fun namesOperator(op: Int): Boolean =
    op in OP_LOAD..OP_STORE || op in OP_UNARY..OP_BINARY || op == OP_VECTOR ||
        op == OP_EXTRACT_LANE || op == OP_REPLACE_LANE || op == OP_VECTOR_LOAD

/** `br_table`'s operands before its targets: the index register and the target count. */
internal const val BR_TABLE_FIXED_OPERANDS = 2

/** The loads, stores and numeric operators by ordinal, for the interpreter's generic instructions. */
internal val LOAD_OPS: Array<LoadOp> = LoadOp.entries.toTypedArray()
internal val STORE_OPS: Array<StoreOp> = StoreOp.entries.toTypedArray()
internal val NUMERIC_OPS: Array<NumericOp> = NumericOp.entries.toTypedArray()
internal val VECTOR_OPS: Array<VectorOp> = VectorOp.entries.toTypedArray()
internal val LANE_OPS: Array<LaneOp> = LaneOp.entries.toTypedArray()
internal val VECTOR_LOAD_OPS: Array<VectorLoadOp> = VectorLoadOp.entries.toTypedArray()
