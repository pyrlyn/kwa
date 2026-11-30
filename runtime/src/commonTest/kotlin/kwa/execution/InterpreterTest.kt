package kwa.execution

import kwa.module.BlockType
import kwa.module.DataMode
import kwa.module.DataSegment
import kwa.module.ElementMode
import kwa.module.ElementSegment
import kwa.module.Export
import kwa.module.ExternalKind
import kwa.module.FunctionBody
import kwa.module.FunctionType
import kwa.module.GlobalType
import kwa.module.Import
import kwa.module.ImportDescriptor
import kwa.module.Instruction.Block
import kwa.module.Instruction.Br
import kwa.module.Instruction.BrIf
import kwa.module.Instruction.BrTable
import kwa.module.Instruction.Call
import kwa.module.Instruction.CallIndirect
import kwa.module.Instruction.Drop
import kwa.module.Instruction.Else
import kwa.module.Instruction.End
import kwa.module.Instruction.GlobalGet
import kwa.module.Instruction.GlobalSet
import kwa.module.Instruction.I32Const
import kwa.module.Instruction.I64Const
import kwa.module.Instruction.If
import kwa.module.Instruction.Load
import kwa.module.Instruction.LocalGet
import kwa.module.Instruction.LocalSet
import kwa.module.Instruction.LocalTee
import kwa.module.Instruction.Loop
import kwa.module.Instruction.MemoryCopy
import kwa.module.Instruction.MemoryFill
import kwa.module.Instruction.MemoryGrow
import kwa.module.Instruction.MemorySize
import kwa.module.Instruction.Return
import kwa.module.Instruction.Select
import kwa.module.Instruction.Store
import kwa.module.Instruction.TableGrow
import kwa.module.Instruction.TableSize
import kwa.module.Instruction.Unreachable
import kwa.module.LoadOp
import kwa.module.LocalGroup
import kwa.module.NumericOp
import kwa.module.StoreOp
import kwa.module.ValueType
import kwa.validation.F32
import kwa.validation.FuncRef
import kwa.validation.I32
import kwa.validation.I64
import kwa.validation.PROCEDURE
import kwa.validation.body
import kwa.validation.const
import kwa.validation.function
import kwa.validation.global
import kwa.validation.memory
import kwa.validation.table
import kwa.validation.testModule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private val I32_ADD = numeric(NumericOp.I32Add)
private val I32_SUB = numeric(NumericOp.I32Sub)
private val I32_MUL = numeric(NumericOp.I32Mul)
private val I32_EQZ = numeric(NumericOp.I32Eqz)
private val I32_RESULT = BlockType.Value(I32)
private val ONE_I32 = listOf(I32)
private val TWO_I32 = listOf(I32, I32)

private const val FACTORIAL_OF_10 = 3628800
private const val FIBONACCI_OF_20 = 6765

class InterpreterTest {
    @Test
    fun addsItsParameters() {
        val module = mainFunction(LocalGet(0u), LocalGet(1u), I32_ADD, parameters = TWO_I32, results = ONE_I32)
        assertEquals(listOf(i32(5)), run(module, i32(2), i32(3)))
    }

    @Test
    fun loopComputesAFactorial() {
        // local 1 = 1; loop { local 1 *= local 0; local 0 -= 1; br_if 0 (local 0 != 0) }
        val module =
            mainFunction(
                I32Const(1),
                LocalSet(1u),
                Loop(BlockType.Empty),
                LocalGet(1u),
                LocalGet(0u),
                I32_MUL,
                LocalSet(1u),
                LocalGet(0u),
                I32Const(1),
                I32_SUB,
                LocalTee(0u),
                BrIf(0u),
                End,
                LocalGet(1u),
                parameters = ONE_I32,
                results = ONE_I32,
                locals = listOf(LocalGroup(1u, I32)),
            )
        assertEquals(listOf(i32(FACTORIAL_OF_10)), run(module, i32(10)))
    }

    @Test
    fun recursiveCallsComputeFibonacci() {
        // fib(n) = n < 2 ? n : fib(n - 1) + fib(n - 2)
        val module =
            mainFunction(
                LocalGet(0u),
                I32Const(2),
                numeric(NumericOp.I32LtS),
                If(I32_RESULT),
                LocalGet(0u),
                Else,
                LocalGet(0u),
                I32Const(1),
                I32_SUB,
                Call(0u),
                LocalGet(0u),
                I32Const(2),
                I32_SUB,
                Call(0u),
                I32_ADD,
                End,
                parameters = ONE_I32,
                results = ONE_I32,
            )
        assertEquals(listOf(i32(FIBONACCI_OF_20)), run(module, i32(20)))
    }

