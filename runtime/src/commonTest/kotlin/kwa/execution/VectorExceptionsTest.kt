package kwa.execution

import kwa.module.BlockType
import kwa.module.CatchClause
import kwa.module.ElementMode
import kwa.module.ElementSegment
import kwa.module.Export
import kwa.module.ExternalKind
import kwa.module.FunctionBody
import kwa.module.FunctionType
import kwa.module.Import
import kwa.module.ImportDescriptor
import kwa.module.Instruction
import kwa.module.Instruction.Block
import kwa.module.Instruction.Br
import kwa.module.Instruction.BrIf
import kwa.module.Instruction.Call
import kwa.module.Instruction.Drop
import kwa.module.Instruction.End
import kwa.module.Instruction.I32Const
import kwa.module.Instruction.LocalGet
import kwa.module.Instruction.LocalSet
import kwa.module.Instruction.ReturnCall
import kwa.module.Instruction.ReturnCallIndirect
import kwa.module.Instruction.Throw
import kwa.module.Instruction.ThrowRef
import kwa.module.Instruction.TryTable
import kwa.module.Instruction.Unreachable
import kwa.module.Instruction.V128Const
import kwa.module.LocalGroup
import kwa.module.Module
import kwa.module.NumericOp
import kwa.module.TagType
import kwa.module.ValueType
import kwa.validation.ExnRef
import kwa.validation.FuncRef
import kwa.validation.I32
import kwa.validation.PROCEDURE
import kwa.validation.body
import kwa.validation.const
import kwa.validation.table
import kwa.validation.testModule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

// Exceptions and tail calls move values from one frame to another, so like the moves in
// [VectorTest] they must take both halves of a vector along. Every value has two different halves.

private val V128 = ValueType.V128
private val A = Value.V128(low = 0x0102030405060708, high = 0x1112131415161718)
private val B = Value.V128(low = 0x2122232425262728, high = 0x3132333435363738)
private val PUSH_A = V128Const(A.low, A.high)
private val PUSH_B = V128Const(B.low, B.high)

/** What the tag of these tests carries: vectors on both sides of a scalar. */
private val CARRIED = listOf(V128, I32, V128)
private val CARRIES = FunctionType(CARRIED, emptyList())
private val RETURNS_CARRIED = FunctionType(emptyList(), CARRIED)
private const val NUMBER = 7
private val PAYLOAD = listOf(A, i32(NUMBER), B)
private val PUSH_PAYLOAD = arrayOf(PUSH_A, I32Const(NUMBER), PUSH_B)

/** In [testModule]s below, type 0 is [PROCEDURE], type 1 [CARRIES] and type 2 [RETURNS_CARRIED]; main's follows. */
private val TYPES = listOf(PROCEDURE, CARRIES, RETURNS_CARRIED)
private const val PROCEDURE_TYPE: UInt = 0u
private const val CARRIES_TYPE: UInt = 1u
private const val RETURNS_TYPE: UInt = 2u
private const val TAG: UInt = 0u

/** More exceptions than the store gives handles to before it looks for unused ones. */
private const val MANY = 10_000

/** More registers than the value stack of a new interpreter has. */
private const val MANY_LOCALS: UInt = 2_000u

class VectorExceptionsTest {
    private fun catch(label: UInt) = listOf(CatchClause(TAG, withReference = false, label = label))

    /** A module that runs [main], the function after the [imports], a `() -> [results]`; [others] are `() -> ()`. */
    private fun module(
        results: List<ValueType>,
        main: FunctionBody,
        vararg others: FunctionBody,
        imports: List<Import> = emptyList(),
    ): Module =
        exportMain(
            testModule(
                types = TYPES + FunctionType(emptyList(), results),
                imports = imports,
                tags = listOf(TagType(CARRIES_TYPE)),
                functions = listOf(TYPES.size.toUInt()) + others.map { PROCEDURE_TYPE },
                code = listOf(main) + others,
            ),
        )

    /** `block (result v128 i32 v128) try_table (catch 0 0) [throwing] end unreachable end`. */
    private fun caught(vararg throwing: Instruction): Array<Instruction> =
        arrayOf(
            Block(BlockType.Function(RETURNS_TYPE)),
            TryTable(BlockType.Empty, catch(0u)),
            *throwing,
            End,
            Unreachable,
            End,
        )

    @Test
    fun aClauseGetsBothHalvesInTheFrameThatThrows() {
        assertEquals(PAYLOAD, run(module(CARRIED, body(*caught(*PUSH_PAYLOAD, Throw(TAG))))))
        // The label is the function itself.
        val returning = body(TryTable(BlockType.Empty, catch(0u)), *PUSH_PAYLOAD, Throw(TAG), End, Unreachable)
        assertEquals(PAYLOAD, run(module(CARRIED, returning)))
    }

