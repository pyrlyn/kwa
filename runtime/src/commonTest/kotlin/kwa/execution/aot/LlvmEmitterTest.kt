package kwa.execution.aot

import kwa.execution.mainFunction
import kwa.module.BlockType
import kwa.module.Instruction
import kwa.module.LaneOp
import kwa.module.LocalGroup
import kwa.module.NumericOp
import kwa.module.ConstExpression
import kwa.module.Global
import kwa.module.GlobalType
import kwa.module.TagType
import kwa.module.ValueType
import kwa.validation.body
import kwa.validation.testModule
import kwa.validation.validateModule
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private const val TRIPLE = "arm64-apple-macosx11.0.0"

class LlvmEmitterTest {
    @Test
    fun numericFunctionsAreCompiled() {
        val module =
            mainFunction(
                Instruction.LocalGet(0u),
                Instruction.LocalGet(1u),
                Instruction.Numeric(NumericOp.I32Add),
                parameters = listOf(ValueType.I32, ValueType.I32),
                results = listOf(ValueType.I32),
            )
        assertNull(unsupportedReason(module, module.types[0], module.code[0]))
        val emitted = emitLlvmModule(module, TRIPLE)
        assertEquals(listOf(0), emitted.compiled)
        assertEquals(emptyMap(), emitted.fallbacks)
        assertContains(emitted.text, "target triple = \"$TRIPLE\"")
        assertContains(emitted.text, "define internal i32 @kwa_f0(ptr %ctx, i32 %p0, i32 %p1)")
        assertContains(emitted.text, "define void @kwa_entry_0(ptr %ctx, ptr %args, ptr %results)")
        assertContains(emitted.text, "@kwa_abi_version = constant i32 $AOT_ABI_VERSION")
    }

    @Test
    fun recursionIsNeverATailCall() {
        val module = mainFunction(Instruction.Call(0u))
        assertContains(emitLlvmModule(module, TRIPLE).text, "notail call void @kwa_f0(ptr %ctx)")
    }

    @Test
    fun unsupportedFunctionsAreLeftToTheInterpreter() {
        val references = mainFunction(Instruction.RefNull(ValueType.FuncRef), Instruction.Drop)
        assertEquals(mapOf(0 to "reference instructions"), emitLlvmModule(references, TRIPLE).fallbacks)
        val vector =
            mainFunction(Instruction.V128Const(0, 0), Instruction.Lane(LaneOp.I32x4ExtractLane, 0), results = listOf(ValueType.I32))
        assertEquals("vector instructions", unsupportedReason(vector, vector.types[0], vector.code[0]))
        val twoResults =
            mainFunction(Instruction.I32Const(1), Instruction.I32Const(2), results = listOf(ValueType.I32, ValueType.I32))
        assertEquals("more than one result", unsupportedReason(twoResults, twoResults.types[0], twoResults.code[0]))
        val reference = mainFunction(parameters = listOf(ValueType.ExternRef))
        assertEquals("a parameter, result or local of type externref", unsupportedReason(reference, reference.types[0], reference.code[0]))
    }

    @Test
    fun functionsWithExceptionsOrTailCallsAreLeftToTheInterpreter() {
        val around =
            testModule(
                types = listOf(kwa.module.FunctionType(emptyList(), emptyList())),
                tags = listOf(TagType(1u)),
            )

        fun reason(vararg instructions: Instruction): Map<Int, String> {
            val module = mainFunction(*instructions, around = around)
            validateModule(module)
            return emitLlvmModule(module, TRIPLE).fallbacks
        }
        val exceptions = mapOf(0 to "exception instructions")
        assertEquals(exceptions, reason(Instruction.Throw(0u)))
        assertEquals(exceptions, reason(Instruction.TryTable(BlockType.Empty, emptyList()), Instruction.End))
        assertEquals(mapOf(0 to "tail calls"), reason(Instruction.ReturnCall(0u)))
    }

    @Test
    fun referenceTypedGlobalsFallBackToInterpreter() {
        val module =
            testModule(
                globals = listOf(Global(GlobalType(ValueType.FuncRef, mutable = true), ConstExpression(listOf(Instruction.RefNull(ValueType.FuncRef))))),
                functions = listOf(0u, 0u),
                types = listOf(kwa.module.FunctionType(emptyList(), emptyList())),
                code =
                    listOf(
                        body(Instruction.GlobalGet(0u), Instruction.Drop),
                        body(Instruction.GlobalGet(0u), Instruction.GlobalSet(0u)),
                    ),
            )
        validateModule(module)
        val emitted = emitLlvmModule(module, TRIPLE)
        assertEquals(emptyList(), emitted.compiled)
        assertNotNull(emitted.fallbacks[0])
        assertNotNull(emitted.fallbacks[1])
    }

    @Test
    fun excessiveLocalsFallBackToInterpreter() {
        val module = mainFunction(locals = listOf(LocalGroup(0x8000_0000u, ValueType.I32)))
        validateModule(module)
        val emitted = emitLlvmModule(module, TRIPLE)
        assertEquals(emptyList(), emitted.compiled)
        assertNotNull(emitted.fallbacks[0])
    }

    @Test
    fun aFunctionWithMoreLocalsThanAFrameHoldsIsLeftToTheInterpreter() {
        // Regression: the emitter expanded the locals, one alloca each, before anything bounded them.
        val module = mainFunction(locals = listOf(LocalGroup(UInt.MAX_VALUE, ValueType.I64)))
        assertEquals(mapOf(0 to "more locals than a frame holds"), emitLlvmModule(module, TRIPLE).fallbacks)
    }
}
