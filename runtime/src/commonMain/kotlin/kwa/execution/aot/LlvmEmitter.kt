package kwa.execution.aot

import kwa.execution.TrapKind
import kwa.execution.exceedsFrame
import kwa.module.BlockType
import kwa.module.FunctionBody
import kwa.module.FunctionType
import kwa.module.Instruction
import kwa.module.LoadOp
import kwa.module.Module
import kwa.module.NumericOp
import kwa.module.StoreOp
import kwa.module.ValueType

// Lowers validated Wasm functions to LLVM IR in its text form. The design is in
// docs/decisions/0007-aot-compilation.md; in short:
//
// - Every supported function becomes `internal @kwa_f<index>(ptr %ctx, <parameters>)` with the
//   natural LLVM types (i32, i64, float, double) and at most one result, plus an exported
//   `@kwa_entry_<index>(ptr %ctx, ptr %arguments, ptr %results)` that the runtime calls with
//   64-bit slots.
// - Locals live in allocas; the operand stack exists only at compile time, as SSA values. Values
//   that cross a branch go through per-label allocas. LLVM's mem2reg turns both into registers.
// - A trap stores its code in the context and returns; every caller checks the context after a
//   call and returns as well, so no unwinding is needed.

/** The most locals (parameters plus declared locals) one AOT-compiled function may have. */
private const val MAX_AOT_LOCALS = 65_536L

/** Why a function is left to the interpreter, or null if the emitter can compile it. */
internal fun unsupportedReason(
    module: Module,
    type: FunctionType,
    body: FunctionBody,
): String? {
    // Checked first: the emitter gives every local an alloca, and a few bytes can declare billions.
    if (exceedsFrame(type, body)) return "more locals than a frame holds"
    (type.parameters + type.results + body.locals.map { it.type }).firstOrNull { !it.isNumber }?.let {
        return "a parameter, result or local of type ${it.text}"
    }
    if (type.results.size > 1) return "more than one result"
    val totalLocals = type.parameters.size.toLong() + body.locals.sumOf { it.count.toLong() }
    if (totalLocals > MAX_AOT_LOCALS) return "too many locals ($totalLocals)"
    for (instruction in body.instructions) {
        instructionReason(module, instruction)?.let { return it }
    }
    return null
}

private fun instructionReason(
    module: Module,
    instruction: Instruction,
): String? =
    when (instruction) {
        is Instruction.Block -> blockReason(module, instruction.type)
        is Instruction.Loop -> blockReason(module, instruction.type)
        is Instruction.If -> blockReason(module, instruction.type)
        is Instruction.Call -> typeReason(module.functionType(instruction.function)!!)
        is Instruction.CallIndirect -> typeReason(module.types[instruction.type.toInt()])
        is Instruction.GlobalGet -> globalReason(module, instruction.global)
        is Instruction.GlobalSet -> globalReason(module, instruction.global)
        is Instruction.SelectTyped -> instruction.types.firstOrNull { !it.isNumber }?.let { "select of type ${it.text}" }
        is Instruction.RefNull, Instruction.RefIsNull, is Instruction.RefFunc -> "reference instructions"
        is Instruction.TableGet, is Instruction.TableSet, is Instruction.TableInit, is Instruction.ElemDrop,
        is Instruction.TableCopy, is Instruction.TableGrow, is Instruction.TableSize, is Instruction.TableFill,
        -> "table instructions"
        is Instruction.MemoryInit, is Instruction.DataDrop -> "passive data segments"
        is Instruction.TryTable, is Instruction.Throw, Instruction.ThrowRef -> "exception instructions"
        is Instruction.ReturnCall, is Instruction.ReturnCallIndirect -> "tail calls"
        is Instruction.V128Const, is Instruction.Vector, is Instruction.Shuffle, is Instruction.Lane,
        is Instruction.VectorLoad, is Instruction.VectorStore, is Instruction.LaneAccess,
        -> "vector instructions"
        else -> null
    }

private fun blockReason(
    module: Module,
    type: BlockType,
): String? =
    when (type) {
        BlockType.Empty -> null
        is BlockType.Value -> if (type.type.isNumber) null else "a block of type ${type.type.text}"
        is BlockType.Function -> typeReason(module.types[type.typeIndex.toInt()])
    }

private fun typeReason(type: FunctionType): String? =
    (type.parameters + type.results).firstOrNull { !it.isNumber }?.let { "a call or block with a value of type ${it.text}" }

private fun globalReason(
    module: Module,
    index: UInt,
): String? {
    val type = module.globalType(index)!!.valueType
    return if (type.isNumber) null else "a global of type ${type.text}"
}

private val ValueType.isNumber: Boolean
    get() = this == ValueType.I32 || this == ValueType.I64 || this == ValueType.F32 || this == ValueType.F64

/** The LLVM IR of a module, and which of its functions it contains native code for. */
internal class EmittedModule(
    val text: String,
    /** Indexes in the function index space of the functions with native code, in ascending order. */
    val compiled: List<Int>,
    /** The functions left to the interpreter, by index, with the reason. */
    val fallbacks: Map<Int, String>,
)

/** Emits the LLVM IR of every function of the validated [module] that [unsupportedReason] accepts. */
internal fun emitLlvmModule(
    module: Module,
    targetTriple: String,
): EmittedModule {
    val imported = module.functionSpace.size - module.functions.size
    val fallbacks = LinkedHashMap<Int, String>()
    val compiled = ArrayList<Int>()
    for ((defined, typeIndex) in module.functions.withIndex()) {
        val index = imported + defined
        val reason = unsupportedReason(module, module.types[typeIndex.toInt()], module.code[defined])
        if (reason == null) compiled += index else fallbacks[index] = reason
    }
    val compiledSet = compiled.toHashSet()
    val text =
        buildString {
            append("; KWA AOT module, ABI ").append(AOT_ABI_VERSION).append('\n')
            append("target triple = \"").append(targetTriple).append("\"\n\n")
            append("@").append(ABI_SYMBOL).append(" = constant i32 ").append(AOT_ABI_VERSION).append("\n\n")
            for (index in compiled) {
                val defined = index - imported
                val type = module.types[module.functions[defined].toInt()]
                append(FunctionEmitter(module, index, type, module.code[defined], compiledSet).emit())
                append(emitEntry(index, type))
            }
            append(DECLARATIONS)
        }
    return EmittedModule(text, compiled, fallbacks)
}

internal val ValueType.llvm: String
    get() =
        when (this) {
            ValueType.I32 -> "i32"
            ValueType.I64 -> "i64"
            ValueType.F32 -> "float"
            ValueType.F64 -> "double"
            else -> throw IllegalArgumentException("no LLVM type for ${this.text}")
        }

