@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class, kotlin.native.concurrent.ObsoleteWorkersApi::class)

package kwa.execution

import kwa.execution.aot.trapCode
import kwa.module.FunctionType
import kwa.module.Import
import kwa.module.ImportDescriptor
import kwa.module.Instruction.Call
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
