package kwa.execution

import kwa.module.BlockType
import kwa.module.FunctionBody
import kwa.module.FunctionType
import kwa.module.Import
import kwa.module.ImportDescriptor
import kwa.module.Instruction
import kwa.module.Instruction.Block
import kwa.module.Instruction.BrIf
import kwa.module.Instruction.Call
import kwa.module.Instruction.Drop
import kwa.module.Instruction.End
import kwa.module.Instruction.GlobalGet
import kwa.module.Instruction.GlobalSet
import kwa.module.Instruction.I32Const
import kwa.module.Instruction.If
import kwa.module.Instruction.Lane
import kwa.module.Instruction.LaneAccess
import kwa.module.Instruction.LocalGet
import kwa.module.Instruction.LocalSet
import kwa.module.Instruction.LocalTee
import kwa.module.Instruction.Select
import kwa.module.Instruction.Shuffle
import kwa.module.Instruction.V128Const
import kwa.module.Instruction.Vector
import kwa.module.Instruction.VectorLoad
import kwa.module.Instruction.VectorStore
import kwa.module.LaneAccessOp
import kwa.module.LaneOp
import kwa.module.LocalGroup
import kwa.module.NumericOp
import kwa.module.ValueType
import kwa.module.VectorLoadOp
import kwa.module.VectorOp
import kwa.validation.body
import kwa.validation.global
import kwa.validation.memory
import kwa.validation.testModule
import kotlin.test.Test
import kotlin.test.assertEquals

// The official tests cover every operator; these cover what moves a vector around in the engine,
// where a lost high half would be the mistake to expect. Every value has two different halves.

private val V128 = ValueType.V128
private val I32 = ValueType.I32
private val A = Value.V128(low = 0x0102030405060708, high = 0x1112131415161718)
private val B = Value.V128(low = 0x2122232425262728, high = 0x3132333435363738)
private val PUSH_A = V128Const(A.low, A.high)
private val PUSH_B = V128Const(B.low, B.high)

class VectorTest {
    @Test
    fun argumentsLocalsAndResultsKeepBothHalves() {
        val swap =
            mainFunction(
                LocalGet(1u),
                LocalSet(2u),
                LocalGet(0u),
                LocalTee(3u),
                Drop,
                LocalGet(2u),
                LocalGet(3u),
                I32Const(7),
                parameters = listOf(V128, V128),
                results = listOf(V128, V128, I32),
                locals = listOf(LocalGroup(2u, V128)),
            )
        assertEquals(listOf(B, A, i32(7)), run(swap, A, B))
    }

    @Test
    fun declaredLocalsStartAtZeroInEveryCall() {
        // Function 1 leaves a vector where the local of function 2 will be.
        val none = FunctionType(emptyList(), emptyList())
        val one = FunctionType(emptyList(), listOf(V128))
        val module =
            exportMain(
                testModule(
                    types = listOf(one, none),
                    functions = listOf(0u, 1u, 0u),
                    code =
                        listOf(
                            body(Call(1u), Call(2u)),
                            FunctionBody(listOf(LocalGroup(1u, V128)), listOf(PUSH_A, LocalSet(0u))),
                            FunctionBody(listOf(LocalGroup(1u, V128)), listOf(LocalGet(0u))),
                        ),
                ),
            )
        assertEquals(listOf<Value>(Value.V128(0, 0)), run(module))
    }

    @Test
    fun selectAndBranchesKeepBothHalves() {
        val select = mainFunction(PUSH_A, PUSH_B, LocalGet(0u), Select, parameters = listOf(I32), results = listOf(V128))
        assertEquals(listOf<Value>(A), run(select, i32(1)))
        assertEquals(listOf<Value>(B), run(select, i32(0)))

        // The branch carries a local's value into the block's own slot.
        val branch =
            mainFunction(
                Block(BlockType.Value(V128)),
                LocalGet(1u),
                LocalGet(0u),
                BrIf(0u),
                Drop,
                PUSH_B,
                End,
                parameters = listOf(I32, V128),
                results = listOf(V128),
            )
        assertEquals(listOf<Value>(A), run(branch, i32(1), A))
        assertEquals(listOf<Value>(B), run(branch, i32(0), A))

        val choose =
            mainFunction(
                LocalGet(0u),
                If(BlockType.Value(V128)),
                PUSH_A,
                Instruction.Else,
                PUSH_B,
                End,
                parameters = listOf(I32),
                results = listOf(V128),
            )
        assertEquals(listOf<Value>(B), run(choose, i32(0)))
    }