/** The suffix of an LLVM intrinsic overloaded on a float type. */
private val ValueType.intrinsicSuffix: String
    get() = if (this == ValueType.F32) "f32" else if (this == ValueType.F64) "f64" else llvm

private fun functionSymbol(index: Int): String = "@kwa_f$index"

private fun returnType(type: FunctionType): String = type.results.singleOrNull()?.llvm ?: "void"

private fun zero(type: ValueType): String = if (type == ValueType.F32 || type == ValueType.F64) "0.0" else "0"

/** The metadata the emitted code refers to: branch weights for trap checks and alias classes. */
private const val COLD = "!prof !0"
private const val TBAA_CONTEXT = "!tbaa !3"
private const val TBAA_MEMORY = "!tbaa !5"
private const val TBAA_GLOBALS = "!tbaa !7"

/** A trap check is taken about once in this many times, as far as LLVM's block layout is concerned. */
private const val TRAP_WEIGHT_RATIO = 1_048_575

private const val I32_BITS = 32
private const val I64_BITS = 64
private const val I8_BITS = 8
private const val I16_BITS = 16

private val DECLARATIONS =
    """

    declare ptr @llvm.frameaddress.p0(i32)
    declare i32 @llvm.ctlz.i32(i32, i1)
    declare i64 @llvm.ctlz.i64(i64, i1)
    declare i32 @llvm.cttz.i32(i32, i1)
    declare i64 @llvm.cttz.i64(i64, i1)
    declare i32 @llvm.ctpop.i32(i32)
    declare i64 @llvm.ctpop.i64(i64)
    declare i32 @llvm.fshl.i32(i32, i32, i32)
    declare i64 @llvm.fshl.i64(i64, i64, i64)
    declare i32 @llvm.fshr.i32(i32, i32, i32)
    declare i64 @llvm.fshr.i64(i64, i64, i64)
    declare void @llvm.memmove.p0.p0.i64(ptr, ptr, i64, i1)
    declare void @llvm.memset.p0.i64(ptr, i8, i64, i1)
    """.trimIndent() + "\n" +
        listOf(ValueType.F32, ValueType.F64).joinToString("") { type ->
            val t = type.llvm
            val s = type.intrinsicSuffix
            listOf("fabs", "ceil", "floor", "trunc", "roundeven", "sqrt").joinToString("") {
                "declare $t @llvm.$it.$s($t)\n"
            } +
                "declare $t @llvm.copysign.$s($t, $t)\n" +
                listOf("fadd", "fsub", "fmul", "fdiv").joinToString("") {
                    "declare $t @llvm.experimental.constrained.$it.$s($t, $t, metadata, metadata)\n"
                } +
                "declare $t @llvm.experimental.constrained.sqrt.$s($t, metadata, metadata)\n" +
                listOf("i32", "i64").joinToString("") {
                    "declare $it @llvm.fptosi.sat.$it.$s($t)\ndeclare $it @llvm.fptoui.sat.$it.$s($t)\n"
                }
        } +
        """

        declare double @llvm.experimental.constrained.fpext.f64.f32(float, metadata)
        declare float @llvm.experimental.constrained.fptrunc.f32.f64(double, metadata, metadata)

        attributes #0 = { nounwind strictfp }
        attributes #1 = { strictfp }
        !0 = !{!"branch_weights", i32 1, i32 $TRAP_WEIGHT_RATIO}
        !1 = !{!"kwa"}
        !2 = !{!"context", !1, i64 0}
        !3 = !{!2, !2, i64 0}
        !4 = !{!"memory", !1, i64 0}
        !5 = !{!4, !4, i64 0}
        !6 = !{!"globals", !1, i64 0}
        !7 = !{!6, !6, i64 0}

        """.trimIndent()

/**
 * The exported entry point of the function at [index]: reads the arguments from 64-bit slots,
 * calls it and writes its result back. The outermost entry also sets the stack limit.
 */
private fun emitEntry(
    index: Int,
    type: FunctionType,
): String =
    buildString {
        fun slot(
            name: String,
            base: String,
            at: Int,
        ) = append("  $name = getelementptr inbounds i64, ptr $base, i64 $at\n")

        append("define void @").append(entrySymbol(index)).append("(ptr %ctx, ptr %args, ptr %results) #0 {\n")
        append("entry:\n")
        slot("%limitp", "%ctx", ContextSlot.STACK_LIMIT)
        append("  %limit = load i64, ptr %limitp, $TBAA_CONTEXT\n")
        append("  %outer = icmp eq i64 %limit, 0\n")
        append("  br i1 %outer, label %set, label %run\n")
        append("set:\n")
        append("  %frame = call ptr @llvm.frameaddress.p0(i32 0)\n")
        append("  %framei = ptrtoint ptr %frame to i64\n")
        slot("%budgetp", "%ctx", ContextSlot.STACK_BUDGET)
        append("  %budget = load i64, ptr %budgetp, $TBAA_CONTEXT\n")
        append("  %newlimit = sub i64 %framei, %budget\n")
        append("  store i64 %newlimit, ptr %limitp, $TBAA_CONTEXT\n")
        append("  br label %run\n")
        append("run:\n")
        val arguments =
            type.parameters.mapIndexed { at, parameter ->
                slot("%ap$at", "%args", at)
                append("  %as$at = load i64, ptr %ap$at\n")
                append(fromSlotText("%as$at", parameter, "%a$at"))
                "${parameter.llvm} %a$at"
            }
        val call = "call ${returnType(type)} ${functionSymbol(index)}(ptr %ctx${arguments.joinToString("") { ", $it" }})"
        val result = type.results.singleOrNull()
        if (result == null) {
            append("  $call\n")
        } else {
            append("  %r = $call\n")
            append(toSlotText("%r", result, "%rs"))
            append("  store i64 %rs, ptr %results\n")
        }
        append("  br i1 %outer, label %reset, label %done\n")
        append("reset:\n")
        append("  store i64 0, ptr %limitp, $TBAA_CONTEXT\n")
        append("  br label %done\n")
        append("done:\n")
        append("  ret void\n")
        append("}\n\n")
    }

/** Instructions that turn the slot [slot] into a value of [type] named [name]. */
private fun fromSlotText(
    slot: String,
    type: ValueType,
    name: String,
): String =
    when (type) {
        ValueType.I32 -> "  $name = trunc i64 $slot to i32\n"
        ValueType.I64 -> "  $name = add i64 $slot, 0\n"
        ValueType.F32 -> "  $name.bits = trunc i64 $slot to i32\n  $name = bitcast i32 $name.bits to float\n"
        ValueType.F64 -> "  $name = bitcast i64 $slot to double\n"
        else -> throw IllegalArgumentException("not a number type: ${type.text}")
    }

