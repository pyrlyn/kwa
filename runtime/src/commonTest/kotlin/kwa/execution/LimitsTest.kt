package kwa.execution

import kwa.module.BlockType
import kwa.module.Instruction.Br
import kwa.module.Instruction.BrIf
import kwa.module.Instruction.Else
import kwa.module.Instruction.End
import kwa.module.Instruction.If
import kwa.module.Instruction.LocalSet
import kwa.module.LocalGroup
import kwa.module.Instruction.I32Const
import kwa.module.Instruction.Load
import kwa.module.Instruction.LocalGet
import kwa.module.Instruction.LocalTee
import kwa.module.Instruction.Loop
import kwa.module.Instruction.MemoryGrow
import kwa.module.Instruction.MemorySize
import kwa.module.Instruction.RefNull
import kwa.module.Instruction.Store as StoreInstruction
import kwa.module.Instruction.TableGrow
import kwa.module.Instruction.TableSize
import kwa.module.LoadOp
import kwa.module.Module
import kwa.module.NumericOp
import kwa.module.StoreOp
import kwa.validation.FuncRef
import kwa.validation.I32
import kwa.validation.memory
import kwa.validation.table
import kwa.validation.testModule
import kwa.validation.validateModule
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

private const val PLENTY = 1_000_000L

/** `i32.const 1 i32.const 2 i32.add` and the function's `end`. */
private const val ADD_COST = 4L

/** `local.get`, `i32.const`, `i32.sub`, `local.tee` and `br_if` in each loop iteration. */
private const val ITERATION_COST = 5L
private const val FEW_ITERATIONS = 5
private const val MORE_ITERATIONS = 10

/** A cap of a few bytes, below one page. */
private const val SUB_PAGE_BYTES = 1000

private val ONE_I32 = listOf(I32)

private val ADD = mainFunction(I32Const(1), I32Const(2), numeric(NumericOp.I32Add), results = ONE_I32)

/** `(loop (br 0))`, forever. */
private val SPIN = mainFunction(Loop(BlockType.Empty), Br(0u), End)

/** Counts parameter 0 down to zero. */
private val COUNT_DOWN =
    mainFunction(
        Loop(BlockType.Empty),
        LocalGet(0u),
        I32Const(1),
        numeric(NumericOp.I32Sub),
        LocalTee(0u),
        BrIf(0u),
        End,
        parameters = ONE_I32,
    )

/** Enough straight-line padding to put an `else` at every position around a growth of the code array. */
private const val MAX_PADDING = 40
private const val ELSE_VALUE = 888

/**
 * [padding] increments of local 0, then `(if (i32.const 0) (then (local.set 0 (i32.const 888)))
 * (else (br 0)))` and one more increment, twice; returns local 0.
 */
private fun ifElseAfter(padding: Int): Module {
    val increment = listOf(LocalGet(0u), I32Const(1), numeric(NumericOp.I32Add), LocalSet(0u))
    val ifElse =
        listOf(I32Const(0), If(BlockType.Empty), I32Const(ELSE_VALUE), LocalSet(0u), Else, Br(0u), End) + increment
    val body = List(padding) { increment }.flatten() + ifElse + ifElse + LocalGet(0u)
    return mainFunction(*body.toTypedArray(), results = ONE_I32, locals = listOf(LocalGroup(1u, I32)))
}

/** The same countdown with a fused compare-and-branch: `local.get`, `i32.const`, `i32.sub`, `local.tee`, `i32.const`, `i32.gt_s`, `br_if`. */
private const val FUSED_ITERATION_COST = 7L

private val COUNT_DOWN_FUSED =
    mainFunction(
        Loop(BlockType.Empty),
        LocalGet(0u),
        I32Const(1),
        numeric(NumericOp.I32Sub),
        LocalTee(0u),
        I32Const(0),
        numeric(NumericOp.I32GtS),
        BrIf(0u),
        End,
        parameters = ONE_I32,
    )

/** One group of this many locals takes five bytes of a module; no frame can hold them. */
private val TOO_MANY_LOCALS = listOf(LocalGroup(UInt.MAX_VALUE, I32))

private fun metered(gas: Long): Store = Store(StoreLimits(gas = gas))

private fun withMemory(
    min: UInt,
    vararg instructions: kwa.module.Instruction,
): Module = mainFunction(*instructions, results = ONE_I32, around = testModule(memories = listOf(memory(min = min))))

private fun capped(bytes: Int): Store = Store(StoreLimits(maxMemoryBytes = bytes.toLong()))