    @Test
    fun aClauseGetsBothHalvesInACallersFrame() {
        val thrower = body(*PUSH_PAYLOAD, Throw(TAG))
        // The frame in between has other values where the clause of main puts the exception's.
        val between = FunctionBody(listOf(LocalGroup(8u, V128)), listOf(PUSH_B, LocalSet(0u), Call(2u)))
        assertEquals(PAYLOAD, run(module(CARRIED, body(*caught(Call(1u))), between, thrower)))
    }

    /**
     * Function 1 of this module gets vectors from nothing but its clause, which puts them above an
     * i32, from where a branch moves them down; it then throws them again. [thrower] throws first.
     */
    private fun vectorsOnlyFromAClause(vararg thrower: Instruction): Array<Instruction> =
        arrayOf(
            Block(BlockType.Function(RETURNS_TYPE)),
            I32Const(NUMBER),
            *caught(*thrower),
            Br(0u),
            End,
            Throw(TAG),
        )

    @Test
    fun aFunctionWhoseOnlyVectorsAreCaughtKeepsBothHalves() {
        val thrower = body(*PUSH_PAYLOAD, Throw(TAG))
        val module = module(emptyList(), body(*vectorsOnlyFromAClause(Call(1u))), thrower)
        assertEquals(PAYLOAD, assertFailsWith<GuestException> { run(module) }.exception.arguments)
    }

    @Test
    fun theHostMakesThrowsAndReadsExceptionsWithVectors() {
        val store = Store()
        val tag = store.tag(CARRIES)
        val made = store.exception(tag, PAYLOAD)
        assertEquals(PAYLOAD, made.arguments)

        // Nothing has made room for high halves when the clause gets the values.
        val host = store.hostFunction(PROCEDURE) { throw GuestException(made) }
        val imports =
            listOf(
                Import("env", "t", ImportDescriptor.Tag(TagType(CARRIES_TYPE))),
                Import("env", "f", ImportDescriptor.Function(PROCEDURE_TYPE)),
            )
        val module = module(emptyList(), body(*vectorsOnlyFromAClause(Call(0u))), imports = imports)
        val instance = instantiateValid(module, store) { _, name -> if (name == "t") tag else host }
        val thrown = assertFailsWith<GuestException> { instance.invoke(MAIN) }.exception
        assertEquals(PAYLOAD, thrown.arguments)
        assertSame(tag, thrown.tag)
    }

    @Test
    fun anExceptionCarriesAnotherOneNextToAVector() {
        val store = Store()
        val inner = store.exception(store.tag(PROCEDURE))
        val type = FunctionType(listOf(V128, ExnRef), emptyList())
        val tag = store.tag(type)
        val outer = store.exception(tag, listOf(A, Value.ExnRef(inner)))
        // Throws its parameter and returns what the clause gets: the values and the exception itself.
        val module =
            mainFunction(
                TryTable(BlockType.Empty, listOf(CatchClause(TAG, withReference = true, label = 0u))),
                LocalGet(0u),
                ThrowRef,
                End,
                Unreachable,
                parameters = listOf(ExnRef),
                results = listOf(V128, ExnRef, ExnRef),
                around =
                    testModule(
                        types = listOf(type),
                        imports = listOf(Import("env", "t", ImportDescriptor.Tag(TagType(1u)))),
                    ),
            )
        val results = instantiateValid(module, store) { _, _ -> tag }.invoke(MAIN, listOf(Value.ExnRef(outer)))
        assertEquals(A, results[0])
        assertSame(inner, (results[1] as Value.ExnRef).exception)
        assertSame(outer, (results[2] as Value.ExnRef).exception)
    }

    @Test
    fun aTailCallTakesBothHalvesAlong() {
        // (i32 v128 v128) -> (v128 v128): swaps the vectors as often as the number says, by tail calls.
        val types = listOf(FunctionType(listOf(I32, V128, V128), listOf(V128, V128)))

        fun swapping(vararg call: Instruction) =
            exportMain(
                testModule(
                    types = types,
                    functions = listOf(0u),
                    tables = listOf(table(FuncRef)),
                    elements =
                        listOf(
                            ElementSegment(
                                FuncRef,
                                ElementMode.Active(0u, const(I32Const(0))),
                                listOf(const(Instruction.RefFunc(0u))),
                            ),
                        ),
                    code =
                        listOf(
                            body(
                                Block(BlockType.Empty),
                                LocalGet(0u),
                                BrIf(0u),
                                LocalGet(1u),
                                LocalGet(2u),
                                Instruction.Return,
                                End,
                                LocalGet(0u),
                                I32Const(1),
                                numeric(NumericOp.I32Sub),
                                LocalGet(2u),
                                LocalGet(1u),
                                *call,
                            ),
                        ),
                ),
            )
        for (module in listOf(swapping(ReturnCall(0u)), swapping(I32Const(0), ReturnCallIndirect(0u, 0u)))) {
            assertEquals(listOf<Value>(B, A), run(module, i32(MANY + 1), A, B))
            assertEquals(listOf<Value>(A, B), run(module, i32(MANY), A, B))
        }
    }