/** Instructions that turn [value] of [type] into a slot named [name], as `Store.toSlot` does. */
private fun toSlotText(
    value: String,
    type: ValueType,
    name: String,
): String =
    when (type) {
        ValueType.I32 -> "  $name = sext i32 $value to i64\n"
        ValueType.I64 -> "  $name = add i64 $value, 0\n"
        ValueType.F32 -> "  $name.bits = bitcast float $value to i32\n  $name = sext i32 $name.bits to i64\n"
        ValueType.F64 -> "  $name = bitcast double $value to i64\n"
        else -> throw IllegalArgumentException("not a number type: ${type.text}")
    }

/** A value on the compile-time operand stack: an SSA name or a literal constant. */
private class Operand(
    val type: ValueType,
    val ref: String,
)

private enum class ControlKind { FUNCTION, BLOCK, LOOP, IF }

private class Control(
    val kind: ControlKind,
    val parameters: List<ValueType>,
    val results: List<ValueType>,
    /** The operand stack height below the parameters. */
    val base: Int,
    /** Where a branch to this label jumps: the loop header, or the end. */
    val target: String,
    /** The allocas a branch stores its values in: the loop's parameters, or the results. */
    val slots: List<String>,
    /** For `if`: the label of the `else` branch and the parameters it starts with. */
    val elseLabel: String? = null,
    val ifParameters: List<Operand> = emptyList(),
) {
    /** Whether some branch (or a fall-through into a merge) reaches [target]. */
    var targeted = false
    var hasElse = false

    val branchTypes: List<ValueType> get() = if (kind == ControlKind.LOOP) parameters else results
}