    @Test
    fun branchesCarryTheirValuesOut() {
        // block (result i32) { 7; 8; br 0 } leaves only 8: the branch drops what lies below its value.
        val module = mainFunction(Block(I32_RESULT), I32Const(7), I32Const(8), Br(0u), End, results = ONE_I32)
        assertEquals(listOf(i32(8)), run(module))
    }

    @Test
    fun brTablePicksATargetOrTheDefault() {
        // Returns 10 for 0, 11 for 1 and 12 for anything else.
        val module =
            mainFunction(
                Block(BlockType.Empty),
                Block(BlockType.Empty),
                Block(BlockType.Empty),
                LocalGet(0u),
                BrTable(listOf(0u, 1u), 2u),
                End,
                I32Const(10),
                Return,
                End,
                I32Const(11),
                Return,
                End,
                I32Const(12),
                parameters = ONE_I32,
                results = ONE_I32,
            )
        assertEquals(listOf(i32(10)), run(module, i32(0)))
        assertEquals(listOf(i32(11)), run(module, i32(1)))
        assertEquals(listOf(i32(12)), run(module, i32(2)))
        assertEquals(listOf(i32(12)), run(module, i32(-1)))
    }

    @Test
    fun ifWithoutElseSkipsItsBody() {
        val module =
            mainFunction(
                I32Const(1),
                LocalSet(1u),
                LocalGet(0u),
                If(BlockType.Empty),
                I32Const(2),
                LocalSet(1u),
                End,
                LocalGet(1u),
                parameters = ONE_I32,
                results = ONE_I32,
                locals = listOf(LocalGroup(1u, I32)),
            )
        assertEquals(listOf(i32(1)), run(module, i32(0)))
        assertEquals(listOf(i32(2)), run(module, i32(1)))
    }

    @Test
    fun multiValueBlocksTakeAndReturnSeveralValues() {
        // block (param i32 i32) (result i32 i32) swaps nothing but must keep both values.
        val swap = FunctionType(TWO_I32, TWO_I32)
        val module =
            mainFunction(
                I32Const(1),
                I32Const(2),
                Block(BlockType.Function(1u)),
                Br(0u),
                End,
                I32_SUB,
                results = ONE_I32,
                around = testModule(types = listOf(swap)),
            )
        assertEquals(listOf(i32(-1)), run(module))
    }

    @Test
    fun selectAndDrop() {
        val module =
            mainFunction(
                I32Const(1),
                I32Const(2),
                LocalGet(0u),
                Select,
                I32Const(3),
                Drop,
                parameters = ONE_I32,
                results = ONE_I32,
            )
        assertEquals(listOf(i32(1)), run(module, i32(1)))
        assertEquals(listOf(i32(2)), run(module, i32(0)))
    }

    @Test
    fun unreachableTraps() {
        assertTrap(TrapKind.Unreachable) { run(mainFunction(Unreachable)) }
    }

    @Test
    fun infiniteRecursionExhaustsTheStack() {
        assertTrap(TrapKind.CallStackExhausted) { run(mainFunction(Call(0u))) }
    }

    @Test
    fun memoryLoadsStoresAndGrows() {
        val module =
            mainFunction(
                I32Const(8),
                I64Const(-2),
                Store(StoreOp.I64Store, 0u, 0u),
                I32Const(0),
                Load(LoadOp.I32Load8U, 0u, 8u), // 0xFE
                I32Const(4),
                Load(LoadOp.I32Load16S, 0u, 5u), // bytes 9 and 10, 0xFFFF sign-extended: -1
                I32_ADD,
                I32Const(1),
                MemoryGrow,
                I32_ADD, // grew from 1 page: + 1
                MemorySize,
                I32_ADD, // now 2 pages: + 2
                results = ONE_I32,
                around = testModule(memories = listOf(memory(min = 1u, max = 2u))),
            )
        assertEquals(listOf(i32(0xFE - 1 + 1 + 2)), run(module))
    }

    @Test
    fun memoryGrowFailsPastTheMaximum() {
        val module =
            mainFunction(
                I32Const(2),
                MemoryGrow,
                results = ONE_I32,
                around = testModule(memories = listOf(memory(min = 1u, max = 2u))),
            )
        assertEquals(listOf(i32(-1)), run(module))
    }

