@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class, kotlin.native.concurrent.ObsoleteWorkersApi::class)

package kwa.execution

import kwa.execution.aot.trapCode
import kwa.module.BlockType
import kwa.module.FunctionType
import kwa.module.Import
import kwa.module.ImportDescriptor
import kwa.module.Instruction.BrIf
import kwa.module.Instruction.Call
import kwa.module.Instruction.End
import kwa.module.Instruction.I32Const
import kwa.module.Instruction.LocalGet
import kwa.module.Instruction.LocalTee
import kwa.module.Instruction.Loop
import kwa.module.NumericOp
import kwa.validation.I32
import kwa.validation.testModule
import kotlin.concurrent.atomics.AtomicInt
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val WATCHDOG_TEST_TIMEOUT = 5.seconds
private const val POLL_MICROSECONDS = 1_000L

/** Long enough for the watchdog to start, and bounded: a missing checkpoint fails the test instead of hanging it. */
private const val MANY_ITERATIONS = 100_000_000

/** Counts parameter 0 down to zero and calls nothing. */
private val LONG_LOOP =
    mainFunction(
        Loop(BlockType.Empty),
        LocalGet(0u),
        I32Const(1),
        numeric(NumericOp.I32Sub),
        LocalTee(0u),
        BrIf(0u),
        End,
        parameters = listOf(I32),
    )

class InterruptTest {
    @Test
    fun watchdogInterruptsOnlyTheActiveCallWithoutGas() {
        val store = Store(StoreLimits(interruptible = true))
        val enteredHost = AtomicInt(0)
        val requestSent = AtomicInt(0)
        val host = store.hostFunction(FunctionType(emptyList(), emptyList())) {
            if (enteredHost.compareAndSet(0, 1)) {
                val stop = TimeSource.Monotonic.markNow() + WATCHDOG_TEST_TIMEOUT
                while (requestSent.load() == 0 && stop.hasNotPassedNow()) Worker.current.park(POLL_MICROSECONDS, false)
                assertEquals(1, requestSent.load(), "the watchdog did not signal before the test deadline")
            }
            emptyList()
        }
        val imports = listOf(Import("env", "f", ImportDescriptor.Function(0u)))
        val module = mainFunction(Call(0u), around = testModule(imports = imports))
        val instance = instantiateValid(module, store) { _, _ -> host }
        assertFalse(store.interrupt(), "an idle interrupt must not affect the next invocation")
        val watchdog = Worker.start()
        try {
            val result = watchdog.execute(TransferMode.SAFE, { Triple(store, enteredHost, requestSent) }) { (target, entered, sent) ->
                val stop = TimeSource.Monotonic.markNow() + WATCHDOG_TEST_TIMEOUT
                while (entered.load() == 0 && stop.hasNotPassedNow()) Worker.current.park(POLL_MICROSECONDS, false)
                val accepted = entered.load() != 0 && target.interrupt()
                sent.store(1)
                accepted
            }
            assertTrap(TrapKind.Interrupted) { instance.invoke(MAIN) }
            assertTrue(result.result)
            assertNull(store.gas)
            assertFalse(store.interrupt())
            assertEquals(emptyList(), instance.invoke(MAIN))
        } finally {
            watchdog.requestTermination().result
        }
    }

    @Test
    fun watchdogInterruptsALoopThatCallsNothing() {
        val store = Store(StoreLimits(interruptible = true))
        val instance = instantiateValid(LONG_LOOP, store)
        val watchdog = Worker.start()
        try {
            val result = watchdog.execute(TransferMode.SAFE, { store }) { target ->
                val stop = TimeSource.Monotonic.markNow() + WATCHDOG_TEST_TIMEOUT
                var recorded = target.interrupt()
                while (!recorded && stop.hasNotPassedNow()) {
                    Worker.current.park(POLL_MICROSECONDS, false)
                    recorded = target.interrupt()
                }
                recorded
            }
            assertTrap(TrapKind.Interrupted) { instance.invoke(MAIN, listOf(i32(MANY_ITERATIONS))) }
            assertTrue(result.result)
            assertEquals(emptyList(), instance.invoke(MAIN, listOf(i32(1))))
        } finally {
            watchdog.requestTermination().result
        }
    }

    @Test
    fun existingAotHostFailureCodeStaysStable() {
        assertEquals(13L, trapCode(TrapKind.HostFunction))
    }

    @Test
    fun defaultStoreDoesNotAcceptInterrupts() {
        val store = Store()
        assertFalse(store.interrupt())
        assertEquals(emptyList(), instantiateValid(mainFunction(), store).invoke(MAIN))
    }
}