private class FunctionEmitter(
    private val module: Module,
    private val index: Int,
    private val type: FunctionType,
    private val body: FunctionBody,
    private val compiled: Set<Int>,
) {
    private val code = StringBuilder()
    private val allocas = StringBuilder()
    private var temporaries = 0
    private var labels = 0
    private val stack = ArrayList<Operand>()
    private val controls = ArrayList<Control>()
    private var reachable = true

    /** How many blocks deep the skipped dead code is. */
    private var skipped = 0
    private val traps = LinkedHashSet<TrapKind>()
    private var scratchSlots = 0
    private val locals: List<ValueType> =
        type.parameters + body.locals.flatMap { group -> List(group.count.toInt()) { group.type } }

    fun emit(): String {
        controls += Control(ControlKind.FUNCTION, emptyList(), type.results, 0, "", emptyList())
        for (instruction in body.instructions) translate(instruction)
        if (reachable) emitReturn()

        val parameters = type.parameters.mapIndexed { at, parameter -> ", ${parameter.llvm} %p$at" }.joinToString("")
        return buildString {
            append("define internal ${returnType(type)} ${functionSymbol(index)}(ptr %ctx$parameters) #0 {\n")
            append("entry:\n")
            for ((at, local) in locals.withIndex()) append("  %l$at = alloca ${local.llvm}\n")
            append(allocas)
            if (scratchSlots > 0) append("  %scratch = alloca i64, i64 $scratchSlots\n")
            for ((at, local) in locals.withIndex()) {
                val value = if (at < type.parameters.size) "%p$at" else zero(local)
                append("  store ${local.llvm} $value, ptr %l$at\n")
            }
            // The stack check: compiled code recurses on the native stack, so it stops at the limit
            // the outermost entry set, with the trap the interpreter reports for deep recursion.
            append("  %frame = call ptr @llvm.frameaddress.p0(i32 0)\n")
            append("  %framei = ptrtoint ptr %frame to i64\n")
            append("  %limitp = getelementptr inbounds i64, ptr %ctx, i64 ${ContextSlot.STACK_LIMIT}\n")
            append("  %limit = load i64, ptr %limitp, $TBAA_CONTEXT\n")
            append("  %low = icmp ult i64 %framei, %limit\n")
            traps += TrapKind.CallStackExhausted
            append("  br i1 %low, label %${trapLabel(TrapKind.CallStackExhausted)}, label %body, $COLD\n")
            append("body:\n")
            append(code)
            for (kind in traps) {
                append("${trapLabel(kind)}:\n")
                append("  %trapp.${kind.name} = getelementptr inbounds i64, ptr %ctx, i64 ${ContextSlot.TRAP}\n")
                append("  store i64 ${trapCode(kind)}, ptr %trapp.${kind.name}, $TBAA_CONTEXT\n")
                append("  br label %trap_exit\n")
            }
            append("trap_exit:\n")
            val result = type.results.singleOrNull()
            append(if (result == null) "  ret void\n" else "  ret ${result.llvm} ${zero(result)}\n")
            append("}\n\n")
        }
    }

    private fun line(text: String) {
        code.append("  ").append(text).append('\n')
    }

    private fun label(name: String) {
        code.append(name).append(":\n")
    }

    private fun fresh(): String = "%t${temporaries++}"

    private fun newLabel(prefix: String): String = "$prefix${labels++}"

    /** Emits `<fresh> = [text]` and returns the fresh name. */
    private fun value(text: String): String {
        val name = fresh()
        line("$name = $text")
        return name
    }

    private fun pop(): Operand = stack.removeAt(stack.size - 1)

    private fun pop(count: Int): List<Operand> {
        val taken = stack.subList(stack.size - count, stack.size).toList()
        repeat(count) { stack.removeAt(stack.size - 1) }
        return taken
    }

    private fun push(
        type: ValueType,
        ref: String,
    ) {
        stack += Operand(type, ref)
    }

    private fun trapLabel(kind: TrapKind): String = "trap_${kind.name}"

    /** Branches to the trap [kind] when the i1 [condition] holds; code goes on after it otherwise. */
    private fun trapIf(
        condition: String,
        kind: TrapKind,
    ) {
        traps += kind
        val next = newLabel("ok")
        line("br i1 $condition, label %${trapLabel(kind)}, label %$next, $COLD")
        label(next)
    }

    /** Returns at once when the i1 [condition] holds: the trap code is already in the context. */
    private fun exitIf(condition: String) {
        val next = newLabel("ok")
        line("br i1 $condition, label %trap_exit, label %$next, $COLD")
        label(next)
    }

    private fun contextSlot(slot: Int): String = value("getelementptr inbounds i64, ptr %ctx, i64 $slot")

    private fun loadContext(
        slot: Int,
        llvmType: String,
    ): String {
        val pointer = contextSlot(slot)
        return value("load $llvmType, ptr $pointer, $TBAA_CONTEXT")
    }

    /** After a call into compiled code: returns at once if the callee trapped. */
    private fun checkTrap() {
        val code = loadContext(ContextSlot.TRAP, "i64")
        exitIf(value("icmp ne i64 $code, 0"))
    }

    private fun fromSlot(
        slot: String,
        type: ValueType,
    ): String =
        when (type) {
            ValueType.I32 -> value("trunc i64 $slot to i32")
            ValueType.I64 -> slot
            ValueType.F32 -> value("bitcast i32 ${value("trunc i64 $slot to i32")} to float")
            ValueType.F64 -> value("bitcast i64 $slot to double")
            else -> throw IllegalArgumentException("not a number type: ${type.text}")
        }

    private fun toSlot(operand: Operand): String =
        when (operand.type) {
            ValueType.I32 -> value("sext i32 ${operand.ref} to i64")
            ValueType.I64 -> operand.ref
            ValueType.F32 -> value("sext i32 ${value("bitcast float ${operand.ref} to i32")} to i64")
            ValueType.F64 -> value("bitcast double ${operand.ref} to i64")
            else -> throw IllegalArgumentException("not a number type: ${operand.type.text}")
        }

    private fun blockTypes(type: BlockType): Pair<List<ValueType>, List<ValueType>> =
        when (type) {
            BlockType.Empty -> Pair(emptyList(), emptyList())
            is BlockType.Value -> Pair(emptyList(), listOf(type.type))
            is BlockType.Function -> module.types[type.typeIndex.toInt()].let { Pair(it.parameters, it.results) }
        }

    private fun slotsFor(
        prefix: String,
        types: List<ValueType>,
    ): List<String> =
        types.mapIndexed { at, slotType ->
            val name = "%$prefix.$at"
            allocas.append("  $name = alloca ${slotType.llvm}\n")
            name
        }

    private fun storeInto(
        slots: List<String>,
        values: List<Operand>,
    ) {
        for ((at, operand) in values.withIndex()) line("store ${operand.type.llvm} ${operand.ref}, ptr ${slots[at]}")
    }

    private fun loadFrom(
        slots: List<String>,
        types: List<ValueType>,
    ) {
        for ((at, slotType) in types.withIndex()) push(slotType, value("load ${slotType.llvm}, ptr ${slots[at]}"))
    }

    private fun emitReturn() {
        val result = type.results.singleOrNull()
        if (result == null) line("ret void") else line("ret ${result.llvm} ${stack.last().ref}")
    }

    /** Emits a jump to the label [depth] levels out, carrying the values on top of the stack. */
    private fun emitBranch(depth: Int) {
        val control = controls[controls.size - 1 - depth]
        if (control.kind == ControlKind.FUNCTION) {
            emitReturn()
            return
        }
        val types = control.branchTypes
        storeInto(control.slots, stack.subList(stack.size - types.size, stack.size))
        control.targeted = true
        line("br label %${control.target}")
    }

    private fun translate(instruction: Instruction) {
        if (!reachable) {
            skip(instruction)
            return
        }
        when (instruction) {
            Instruction.Unreachable -> {
                traps += TrapKind.Unreachable
                line("br label %${trapLabel(TrapKind.Unreachable)}")
                reachable = false
            }

            Instruction.Nop -> {}

            is Instruction.Block -> {
                val (parameters, results) = blockTypes(instruction.type)
                val name = newLabel("block")
                controls +=
                    Control(ControlKind.BLOCK, parameters, results, stack.size - parameters.size, name, slotsFor(name, results))
            }

            is Instruction.Loop -> {
                val (parameters, results) = blockTypes(instruction.type)
                val name = newLabel("loop")
                val slots = slotsFor(name, parameters)
                storeInto(slots, pop(parameters.size))
                line("br label %$name")
                label(name)
                val base = stack.size
                loadFrom(slots, parameters)
                controls += Control(ControlKind.LOOP, parameters, results, base, name, slots)
            }

            is Instruction.If -> {
                val (parameters, results) = blockTypes(instruction.type)
                val condition = pop()
                val name = newLabel("if")
                val then = "$name.then"
                val otherwise = "$name.else"
                val test = value("icmp ne i32 ${condition.ref}, 0")
                line("br i1 $test, label %$then, label %$otherwise")
                label(then)
                controls +=
                    Control(
                        ControlKind.IF,
                        parameters,
                        results,
                        stack.size - parameters.size,
                        "$name.end",
                        slotsFor(name, results),
                        otherwise,
                        stack.subList(stack.size - parameters.size, stack.size).toList(),
                    )
            }

            Instruction.Else -> {
                elseBranch()
            }

            Instruction.End -> {
                end()
            }

            is Instruction.Br -> {
                emitBranch(instruction.label.toInt())
                reachable = false
            }

            is Instruction.BrIf -> {
                val condition = pop()
                val test = value("icmp ne i32 ${condition.ref}, 0")
                val taken = newLabel("taken")
                val next = newLabel("next")
                line("br i1 $test, label %$taken, label %$next")
                label(taken)
                emitBranch(instruction.label.toInt())
                label(next)
            }

            is Instruction.BrTable -> {
                val selector = pop()
                val name = newLabel("table")
                val cases = instruction.labels.indices.joinToString(" ") { "i32 $it, label %$name.$it" }
                line("switch i32 ${selector.ref}, label %$name.default [ $cases ]")
                for ((at, depth) in instruction.labels.withIndex()) {
                    label("$name.$at")
                    emitBranch(depth.toInt())
                }
                label("$name.default")
                emitBranch(instruction.default.toInt())
                reachable = false
            }

            Instruction.Return -> {
                emitReturn()
                reachable = false
            }

            is Instruction.Call -> {
                call(instruction.function.toInt())
            }

            is Instruction.CallIndirect -> {
                callIndirect(instruction.type.toInt(), instruction.table.toInt())
            }

            Instruction.Drop -> {
                pop()
            }

            Instruction.Select, is Instruction.SelectTyped -> {
                val condition = pop()
                val second = pop()
                val first = pop()
                val test = value("icmp ne i32 ${condition.ref}, 0")
                push(first.type, value("select i1 $test, ${first.type.llvm} ${first.ref}, ${first.type.llvm} ${second.ref}"))
            }

            is Instruction.LocalGet -> {
                val at = instruction.local.toInt()
                push(locals[at], value("load ${locals[at].llvm}, ptr %l$at"))
            }

            is Instruction.LocalSet -> {
                val operand = pop()
                line("store ${operand.type.llvm} ${operand.ref}, ptr %l${instruction.local}")
            }

            is Instruction.LocalTee -> {
                val operand = stack.last()
                line("store ${operand.type.llvm} ${operand.ref}, ptr %l${instruction.local}")
            }

            is Instruction.GlobalGet -> {
                val globalType = module.globalType(instruction.global)!!.valueType
                val slot = value("load i64, ptr ${globalPointer(instruction.global.toInt())}, $TBAA_GLOBALS")
                push(globalType, fromSlot(slot, globalType))
            }

            is Instruction.GlobalSet -> {
                val operand = pop()
                val slot = toSlot(operand)
                line("store i64 $slot, ptr ${globalPointer(instruction.global.toInt())}, $TBAA_GLOBALS")
            }

            is Instruction.Load -> {
                load(instruction.op, instruction.offset)
            }

            is Instruction.Store -> {
                store(instruction.op, instruction.offset)
            }

            Instruction.MemorySize -> {
                val pages = loadContext(ContextSlot.MEMORY_PAGES, "i64")
                push(ValueType.I32, value("trunc i64 $pages to i32"))
            }

            Instruction.MemoryGrow -> {
                val delta = pop()
                val callback = loadContext(ContextSlot.MEMORY_GROW, "ptr")
                push(ValueType.I32, value("call i32 $callback(ptr %ctx, i32 ${delta.ref})"))
            }

            Instruction.MemoryCopy -> {
                val (to, from, count) = pop(THREE)
                val length = value("zext i32 ${count.ref} to i64")
                val source = checkedRange(from, length)
                val destination = checkedRange(to, length)
                line("call void @llvm.memmove.p0.p0.i64(ptr $destination, ptr $source, i64 $length, i1 false)")
            }

            Instruction.MemoryFill -> {
                val (to, byte, count) = pop(THREE)
                val length = value("zext i32 ${count.ref} to i64")
                val destination = checkedRange(to, length)
                val fill = value("trunc i32 ${byte.ref} to i8")
                line("call void @llvm.memset.p0.i64(ptr $destination, i8 $fill, i64 $length, i1 false)")
            }

            is Instruction.I32Const -> {
                push(ValueType.I32, instruction.value.toString())
            }

            is Instruction.I64Const -> {
                push(ValueType.I64, instruction.value.toString())
            }

            is Instruction.F32Const -> {
                push(ValueType.F32, value("bitcast i32 ${instruction.bits} to float"))
            }

            is Instruction.F64Const -> {
                push(ValueType.F64, value("bitcast i64 ${instruction.bits} to double"))
            }

            is Instruction.Numeric -> {
                numeric(instruction.op)
            }

            else -> {
                throw IllegalStateException("unsupported instruction reached the emitter: $instruction")
            }
        }
    }

    /** Dead code after a branch: skipped up to the `else` or `end` that makes code reachable again. */
    private fun skip(instruction: Instruction) {
        when (instruction) {
            is Instruction.Block, is Instruction.Loop, is Instruction.If -> {
                skipped++
            }

            Instruction.Else -> {
                if (skipped == 0) elseBranch()
            }

            Instruction.End -> {
                if (skipped == 0) end() else skipped--
            }

            else -> {}
        }
    }

    private fun elseBranch() {
        val control = controls.last()
        if (reachable) {
            storeInto(control.slots, stack.subList(stack.size - control.results.size, stack.size))
            control.targeted = true
            line("br label %${control.target}")
        }
        control.hasElse = true
        while (stack.size > control.base) stack.removeAt(stack.size - 1)
        stack += control.ifParameters
        label(control.elseLabel!!)
        reachable = true
    }

    private fun end() {
        val control = controls.removeAt(controls.size - 1)
        when (control.kind) {
            ControlKind.LOOP -> {
                // The end of a loop is only reached by falling through, so the results stay where they are.
            }

            ControlKind.BLOCK -> {
                if (!control.targeted) return
                if (reachable) emitFallThrough(control)
                mergeAtEnd(control)
            }

            ControlKind.IF -> {
                if (reachable) emitFallThrough(control)
                if (!control.hasElse) {
                    // Without `else` the false branch passes its parameters through as the results.
                    label(control.elseLabel!!)
                    storeInto(control.slots, control.ifParameters)
                    control.targeted = true
                    line("br label %${control.target}")
                }
                mergeAtEnd(control)
            }

            ControlKind.FUNCTION -> {
                throw IllegalStateException("the function's own label is never closed by an end")
            }
        }
    }

    private fun emitFallThrough(control: Control) {
        storeInto(control.slots, stack.subList(stack.size - control.results.size, stack.size))
        control.targeted = true
        line("br label %${control.target}")
    }

    private fun mergeAtEnd(control: Control) {
        while (stack.size > control.base) stack.removeAt(stack.size - 1)
        label(control.target)
        if (control.targeted) {
            loadFrom(control.slots, control.results)
            reachable = true
        } else {
            line("unreachable")
            reachable = false
        }
    }

    private fun globalPointer(global: Int): String {
        val globals = loadContext(ContextSlot.GLOBALS, "ptr")
        return value("getelementptr inbounds i64, ptr $globals, i64 $global")
    }

    /** The address of [bytes] bytes at [address] + [offset], after the bounds check. */
    private fun checkedAccess(
        address: Operand,
        offset: UInt,
        bytes: Int,
    ): String {
        val start = value("zext i32 ${address.ref} to i64")
        val effective = if (offset == 0u) start else value("add i64 $start, $offset")
        val end = value("add i64 $effective, $bytes")
        val size = loadContext(ContextSlot.MEMORY_SIZE, "i64")
        trapIf(value("icmp ugt i64 $end, $size"), TrapKind.MemoryOutOfBounds)
        val base = loadContext(ContextSlot.MEMORY_BASE, "ptr")
        return value("getelementptr inbounds i8, ptr $base, i64 $effective")
    }

    /** The address of the [length] bytes (an i64) at [start], after the bounds check of a bulk operation. */
    private fun checkedRange(
        start: Operand,
        length: String,
    ): String {
        val from = value("zext i32 ${start.ref} to i64")
        val end = value("add i64 $from, $length")
        val size = loadContext(ContextSlot.MEMORY_SIZE, "i64")
        trapIf(value("icmp ugt i64 $end, $size"), TrapKind.MemoryOutOfBounds)
        val base = loadContext(ContextSlot.MEMORY_BASE, "ptr")
        return value("getelementptr inbounds i8, ptr $base, i64 $from")
    }

    private fun load(
        op: LoadOp,
        offset: UInt,
    ) {
        val pointer = checkedAccess(pop(), offset, op.bytes)
        val width = "i${op.bytes * I8_BITS}"
        val raw = value("load $width, ptr $pointer, align 1, $TBAA_MEMORY")
        val result =
            when (op) {
                LoadOp.I32Load, LoadOp.I64Load -> raw
                LoadOp.F32Load -> value("bitcast i32 $raw to float")
                LoadOp.F64Load -> value("bitcast i64 $raw to double")
                LoadOp.I32Load8S, LoadOp.I32Load16S -> value("sext $width $raw to i32")
                LoadOp.I32Load8U, LoadOp.I32Load16U -> value("zext $width $raw to i32")
                LoadOp.I64Load8S, LoadOp.I64Load16S, LoadOp.I64Load32S -> value("sext $width $raw to i64")
                LoadOp.I64Load8U, LoadOp.I64Load16U, LoadOp.I64Load32U -> value("zext $width $raw to i64")
            }
        push(op.type, result)
    }

    private fun store(
        op: StoreOp,
        offset: UInt,
    ) {
        val operand = pop()
        val pointer = checkedAccess(pop(), offset, op.bytes)
        val width = "i${op.bytes * I8_BITS}"
        val raw =
            when (op) {
                StoreOp.I32Store, StoreOp.I64Store -> operand.ref
                StoreOp.F32Store -> value("bitcast float ${operand.ref} to i32")
                StoreOp.F64Store -> value("bitcast double ${operand.ref} to i64")
                else -> value("trunc ${operand.type.llvm} ${operand.ref} to $width")
            }
        line("store $width $raw, ptr $pointer, align 1, $TBAA_MEMORY")
    }

    private fun call(function: Int) {
        val calleeType = module.functionType(function.toUInt())!!
        val arguments = pop(calleeType.parameters.size)
        if (function in compiled) {
            val list = arguments.joinToString("") { ", ${it.type.llvm} ${it.ref}" }
            // `notail`: a tail call would reuse the frame, and endless recursion would then loop forever
            // instead of reaching the stack limit and trapping.
            val text = "notail call ${returnType(calleeType)} ${functionSymbol(function)}(ptr %ctx$list)"
            val result = calleeType.results.singleOrNull()
            val name = if (result == null) null.also { line(text) } else value(text)
            checkTrap()
            if (result != null) push(result, name!!)
            return
        }
        callout(calleeType, arguments) { slots ->
            val callback = loadContext(ContextSlot.CALL, "ptr")
            value("call i32 $callback(ptr %ctx, i32 $function, ptr $slots)")
        }
    }

    private fun callIndirect(
        typeIndex: Int,
        table: Int,
    ) {
        val element = pop()
        val calleeType = module.types[typeIndex]
        val arguments = pop(calleeType.parameters.size)
        callout(calleeType, arguments) { slots ->
            val callback = loadContext(ContextSlot.CALL_INDIRECT, "ptr")
            value("call i32 $callback(ptr %ctx, i32 $typeIndex, i32 $table, i32 ${element.ref}, ptr $slots)")
        }
    }

    /**
     * A call through the runtime: the arguments go into the scratch slots, [invoke] emits the
     * callback and returns its status, and the results come back in the same slots.
     */
    private fun callout(
        calleeType: FunctionType,
        arguments: List<Operand>,
        invoke: (slots: String) -> String,
    ) {
        scratchSlots = maxOf(scratchSlots, calleeType.parameters.size, calleeType.results.size, 1)
        for ((at, argument) in arguments.withIndex()) {
            val slot = toSlot(argument)
            line("store i64 $slot, ptr ${value("getelementptr inbounds i64, ptr %scratch, i64 $at")}")
        }
        val status = invoke("%scratch")
        exitIf(value("icmp ne i32 $status, 0"))
        for ((at, result) in calleeType.results.withIndex()) {
            val slot = value("load i64, ptr ${value("getelementptr inbounds i64, ptr %scratch, i64 $at")}")
            push(result, fromSlot(slot, result))
        }
    }

    private fun intrinsic(
        name: String,
        type: ValueType,
        vararg operands: Operand,
        extra: String = "",
    ): String {
        val list = operands.joinToString(", ") { "${type.llvm} ${it.ref}" }
        val suffix = type.intrinsicSuffix
        return value("call ${type.llvm} @llvm.$name.$suffix($list$extra)")
    }

    /**
     * A float operation as a constrained intrinsic with strict exception semantics. LLVM's plain
     * `fsub x, 0.0`, `fmul x, 1.0`, `fdiv x, -1.0` or `fptrunc (fpext x)` may be folded to `x`
     * (or `fneg x`), which passes a signalling NaN through unchanged; Wasm requires the result to
     * be a quiet (arithmetic) NaN. With strict exceptions LLVM must keep the operation, since it
     * would raise the invalid-operation flag. A [rounding] operation also names the rounding mode.
     */
    private fun strict(
        name: String,
        result: ValueType,
        operand: ValueType,
        vararg operands: Operand,
        rounding: Boolean = true,
    ): String {
        val list = operands.joinToString(", ") { "${operand.llvm} ${it.ref}" }
        val suffix = if (result == operand) result.intrinsicSuffix else "${result.intrinsicSuffix}.${operand.intrinsicSuffix}"
        val mode = if (rounding) "metadata !\"round.tonearest\", " else ""
        return value("call ${result.llvm} @llvm.experimental.constrained.$name.$suffix($list, ${mode}metadata !\"fpexcept.strict\") #1")
    }

    /**
     * Wasm's `min` and `max`, spelled out: `llvm.minimum`/`llvm.maximum` cannot be selected by the
     * x86-64 backend in a `strictfp` function. A NaN operand gives a quiet NaN (the strict sum of
     * the operands); equal operands are combined bitwise, so that `min(-0, +0)` is `-0` and
     * `max(-0, +0)` is `+0`; otherwise the smaller or larger operand.
     */
    private fun minMax(
        type: ValueType,
        a: Operand,
        b: Operand,
        minimum: Boolean,
    ): String {
        val t = type.llvm
        val bits = if (type == ValueType.F32) "i32" else "i64"
        val unordered = value("fcmp uno $t ${a.ref}, ${b.ref}")
        val nan = strict("fadd", type, type, a, b)
        val equal = value("fcmp oeq $t ${a.ref}, ${b.ref}")
        val combined = value("${if (minimum) "or" else "and"} $bits ${value("bitcast $t ${a.ref} to $bits")}, ${value("bitcast $t ${b.ref} to $bits")}")
        val signed = value("bitcast $bits $combined to $t")
        val first = value("fcmp ${if (minimum) "olt" else "ogt"} $t ${a.ref}, ${b.ref}")
        val ordered = value("select i1 $equal, $t $signed, $t ${value("select i1 $first, $t ${a.ref}, $t ${b.ref}")}")
        return value("select i1 $unordered, $t $nan, $t $ordered")
    }

    private fun unary(
        result: ValueType,
        compute: (Operand) -> String,
    ) {
        val operand = pop()
        push(result, compute(operand))
    }

    private fun binary(
        result: ValueType,
        compute: (Operand, Operand) -> String,
    ) {
        val second = pop()
        val first = pop()
        push(result, compute(first, second))
    }

    private fun arithmetic(
        instruction: String,
        op: NumericOp,
    ) = binary(op.result) { a, b -> value("$instruction ${op.operand.llvm} ${a.ref}, ${b.ref}") }

    private fun compare(
        instruction: String,
        op: NumericOp,
    ) = binary(ValueType.I32) { a, b -> value("zext i1 ${value("$instruction ${op.operand.llvm} ${a.ref}, ${b.ref}")} to i32") }

    private fun shift(
        instruction: String,
        op: NumericOp,
    ) = binary(op.result) { a, b ->
        val mask = (if (op.operand == ValueType.I32) I32_BITS else I64_BITS) - 1
        val count = value("and ${op.operand.llvm} ${b.ref}, $mask")
        value("$instruction ${op.operand.llvm} ${a.ref}, $count")
    }

    private fun rotate(
        name: String,
        op: NumericOp,
    ) = binary(op.result) { a, b ->
        val t = op.operand.llvm
        value("call $t @llvm.$name.$t($t ${a.ref}, $t ${a.ref}, $t ${b.ref})")
    }

    private fun bitCount(
        name: String,
        op: NumericOp,
        zeroIsPoison: Boolean?,
    ) = unary(op.result) { a ->
        val t = op.operand.llvm
        val flag = if (zeroIsPoison == null) "" else ", i1 $zeroIsPoison"
        value("call $t @llvm.$name.$t($t ${a.ref}$flag)")
    }

    /** `div` and `rem`: trap on a zero divisor, and signed division on overflow. */
    private fun division(
        instruction: String,
        op: NumericOp,
    ) = binary(op.result) { a, b ->
        val t = op.operand.llvm
        trapIf(value("icmp eq $t ${b.ref}, 0"), TrapKind.IntegerDivideByZero)
        val signed = instruction == "sdiv" || instruction == "srem"
        if (!signed) return@binary value("$instruction $t ${a.ref}, ${b.ref}")
        val minimum = if (op.operand == ValueType.I32) Int.MIN_VALUE.toString() else Long.MIN_VALUE.toString()
        val overflow = value("and i1 ${value("icmp eq $t ${a.ref}, $minimum")}, ${value("icmp eq $t ${b.ref}, -1")}")
        if (instruction == "sdiv") {
            trapIf(overflow, TrapKind.IntegerOverflow)
            value("sdiv $t ${a.ref}, ${b.ref}")
        } else {
            // MIN rem -1 is 0 in Wasm but undefined in LLVM: divide by 1 instead, which also gives 0.
            value("srem $t ${a.ref}, ${value("select i1 $overflow, $t 1, $t ${b.ref}")}")
        }
    }

    /** A trapping float-to-integer truncation: NaN and out-of-range operands trap. */
    private fun truncate(
        op: NumericOp,
        signed: Boolean,
    ) = unary(op.result) { a ->
        val t = op.operand.llvm
        val range = TRUNCATION_RANGES.getValue(op)
        trapIf(value("fcmp uno $t ${a.ref}, ${a.ref}"), TrapKind.InvalidConversionToInteger)
        val lower = value("fcmp ${if (range.lowerInclusive) "oge" else "ogt"} $t ${a.ref}, ${hexDouble(range.lower)}")
        val upper = value("fcmp olt $t ${a.ref}, ${hexDouble(range.upper)}")
        val outside = value("xor i1 ${value("and i1 $lower, $upper")}, true")
        trapIf(outside, TrapKind.IntegerOverflow)
        value("${if (signed) "fptosi" else "fptoui"} $t ${a.ref} to ${op.result.llvm}")
    }

    private fun saturate(
        op: NumericOp,
        signed: Boolean,
    ) = unary(op.result) { a ->
        val name = if (signed) "fptosi" else "fptoui"
        val r = op.result.llvm
        value("call $r @llvm.$name.sat.$r.${op.operand.intrinsicSuffix}(${op.operand.llvm} ${a.ref})")
    }

    private fun cast(
        instruction: String,
        op: NumericOp,
    ) = unary(op.result) { a -> value("$instruction ${op.operand.llvm} ${a.ref} to ${op.result.llvm}") }

    /** `extend8_s` and friends: sign-extend the low [bits] bits in place. */
    private fun signExtend(
        bits: Int,
        op: NumericOp,
    ) = unary(op.result) { a ->
        val t = op.operand.llvm
        value("sext i$bits ${value("trunc $t ${a.ref} to i$bits")} to $t")
    }

    private fun numeric(op: NumericOp) {
        when (op) {
            NumericOp.I32Eqz, NumericOp.I64Eqz -> {
                unary(ValueType.I32) { a -> value("zext i1 ${value("icmp eq ${op.operand.llvm} ${a.ref}, 0")} to i32") }
            }

            NumericOp.I32Eq, NumericOp.I64Eq -> compare("icmp eq", op)
            NumericOp.I32Ne, NumericOp.I64Ne -> compare("icmp ne", op)
            NumericOp.I32LtS, NumericOp.I64LtS -> compare("icmp slt", op)
            NumericOp.I32LtU, NumericOp.I64LtU -> compare("icmp ult", op)
            NumericOp.I32GtS, NumericOp.I64GtS -> compare("icmp sgt", op)
            NumericOp.I32GtU, NumericOp.I64GtU -> compare("icmp ugt", op)
            NumericOp.I32LeS, NumericOp.I64LeS -> compare("icmp sle", op)
            NumericOp.I32LeU, NumericOp.I64LeU -> compare("icmp ule", op)
            NumericOp.I32GeS, NumericOp.I64GeS -> compare("icmp sge", op)
            NumericOp.I32GeU, NumericOp.I64GeU -> compare("icmp uge", op)
            NumericOp.F32Eq, NumericOp.F64Eq -> compare("fcmp oeq", op)
            NumericOp.F32Ne, NumericOp.F64Ne -> compare("fcmp une", op)
            NumericOp.F32Lt, NumericOp.F64Lt -> compare("fcmp olt", op)
            NumericOp.F32Gt, NumericOp.F64Gt -> compare("fcmp ogt", op)
            NumericOp.F32Le, NumericOp.F64Le -> compare("fcmp ole", op)
            NumericOp.F32Ge, NumericOp.F64Ge -> compare("fcmp oge", op)
            NumericOp.I32Clz, NumericOp.I64Clz -> bitCount("ctlz", op, false)
            NumericOp.I32Ctz, NumericOp.I64Ctz -> bitCount("cttz", op, false)
            NumericOp.I32Popcnt, NumericOp.I64Popcnt -> bitCount("ctpop", op, null)
            NumericOp.I32Add, NumericOp.I64Add -> arithmetic("add", op)
            NumericOp.I32Sub, NumericOp.I64Sub -> arithmetic("sub", op)
            NumericOp.I32Mul, NumericOp.I64Mul -> arithmetic("mul", op)
            NumericOp.I32DivS, NumericOp.I64DivS -> division("sdiv", op)
            NumericOp.I32DivU, NumericOp.I64DivU -> division("udiv", op)
            NumericOp.I32RemS, NumericOp.I64RemS -> division("srem", op)
            NumericOp.I32RemU, NumericOp.I64RemU -> division("urem", op)
            NumericOp.I32And, NumericOp.I64And -> arithmetic("and", op)
            NumericOp.I32Or, NumericOp.I64Or -> arithmetic("or", op)
            NumericOp.I32Xor, NumericOp.I64Xor -> arithmetic("xor", op)
            NumericOp.I32Shl, NumericOp.I64Shl -> shift("shl", op)
            NumericOp.I32ShrS, NumericOp.I64ShrS -> shift("ashr", op)
            NumericOp.I32ShrU, NumericOp.I64ShrU -> shift("lshr", op)
            NumericOp.I32Rotl, NumericOp.I64Rotl -> rotate("fshl", op)
            NumericOp.I32Rotr, NumericOp.I64Rotr -> rotate("fshr", op)
            NumericOp.F32Abs, NumericOp.F64Abs -> unary(op.result) { intrinsic("fabs", op.operand, it) }
            NumericOp.F32Neg, NumericOp.F64Neg -> unary(op.result) { value("fneg ${op.operand.llvm} ${it.ref}") }
            NumericOp.F32Ceil, NumericOp.F64Ceil -> unary(op.result) { intrinsic("ceil", op.operand, it) }
            NumericOp.F32Floor, NumericOp.F64Floor -> unary(op.result) { intrinsic("floor", op.operand, it) }
            NumericOp.F32Trunc, NumericOp.F64Trunc -> unary(op.result) { intrinsic("trunc", op.operand, it) }
            NumericOp.F32Nearest, NumericOp.F64Nearest -> unary(op.result) { intrinsic("roundeven", op.operand, it) }
            NumericOp.F32Sqrt, NumericOp.F64Sqrt -> unary(op.result) { strict("sqrt", op.result, op.operand, it) }
            NumericOp.F32Add, NumericOp.F64Add -> binary(op.result) { a, b -> strict("fadd", op.result, op.operand, a, b) }
            NumericOp.F32Sub, NumericOp.F64Sub -> binary(op.result) { a, b -> strict("fsub", op.result, op.operand, a, b) }
            NumericOp.F32Mul, NumericOp.F64Mul -> binary(op.result) { a, b -> strict("fmul", op.result, op.operand, a, b) }
            NumericOp.F32Div, NumericOp.F64Div -> binary(op.result) { a, b -> strict("fdiv", op.result, op.operand, a, b) }
            NumericOp.F32Min, NumericOp.F64Min -> binary(op.result) { a, b -> minMax(op.operand, a, b, minimum = true) }
            NumericOp.F32Max, NumericOp.F64Max -> binary(op.result) { a, b -> minMax(op.operand, a, b, minimum = false) }
            NumericOp.F32Copysign, NumericOp.F64Copysign ->
                binary(op.result) { a, b -> intrinsic("copysign", op.operand, a, b) }
            NumericOp.I32WrapI64 -> cast("trunc", op)
            NumericOp.I32TruncF32S, NumericOp.I32TruncF64S, NumericOp.I64TruncF32S, NumericOp.I64TruncF64S ->
                truncate(op, signed = true)
            NumericOp.I32TruncF32U, NumericOp.I32TruncF64U, NumericOp.I64TruncF32U, NumericOp.I64TruncF64U ->
                truncate(op, signed = false)
            NumericOp.I64ExtendI32S -> cast("sext", op)
            NumericOp.I64ExtendI32U -> cast("zext", op)
            NumericOp.F32ConvertI32S, NumericOp.F32ConvertI64S, NumericOp.F64ConvertI32S, NumericOp.F64ConvertI64S ->
                cast("sitofp", op)
            NumericOp.F32ConvertI32U, NumericOp.F32ConvertI64U, NumericOp.F64ConvertI32U, NumericOp.F64ConvertI64U ->
                cast("uitofp", op)
            NumericOp.F32DemoteF64 -> unary(op.result) { strict("fptrunc", op.result, op.operand, it) }
            NumericOp.F64PromoteF32 -> unary(op.result) { strict("fpext", op.result, op.operand, it, rounding = false) }
            NumericOp.I32ReinterpretF32, NumericOp.I64ReinterpretF64, NumericOp.F32ReinterpretI32,
            NumericOp.F64ReinterpretI64,
            -> cast("bitcast", op)
            NumericOp.I32Extend8S, NumericOp.I64Extend8S -> signExtend(I8_BITS, op)
            NumericOp.I32Extend16S, NumericOp.I64Extend16S -> signExtend(I16_BITS, op)
            NumericOp.I64Extend32S -> signExtend(I32_BITS, op)
            NumericOp.I32TruncSatF32S, NumericOp.I32TruncSatF64S, NumericOp.I64TruncSatF32S, NumericOp.I64TruncSatF64S ->
                saturate(op, signed = true)
            NumericOp.I32TruncSatF32U, NumericOp.I32TruncSatF64U, NumericOp.I64TruncSatF32U, NumericOp.I64TruncSatF64U ->
                saturate(op, signed = false)
        }
    }

    private companion object {
        const val THREE = 3
    }
}