/** A cap on table elements, and the size two tables have when they use it up together. */
private const val TABLE_CAP = 10L
private const val HALF_TABLE_CAP = 5u

/** The declared maximum of the endlessly growing table: a missing cap then fails the test instead of hanging it. */
private const val TABLE_BACKSTOP = 100u

private fun tableCapped(elements: Long): Store = Store(StoreLimits(maxTableElements = elements))

/** `table.grow` by [delta] null references; leaves the old size or -1. */
private fun growTable(
    delta: Int,
    table: UInt = 0u,
): List<kwa.module.Instruction> = listOf(RefNull(FuncRef), I32Const(delta), TableGrow(table))

private fun withTables(
    sizes: List<UInt>,
    body: List<kwa.module.Instruction>,
    max: UInt? = null,
): Module =
    mainFunction(
        *body.toTypedArray(),
        results = ONE_I32,
        around = testModule(tables = sizes.map { table(min = it, max = max) }),
    )

private fun lines(
    module: Module,
    metered: Boolean = false,
    interruptible: Boolean = false,
): List<String> {
    validateModule(module)
    return disassemble(compileFunction(module, module.types[0], module.code[0], metered, interruptible))
}

private fun names(
    module: Module,
    metered: Boolean = false,
    interruptible: Boolean = false,
): List<String> = lines(module, metered, interruptible).map { it.substringAfter(": ").substringBefore(' ') }

class LimitsTest {
    @Test
    fun everyInstructionCostsOneUnitOfGas() {
        val store = metered(PLENTY)
        assertEquals(listOf(i32(3)), instantiateValid(ADD, store).invoke(MAIN))
        assertEquals(PLENTY - ADD_COST, store.gas)
    }

    @Test
    fun exactlyEnoughGasIsEnough() {
        val store = metered(ADD_COST)
        assertEquals(listOf(i32(3)), instantiateValid(ADD, store).invoke(MAIN))
        assertEquals(0L, store.gas)
        val short = metered(ADD_COST - 1)
        assertTrap(TrapKind.OutOfGas) { instantiateValid(ADD, short).invoke(MAIN) }
    }

    @Test
    fun aLoopIsChargedForEveryIteration() {
        fun used(iterations: Int): Long {
            val store = metered(PLENTY)
            instantiateValid(COUNT_DOWN, store).invoke(MAIN, listOf(i32(iterations)))
            return PLENTY - store.gas!!
        }
        assertEquals(ITERATION_COST * (MORE_ITERATIONS - FEW_ITERATIONS), used(MORE_ITERATIONS) - used(FEW_ITERATIONS))
    }

    @Test
    fun aFusedCompareAndBranchCostsTwoInstructions() {
        // Regression: the `br_if` fused into the comparison was not charged.
        fun used(iterations: Int): Long {
            val store = metered(PLENTY)
            instantiateValid(COUNT_DOWN_FUSED, store).invoke(MAIN, listOf(i32(iterations)))
            return PLENTY - store.gas!!
        }
        assertEquals(
            FUSED_ITERATION_COST * (MORE_ITERATIONS - FEW_ITERATIONS),
            used(MORE_ITERATIONS) - used(FEW_ITERATIONS),
        )
    }

    @Test
    fun anEndlessLoopRunsOutOfGasAndCanBeRefilled() {
        val store = metered(PLENTY)
        val instance = instantiateValid(SPIN, store)
        val trap = assertTrap(TrapKind.OutOfGas) { instance.invoke(MAIN) }
        assertContains(trap.message.orEmpty(), "out of gas")
        assertEquals(0L, store.gas)
        val counter = instantiateValid(COUNT_DOWN, store)
        assertTrap(TrapKind.OutOfGas) { counter.invoke(MAIN, listOf(i32(1))) }
        store.gas = PLENTY
        counter.invoke(MAIN, listOf(i32(MORE_ITERATIONS)))
        assertFalse(store.gas == PLENTY)
    }

    @Test
    fun meteredCodeComputesWhatUnmeteredCodeDoes() {
        // Regression: the label of an `else` was written into the old code array when emitting its
        // `gas` grew the array, leaving the `if` branching to -1.
        for (padding in 0..MAX_PADDING) {
            val module = ifElseAfter(padding)
            val expected = run(module)
            assertEquals(listOf(i32(padding + 2)), expected)
            assertEquals(expected, instantiateValid(module, metered(PLENTY)).invoke(MAIN), "padding $padding")
        }
    }

