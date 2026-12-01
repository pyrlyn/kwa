package kwa.wasi

import kwa.execution.Store
import kwa.execution.Trap
import kwa.execution.TrapKind
import kwa.execution.instantiate
import kwa.module.DataMode
import kwa.module.DataSegment
import kwa.module.Export
import kwa.module.ExternalKind
import kwa.module.FunctionType
import kwa.module.Import
import kwa.module.ImportDescriptor
import kwa.module.Instruction.Call
import kwa.module.Instruction.Drop
import kwa.module.Instruction.I32Const
import kwa.module.Instruction.Unreachable
import kwa.module.Module
import kwa.module.ValueType
import kwa.validation.body
import kwa.validation.const
import kwa.validation.memory
import kwa.validation.testModule
import kwa.validation.validateModule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private const val MESSAGE = "hello from a guest\n"
private const val MESSAGE_AT = 16
private const val WRITTEN_AT = 8
private const val EXIT_CODE = 7

private val I32 = ValueType.I32

/**
 * A WASI command built by hand: `_start` writes [MESSAGE] to standard output with fd_write, then
 * calls proc_exit with [EXIT_CODE] if [exit] is set, or traps if [trap] is set.
 */
private fun helloModule(
    exit: Boolean,
    trap: Boolean = false,
): Module {
    val iovec = ByteArray(8)
    iovec[0] = MESSAGE_AT.toByte()
    iovec[4] = MESSAGE.length.toByte()
    val tail =
        when {
            exit -> listOf(I32Const(EXIT_CODE), Call(1u))
            trap -> listOf(Unreachable)
            else -> emptyList()
        }
    return testModule(
        types =
            listOf(
                FunctionType(listOf(I32, I32, I32, I32), listOf(I32)),
                FunctionType(listOf(I32), emptyList()),
                FunctionType(emptyList(), emptyList()),
            ),
        imports =
            listOf(
                Import(WASI_PREVIEW1_MODULE, "fd_write", ImportDescriptor.Function(0u)),
                Import(WASI_PREVIEW1_MODULE, "proc_exit", ImportDescriptor.Function(1u)),
            ),
        functions = listOf(2u),
        memories = listOf(memory()),
        exports = listOf(Export(START_EXPORT, ExternalKind.Function, 2u), Export(MEMORY_EXPORT, ExternalKind.Memory, 0u)),
        code = listOf(body(*(listOf(I32Const(1), I32Const(0), I32Const(1), I32Const(WRITTEN_AT), Call(0u), Drop) + tail).toTypedArray())),
        data =
            listOf(
                DataSegment(DataMode.Active(0u, const(I32Const(0))), iovec),
                DataSegment(DataMode.Active(0u, const(I32Const(MESSAGE_AT))), MESSAGE.encodeToByteArray()),
            ),
    )
}

class WasiCommandTest {
    private fun run(module: Module): Pair<Int, String> {
        validateModule(module)
        val stdout = CapturedOutput()
        val wasi = Wasi(WasiConfig(ManualClock(), SeededRandom(SEED), stdout = stdout))
        val store = Store()
        val instance = store.instantiate(module, wasi.imports(store))
        return wasi.start(instance) to stdout.text()
    }

    @Test
    fun aCommandWritesAndExits() {
        assertEquals(EXIT_CODE to MESSAGE, run(helloModule(exit = true)))
    }

    @Test
    fun returningFromStartIsSuccess() {
        assertEquals(0 to MESSAGE, run(helloModule(exit = false)))
    }

    @Test
    fun aTrapIsNotAnExit() {
        val trap = assertFailsWith<Trap> { run(helloModule(exit = false, trap = true)) }
        assertEquals(TrapKind.Unreachable, trap.kind)
    }

    @Test
    fun aModuleWithoutMemoryCannotBeBound() {
        val wasi = Wasi(WasiConfig(ManualClock(), SeededRandom(SEED)))
        val store = Store()
        val instance = store.instantiate(testModule(), wasi.imports(store))
        assertFailsWith<IllegalArgumentException> { wasi.bind(instance) }
    }
}