/** The operands a trapping truncation accepts: above (or at) [lower] and below [upper]. */
private class TruncationRange(
    val lower: Double,
    val lowerInclusive: Boolean,
    val upper: Double,
)

private const val TWO_POW_31 = 2147483648.0
private const val TWO_POW_32 = 4294967296.0
private const val TWO_POW_63 = 9.223372036854775808E18
private const val TWO_POW_64 = 1.8446744073709551616E19
private const val UNSIGNED_LOWER = -1.0

/** -2^31 - 1: exact in f64 only, which is the only type it is used with. */
private const val I32_MIN_MINUS_ONE = -2147483649.0

private val TRUNCATION_RANGES: Map<NumericOp, TruncationRange> =
    mapOf(
        NumericOp.I32TruncF32S to TruncationRange(-TWO_POW_31, true, TWO_POW_31),
        NumericOp.I32TruncF64S to TruncationRange(I32_MIN_MINUS_ONE, false, TWO_POW_31),
        NumericOp.I32TruncF32U to TruncationRange(UNSIGNED_LOWER, false, TWO_POW_32),
        NumericOp.I32TruncF64U to TruncationRange(UNSIGNED_LOWER, false, TWO_POW_32),
        NumericOp.I64TruncF32S to TruncationRange(-TWO_POW_63, true, TWO_POW_63),
        NumericOp.I64TruncF64S to TruncationRange(-TWO_POW_63, true, TWO_POW_63),
        NumericOp.I64TruncF32U to TruncationRange(UNSIGNED_LOWER, false, TWO_POW_64),
        NumericOp.I64TruncF64U to TruncationRange(UNSIGNED_LOWER, false, TWO_POW_64),
    )

private const val HEX_RADIX = 16
private const val HEX_DOUBLE_DIGITS = 16

/** A float literal in LLVM's exact hexadecimal form: the bits of the value as a double. */
private fun hexDouble(value: Double): String =
    "0x" + value.toRawBits().toULong().toString(HEX_RADIX).uppercase().padStart(HEX_DOUBLE_DIGITS, '0')