    @Test
    fun outOfBoundsAccessTraps() {
        val around = testModule(memories = listOf(memory(min = 1u)))
        // The last four bytes of the page are fine; one byte further is not.
        val inBounds =
            mainFunction(
                I32Const(PAGE_SIZE - Int.SIZE_BYTES),
                Load(LoadOp.I32Load, 0u, 0u),
                results = ONE_I32,
                around = around,
            )
        assertEquals(listOf(i32(0)), run(inBounds))
        val outOfBounds =
            mainFunction(
                I32Const(PAGE_SIZE - Int.SIZE_BYTES),
                Load(LoadOp.I32Load, 0u, 1u),
                results = ONE_I32,
                around = around,
            )
        assertTrap(TrapKind.MemoryOutOfBounds) { run(outOfBounds) }
        // The offset is added as an unsigned 33-bit sum, not wrapped.
        val wrapped = mainFunction(I32Const(-1), Load(LoadOp.I32Load8U, 0u, 1u), results = ONE_I32, around = around)
        assertTrap(TrapKind.MemoryOutOfBounds) { run(wrapped) }
    }

    @Test
    fun bulkMemoryFillsAndCopies() {
        val module =
            mainFunction(
                I32Const(0),
                I32Const(0x2A),
                I32Const(4),
                MemoryFill,
                I32Const(2),
                I32Const(0),
                I32Const(4),
                MemoryCopy, // overlapping
                I32Const(5),
                Load(LoadOp.I32Load8U, 0u, 0u),
                results = ONE_I32,
                around = testModule(memories = listOf(memory(min = 1u))),
            )
        assertEquals(listOf(i32(0x2A)), run(module))
        val outOfBounds =
            mainFunction(
                I32Const(PAGE_SIZE),
                I32Const(0),
                I32Const(1),
                MemoryFill,
                around = testModule(memories = listOf(memory(min = 1u))),
            )
        assertTrap(TrapKind.MemoryOutOfBounds) { run(outOfBounds) }
    }

    @Test
    fun dataSegmentsInitializeMemory() {
        val data = DataSegment(DataMode.Active(0u, const(I32Const(3))), byteArrayOf(1, 2))
        val module =
            mainFunction(
                I32Const(4),
                Load(LoadOp.I32Load8U, 0u, 0u),
                results = ONE_I32,
                around = testModule(memories = listOf(memory(min = 1u)), data = listOf(data)),
            )
        assertEquals(listOf(i32(2)), run(module))
    }

    @Test
    fun dataSegmentOutOfBoundsFailsInstantiation() {
        val data = DataSegment(DataMode.Active(0u, const(I32Const(PAGE_SIZE))), byteArrayOf(1))
        val module = mainFunction(around = testModule(memories = listOf(memory(min = 1u)), data = listOf(data)))
        assertTrap(TrapKind.MemoryOutOfBounds) { instantiateValid(module) }
    }

    @Test
    fun globalsAreReadAndWritten() {
        val module =
            mainFunction(
                GlobalGet(0u),
                I64Const(1),
                numeric(NumericOp.I64Add),
                GlobalSet(0u),
                GlobalGet(0u),
                results = listOf(I64),
                around = testModule(globals = listOf(global(I64, I64Const(41), mutable = true))),
            )
        val instance = instantiateValid(module)
        assertEquals(listOf(i64(42)), instance.invoke(MAIN))
        assertEquals(listOf(i64(43)), instance.invoke(MAIN))
    }

    @Test
    fun startFunctionRunsAtInstantiation() {
        val module =
            function(
                I32Const(7),
                GlobalSet(0u),
                around = testModule(globals = listOf(global(I32, I32Const(0), mutable = true))),
            ).copy(start = 0u, exports = listOf(Export("g", ExternalKind.Global, 0u)))
        val instance = instantiateValid(module)
        assertEquals(i32(7), (instance.export("g") as GlobalInstance).value)
    }

    @Test
    fun startFunctionTrapFailsInstantiation() {
        val module = function(Unreachable).copy(start = 0u)
        assertTrap(TrapKind.Unreachable) { instantiateValid(module) }
    }

    private fun callIndirectModule(elementFunction: UInt): kwa.module.Module {
        // Function 0 (main) calls table slot `local 0` as `[] -> [i32]`; function 1 returns 5;
        // function 2 has another type. The table has 3 slots, slot 0 holds [elementFunction].
        val returnsI32 = FunctionType(emptyList(), ONE_I32)
        return exportMain(
            testModule(
                types = listOf(FunctionType(ONE_I32, ONE_I32), returnsI32, PROCEDURE),
                functions = listOf(0u, 1u, 2u),
                tables = listOf(table(min = 3u)),
                elements =
                    listOf(
                        ElementSegment(
                            FuncRef,
                            ElementMode.Active(0u, const(I32Const(0))),
                            listOf(const(kwa.module.Instruction.RefFunc(elementFunction))),
                        ),
                    ),
                code =
                    listOf(
                        body(LocalGet(0u), CallIndirect(1u, 0u)),
                        body(I32Const(5)),
                        body(),
                    ),
            ),
        )
    }