    @Test
    fun aTailCalledFunctionStartsWithZeroLocalsAndRoomForItsVectors() {
        // main has no vector, so the high halves are there only once function 1 has made room.
        val locals = listOf(LocalGroup(MANY_LOCALS, V128))
        val last = MANY_LOCALS - 1u
        val dirty = FunctionBody(locals, listOf(PUSH_A, LocalSet(last), ReturnCall(2u)))
        val clean = FunctionBody(locals, listOf(LocalGet(last), I32Const(0), PUSH_B, Throw(TAG)))
        val module = module(emptyList(), body(ReturnCall(1u)), dirty, clean)
        val thrown = assertFailsWith<GuestException> { run(module) }.exception
        assertEquals(listOf(Value.V128(0, 0), i32(0), B), thrown.arguments)
    }

    @Test
    fun aTailCallToAHostFunctionPassesAndReturnsVectors() {
        val store = Store()
        val type = FunctionType(listOf(I32, V128), listOf(V128, I32))
        val seen = ArrayList<Value>()
        val host =
            store.hostFunction(type) { arguments ->
                seen += arguments
                listOf(B, i32(NUMBER))
            }

        // Function 0 is the import. Function 1 makes the tail call, as the entry frame or called by function 2.
        fun entry(main: UInt) =
            testModule(
                types = listOf(type),
                imports = listOf(Import("env", "f", ImportDescriptor.Function(0u))),
                functions = listOf(0u, 0u),
                code =
                    listOf(
                        body(PUSH_B, Drop, LocalGet(0u), LocalGet(1u), ReturnCall(0u)),
                        body(LocalGet(0u), LocalGet(1u), Call(1u)),
                    ),
            ).let { module ->
                module.copy(exports = listOf(Export(MAIN, ExternalKind.Function, main)))
            }
        for (main in listOf(1u, 2u)) {
            seen.clear()
            val instance = instantiateValid(entry(main), store) { _, _ -> host }
            assertEquals(listOf(B, i32(NUMBER)), instance.invoke(MAIN, listOf(i32(1), A)))
            assertEquals(listOf(i32(1), A), seen)
        }
    }

    @Test
    fun aTailCallOutOfTheEntryFrameKeepsTheExceptionsItReturns() {
        // The entry frame has no registers at all, so the search for unused handles cannot find the results.
        val store = Store()
        val tag = store.tag(PROCEDURE)
        val kept = store.exception(tag)
        val results = listOf(A, Value.ExnRef(kept), B)
        val type = FunctionType(emptyList(), results.map { it.type })
        val host =
            store.hostFunction(type) {
                repeat(MANY) { store.exceptions.slotOf(store.exception(tag)) }
                results
            }
        val module =
            mainFunction(
                ReturnCall(0u),
                results = type.results,
                around =
                    testModule(
                        types = listOf(type),
                        imports = listOf(Import("env", "f", ImportDescriptor.Function(1u))),
                    ),
            )
        assertEquals(results, instantiateValid(module, store) { _, _ -> host }.invoke(MAIN))
    }

    @Test
    fun aVectorThatLooksLikeAnExceptionReferenceOnlyKeepsItsEntry() {
        val store = Store()
        val tag = store.tag(PROCEDURE)
        val unused = List(MANY) { store.exception(tag).also(store.exceptions::slotOf) }
        val live = store.exception(tag)
        val named = MANY / 2
        val lookalike = Value.V128(low = named.toLong(), high = named + 1L)
        val signature = listOf(V128, ExnRef)
        val module = mainFunction(LocalGet(0u), LocalGet(1u), parameters = signature, results = signature)
        val (vector, reference) = instantiateValid(module, store).invoke(MAIN, listOf(lookalike, Value.ExnRef(live)))
        assertEquals(lookalike, vector)
        assertSame(live, (reference as Value.ExnRef).exception)
        // The low half keeps the entry of that number, which is harmless; the high halves are not looked at.
        assertEquals(named, unused[named].handle)
        assertTrue(unused[named + 1].handle < 0)
    }
}