    @Test
    fun onlyMeteredCodeHasGasInstructions() {
        assertFalse("gas" in names(COUNT_DOWN, metered = false))
        val metered = names(COUNT_DOWN, metered = true)
        assertEquals("gas", metered.first())
        assertEquals(listOf("gas", "gas", "gas"), metered.filter { it == "gas" }, "entry, loop header, after br_if")
    }

    @Test
    fun onlyInterruptibleCodeHasCheckpoints() {
        assertFalse("interrupt" in names(COUNT_DOWN))
        assertFalse("interrupt" in names(COUNT_DOWN, metered = true))
        val checked = names(COUNT_DOWN, interruptible = true)
        assertEquals(listOf("interrupt", "interrupt"), checked.take(2), "entry, loop header")
        assertEquals(2, checked.count { it == "interrupt" })
        val branch = lines(COUNT_DOWN, interruptible = true).single { "br_nez" in it }
        assertEquals("1", branch.substringAfterLast(' '), "the loop branches back to its checkpoint")
        val both = names(COUNT_DOWN, metered = true, interruptible = true)
        assertEquals(listOf("gas", "interrupt", "gas", "interrupt"), both.take(4))
    }

    @Test
    fun checkpointsChangeNeitherResultsNorGas() {
        for (padding in 0..MAX_PADDING) {
            val module = ifElseAfter(padding)
            val expected = run(module)
            val interruptible = Store(StoreLimits(interruptible = true))
            assertEquals(expected, instantiateValid(module, interruptible).invoke(MAIN), "padding $padding")
        }
        val arguments = listOf(i32(MORE_ITERATIONS))
        val plain = metered(PLENTY)
        instantiateValid(COUNT_DOWN, plain).invoke(MAIN, arguments)
        val both = Store(StoreLimits(gas = PLENTY, interruptible = true))
        instantiateValid(COUNT_DOWN, both).invoke(MAIN, arguments)
        assertEquals(plain.gas, both.gas)
    }

    @Test
    fun anUnmeteredStoreHasNoGas() {
        val store = Store()
        assertNull(store.gas)
        assertFailsWith<IllegalStateException> { store.gas = PLENTY }
        assertFailsWith<IllegalArgumentException> { metered(PLENTY).gas = -1 }
        assertFailsWith<IllegalArgumentException> { StoreLimits(gas = -1) }
        assertFailsWith<IllegalArgumentException> { StoreLimits(maxMemoryBytes = -1) }
        assertFailsWith<IllegalArgumentException> { StoreLimits(maxTableElements = -1) }
    }

    @Test
    fun memoryGrowStopsAtTheCap() {
        val grow = withMemory(1u, I32Const(1), MemoryGrow)
        val instance = instantiateValid(grow, capped(2 * PAGE_SIZE))
        assertEquals(listOf(i32(1)), instance.invoke(MAIN))
        assertEquals(listOf(i32(-1)), instance.invoke(MAIN))
        assertEquals(2, (instance.memories[0]).pages)
    }

    @Test
    fun aMemoryLargerThanTheCapDoesNotInstantiate() {
        val module = withMemory(2u, MemorySize)
        assertTrap(TrapKind.ResourceLimit) { instantiateValid(module, capped(PAGE_SIZE)) }
        assertEquals(listOf(i32(2)), instantiateValid(module, capped(2 * PAGE_SIZE)).invoke(MAIN))
    }

    @Test
    fun aGuestThatGrowsATableWithoutEndStopsAtTheCap() {
        // (loop (br_if 0 (i32.ne (table.grow (ref.null func) (i32.const 1)) (i32.const -1)))) (table.size)
        val growUntilRefused =
            listOf(Loop(BlockType.Empty)) + growTable(1) +
                listOf(I32Const(-1), numeric(NumericOp.I32Ne), BrIf(0u), End, TableSize(0u))
        val instance = instantiateValid(withTables(listOf(1u), growUntilRefused, max = TABLE_BACKSTOP), tableCapped(TABLE_CAP))
        assertEquals(listOf(i32(TABLE_CAP.toInt())), instance.invoke(MAIN))
        assertEquals(TABLE_CAP.toInt(), instance.tables[0].size)
    }