    @Test
    fun globalsHoldVectors() {
        val module =
            mainFunction(
                GlobalGet(0u),
                PUSH_B,
                GlobalSet(0u),
                GlobalGet(0u),
                results = listOf(V128, V128),
                around = testModule(globals = listOf(global(V128, PUSH_A, mutable = true))),
            )
        assertEquals(listOf<Value>(A, B), run(module))
    }

    @Test
    fun aFunctionWithoutVectorsCallsOneWithThem() {
        // Each level of the recursion is a scalar frame on top of a vector one, past the first size of the stack.
        val depth = 3000
        val scalar = FunctionType(listOf(I32), listOf(I32))
        val module =
            exportMain(
                testModule(
                    types = listOf(scalar),
                    functions = listOf(0u, 0u),
                    code =
                        listOf(
                            body(LocalGet(0u), Call(1u)),
                            FunctionBody(
                                listOf(LocalGroup(1u, V128)),
                                listOf(
                                    LocalGet(0u),
                                    Vector(VectorOp.I32x4Splat),
                                    LocalSet(1u),
                                    LocalGet(0u),
                                    If(BlockType.Value(I32)),
                                    LocalGet(0u),
                                    I32Const(1),
                                    numeric(NumericOp.I32Sub),
                                    Call(0u),
                                    Instruction.Else,
                                    I32Const(0),
                                    End,
                                    // The vector must have survived the calls below this one.
                                    LocalGet(1u),
                                    Lane(LaneOp.I32x4ExtractLane, 3),
                                    numeric(NumericOp.I32Add),
                                ),
                            ),
                        ),
                ),
            )
        assertEquals(listOf(i32(depth * (depth + 1) / 2)), run(module, i32(depth)))
    }

    @Test
    fun hostFunctionsTakeAndReturnVectors() {
        val store = Store()
        val type = FunctionType(listOf(I32, V128), listOf(V128, I32))
        val seen = ArrayList<Value>()
        val host =
            store.hostFunction(type) { arguments ->
                seen += arguments
                listOf(B, i32(5))
            }
        val module =
            exportMain(
                testModule(
                    types = listOf(type),
                    imports = listOf(Import("env", "f", ImportDescriptor.Function(0u))),
                    functions = listOf(0u),
                    code = listOf(body(LocalGet(0u), LocalGet(1u), Call(0u))),
                ),
            )
        val results = instantiateValid(module, store) { _, _ -> host }.invoke(MAIN, listOf(i32(3), A))
        assertEquals(listOf(B, i32(5)), results)
        assertEquals(listOf(i32(3), A), seen)
    }

    @Test
    fun memoryAccessesAreLittleEndianAndChecked() {
        val around = testModule(memories = listOf(memory()))
        val copy =
            mainFunction(
                I32Const(1),
                PUSH_A,
                VectorStore(0u, 2u),
                I32Const(3),
                VectorLoad(VectorLoadOp.V128Load, 0u, 0u),
                I32Const(18),
                PUSH_B,
                LaneAccess(LaneAccessOp.V128Load8Lane, 0u, 0u, 15),
                results = listOf(V128, V128),
                around = around,
            )
        val topByte = 0xFFL shl 56
        assertEquals(listOf<Value>(A, Value.V128(B.low, (B.high and topByte.inv()) or (0x11L shl 56))), run(copy))

        val load =
            mainFunction(
                LocalGet(0u),
                VectorLoad(VectorLoadOp.V128Load, 0u, 0u),
                Drop,
                parameters = listOf(I32),
                around = around,
            )
        run(load, i32(65520))
        assertTrap(TrapKind.MemoryOutOfBounds) { run(load, i32(65521)) }
        assertTrap(TrapKind.MemoryOutOfBounds) { run(load, i32(-1)) }
    }

    @Test
    fun theResultMayReplaceAnOperand() {
        // `local.set` makes the operator write the local it reads.
        val swapHalves = Shuffle(low = 0x0F0E0D0C0B0A0908, high = 0x0706050403020100)
        val module =
            mainFunction(
                LocalGet(0u),
                LocalGet(0u),
                swapHalves,
                LocalSet(0u),
                LocalGet(0u),
                LocalGet(0u),
                Vector(VectorOp.I8x16NarrowI16x8U),
                LocalSet(0u),
                LocalGet(0u),
                parameters = listOf(V128),
                results = listOf(V128),
            )
        assertEquals(listOf<Value>(Value.V128(5, 5)), run(module, Value.V128(0, 5)))
    }
}
