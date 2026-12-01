package kwa.execution

import kwa.module.FunctionType
import kwa.module.Import
import kwa.module.ImportDescriptor
import kwa.module.Instruction.Call
import kwa.validation.testModule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

private class Stop : HostExit("stop")

class HostExitTest {
    /** A module whose [MAIN] calls the imported `env.f`, which runs [body]. */
    private fun callThrough(body: () -> Unit): Pair<Store, ModuleInstance> {
        val store = Store()
        val host = store.hostFunction(FunctionType(emptyList(), emptyList())) { body(); emptyList() }
        // The import uses type 0, main's own `() -> ()`, which the host function matches.
        val module = mainFunction(Call(0u), around = testModule(imports = listOf(Import("env", "f", ImportDescriptor.Function(0u)))))
        return store to instantiateValid(module, store) { _, _ -> host }
    }

    @Test
    fun aHostExitPassesThroughTheGuestUnchanged() {
        val stop = Stop()
        val (store, instance) = callThrough { throw stop }
        assertSame(stop, assertFailsWith<Stop> { instance.invoke(MAIN) })
        assertEquals(0, store.nesting)
    }

    @Test
    fun anyOtherExceptionIsATrap() {
        val (_, instance) = callThrough { throw IllegalStateException("broken") }
        val trap = assertTrap(TrapKind.HostFunction) { instance.invoke(MAIN) }
        assertEquals("host function failed: broken", trap.message)
    }
}