    @Test
    fun callIndirectChecksTheSlot() {
        assertEquals(listOf(i32(5)), run(callIndirectModule(1u), i32(0)))
        assertTrap(TrapKind.UninitializedElement) { run(callIndirectModule(1u), i32(1)) }
        assertTrap(TrapKind.UndefinedElement) { run(callIndirectModule(1u), i32(3)) }
        assertTrap(TrapKind.IndirectCallTypeMismatch) { run(callIndirectModule(2u), i32(0)) }
    }

    @Test
    fun tablesGrow() {
        val module =
            mainFunction(
                kwa.module.Instruction.RefNull(ValueType.FuncRef),
                I32Const(2),
                TableGrow(0u),
                TableSize(0u),
                I32_ADD,
                results = ONE_I32,
                around = testModule(tables = listOf(table(min = 1u, max = 3u))),
            )
        assertEquals(listOf(i32(1 + 3)), run(module))
    }

    @Test
    fun hostFunctionsAreImported() {
        val store = Store()
        var seen = 0
        val host =
            store.hostFunction(FunctionType(ONE_I32, ONE_I32)) { arguments ->
                seen = (arguments.single() as Value.I32).value
                listOf(i32(seen * 2))
            }
        val module =
            exportMain(
                testModule(
                    types = listOf(FunctionType(ONE_I32, ONE_I32)),
                    imports = listOf(Import("env", "double", ImportDescriptor.Function(0u))),
                    functions = listOf(0u),
                    code = listOf(body(LocalGet(0u), Call(0u), I32Const(1), I32_ADD)),
                ),
            )
        val instance =
            instantiateValid(module, store) { from, name ->
                if (from == "env" &&
                    name == "double"
                ) {
                    host
                } else {
                    null
                }
            }
        assertEquals(listOf(i32(43)), instance.invoke(MAIN, listOf(i32(21))))
        assertEquals(21, seen)
    }

    @Test
    fun hostExceptionsBecomeTraps() {
        val store = Store()
        val host = store.hostFunction(PROCEDURE) { throw IllegalStateException("boom") }
        val module =
            exportMain(
                testModule(
                    types = listOf(PROCEDURE),
                    imports = listOf(Import("env", "f", ImportDescriptor.Function(0u))),
                    functions = listOf(0u),
                    code = listOf(body(Call(0u))),
                ),
            )
        val instance = instantiateValid(module, store) { _, _ -> host }
        val trap = assertTrap(TrapKind.HostFunction) { instance.invoke(MAIN) }
        assertTrue("boom" in trap.message.orEmpty())
    }

    @Test
    fun linkingChecksImports() {
        val module = testModule(imports = listOf(Import("env", "g", ImportDescriptor.Global(GlobalType(I32, false)))))
        val missing = assertFailsWith<LinkException> { instantiateValid(module) }
        assertEquals(LinkError.UnknownImport, missing.error)
        val store = Store()
        val wrongType = store.global(GlobalType(F32, false), Value.f32(1f))
        val incompatible = assertFailsWith<LinkException> { instantiateValid(module, store) { _, _ -> wrongType } }
        assertEquals(LinkError.IncompatibleImportType, incompatible.error)
        val memoryImport = testModule(imports = listOf(Import("env", "m", ImportDescriptor.Memory(memory(min = 2u)))))
        val small = store.memory(memory(min = 1u))
        assertFailsWith<LinkException> { instantiateValid(memoryImport, store) { _, _ -> small } }
    }

    @Test
    fun argumentsMustMatchTheParameters() {
        val module = mainFunction(parameters = ONE_I32)
        assertFailsWith<IllegalArgumentException> { run(module, i64(1)) }
        assertFailsWith<IllegalArgumentException> { run(module) }
    }

    @Test
    fun functionBodiesAreReusedAcrossCalls() {
        val instance = instantiateValid(mainFunction(LocalGet(0u), parameters = ONE_I32, results = ONE_I32))
        repeat(2) { assertEquals(listOf(i32(it)), instance.invoke(MAIN, listOf(i32(it)))) }
    }

    @Test
    fun unusedBodyIsNotCompiled() {
        // A function that is never called costs nothing at instantiation.
        val module =
            mainFunction(
                around =
                    testModule(
                        functions = listOf(0u),
                        code = listOf(FunctionBody(emptyList(), listOf(Unreachable))),
                    ),
            )
        assertEquals(emptyList<Value>(), run(module))
    }
}