    @Test
    fun theTableCapCountsEveryTableOfTheStore() {
        val store = tableCapped(TABLE_CAP)
        val first = instantiateValid(withTables(listOf(HALF_TABLE_CAP, 1u), body = growTable(1, table = 1u)), store)
        val second = instantiateValid(withTables(listOf(HALF_TABLE_CAP - 2u), body = growTable(1)), store)
        assertEquals(listOf(i32(1)), first.invoke(MAIN))
        assertEquals(listOf(i32(-1)), second.invoke(MAIN), "the other instance used the last element")
        assertEquals(listOf(i32(-1)), first.invoke(MAIN))
        assertTrap(TrapKind.ResourceLimit) { store.table(table(min = 1u)) }
        assertEquals(0, store.table(table(min = 0u)).size)
    }

    @Test
    fun aRefusedGrowthLeavesTheRestOfTheTableCapFree() {
        val store = tableCapped(TABLE_CAP)
        val greedy = instantiateValid(withTables(listOf(HALF_TABLE_CAP), body = growTable(TABLE_CAP.toInt())), store)
        assertEquals(listOf(i32(-1)), greedy.invoke(MAIN))
        val modest = instantiateValid(withTables(listOf(0u), body = growTable(HALF_TABLE_CAP.toInt())), store)
        assertEquals(listOf(i32(0)), modest.invoke(MAIN))
    }

    @Test
    fun aGrowthPastTheDeclaredMaximumDoesNotUseUpTheCap() {
        val store = tableCapped(TABLE_CAP)
        val bounded = store.table(table(min = 1u, max = 1u))
        assertEquals(-1, bounded.grow(1, NULL_REFERENCE))
        assertEquals((TABLE_CAP - 1).toInt(), store.table(table(min = (TABLE_CAP - 1).toUInt())).size)
    }

    @Test
    fun aTableLargerThanTheCapDoesNotInstantiate() {
        val module = withTables(listOf(HALF_TABLE_CAP + 1u, HALF_TABLE_CAP), body = listOf(TableSize(0u)))
        assertTrap(TrapKind.ResourceLimit) { instantiateValid(module, tableCapped(TABLE_CAP)) }
        val size = (HALF_TABLE_CAP + 1u).toInt()
        assertEquals(listOf(i32(size)), instantiateValid(module, tableCapped(TABLE_CAP + 1)).invoke(MAIN))
    }

    @Test
    fun aFunctionWithMoreLocalsThanAFrameHoldsTrapsWhenCalled() {
        // Regression: the locals were expanded into a list first, which failed or exhausted the host's memory.
        val module = mainFunction(locals = TOO_MANY_LOCALS)
        val instance = instantiateValid(module)
        val trap = assertTrap(TrapKind.CallStackExhausted) { instance.invoke(MAIN) }
        assertContains(trap.message.orEmpty(), "the value stack is full")
    }

    @Test
    fun aCapBelowOnePageGivesASubPageMemory() {
        val store = capped(SUB_PAGE_BYTES)
        assertEquals(listOf(i32(1)), instantiateValid(withMemory(1u, MemorySize), store).invoke(MAIN))
        val last = SUB_PAGE_BYTES - Int.SIZE_BYTES
        val roundTrip =
            withMemory(
                1u,
                I32Const(last),
                I32Const(-1),
                StoreInstruction(StoreOp.I32Store, 0u, 0u),
                I32Const(last),
                Load(LoadOp.I32Load, 0u, 0u),
            )
        assertEquals(listOf(i32(-1)), instantiateValid(roundTrip, store).invoke(MAIN))
        val past = withMemory(1u, I32Const(last + 1), Load(LoadOp.I32Load, 0u, 0u))
        assertTrap(TrapKind.MemoryOutOfBounds) { instantiateValid(past, store).invoke(MAIN) }
        val grow = instantiateValid(withMemory(1u, I32Const(0), MemoryGrow), store)
        assertEquals(listOf(i32(1)), grow.invoke(MAIN), "growing by nothing")
        val growOne = instantiateValid(withMemory(1u, I32Const(1), MemoryGrow), store)
        assertEquals(listOf(i32(-1)), growOne.invoke(MAIN))
    }

    @Test
    fun functionWithExcessiveLocalsTrapsCleanly() {
        val overflow = mainFunction(locals = listOf(LocalGroup(0x8000_0000u, I32)))
        assertTrap(TrapKind.CallStackExhausted) { instantiateValid(overflow).invoke(MAIN) }
        val overStack = mainFunction(locals = listOf(LocalGroup((MAX_STACK_SLOTS + 1).toUInt(), I32)))
        assertTrap(TrapKind.CallStackExhausted) { instantiateValid(overStack).invoke(MAIN) }
    }
}
