package kwa.execution

import kwa.module.BlockType
import kwa.module.CatchClause
import kwa.module.ElementMode
import kwa.module.ElementSegment
import kwa.module.Export
import kwa.module.ExternalKind
import kwa.module.FunctionType
import kwa.module.GlobalType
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
import kwa.module.Instruction.LocalGet
import kwa.module.Instruction.LocalSet
import kwa.module.Instruction.LocalTee
import kwa.module.Instruction.Loop
import kwa.module.Instruction.RefNull
import kwa.module.Instruction.ReturnCall
import kwa.module.Instruction.ReturnCallIndirect
import kwa.module.Instruction.Throw
import kwa.module.Instruction.ThrowRef
import kwa.module.Instruction.TryTable
import kwa.module.Instruction.Unreachable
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
import kwa.validation.global
import kwa.validation.table
import kwa.validation.testModule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private val EMPTY = BlockType.Empty
private val I32_RESULT = BlockType.Value(I32)
private val ONE_I32 = listOf(I32)
private val I32_ADD = numeric(NumericOp.I32Add)
private val I32_SUB = numeric(NumericOp.I32Sub)

/** `(i32) -> ()`, the type of a tag that carries one number. */
private val CARRIES_I32 = FunctionType(ONE_I32, emptyList())

/** Type 1 of the modules below is [PROCEDURE] and type 2 [CARRIES_I32]; type 0 is the main function's. */
private val TYPES = listOf(PROCEDURE, CARRIES_I32)
private val TAGS = listOf(TagType(1u), TagType(2u))
private const val EMPTY_TAG: UInt = 0u
private const val I32_TAG: UInt = 1u

private const val CAUGHT = 40
private const val NOT_CAUGHT = 1
private const val PAYLOAD = 7

/** More exceptions than the store gives handles to before it looks for unused ones. */
private const val MANY = 10_000

/** Deeper than [MAX_CALL_DEPTH] nested calls. */
private const val MANY_TAIL_CALLS = 1_000_000

private fun catch(
    tag: UInt?,
    label: UInt = 0u,
) = CatchClause(tag, withReference = false, label = label)

private fun catchRef(
    tag: UInt?,
    label: UInt = 0u,
) = CatchClause(tag, withReference = true, label = label)

class ExceptionsTest {
    /** Functions after main: [others], all `() -> ()`. */
    private fun around(vararg others: Array<Instruction>): Module =
        testModule(
            types = TYPES,
            tags = TAGS,
            functions = others.map { 1u },
            code = others.map { body(*it) },
        )

    @Test
    fun aClauseGetsTheValuesOfTheException() {
        // block (result i32) try_table (catch 1 0) i32.const 7 throw 1 end unreachable end i32.const 40 i32.add
        val module =
            mainFunction(
                Block(I32_RESULT),
                TryTable(EMPTY, listOf(catch(I32_TAG))),
                I32Const(PAYLOAD),
                Throw(I32_TAG),
                End,
                Unreachable,
                End,
                I32Const(CAUGHT),
                I32_ADD,
                results = ONE_I32,
                around = around(),
            )
        assertEquals(listOf(i32(CAUGHT + PAYLOAD)), run(module))
    }

    @Test
    fun theValuesBelowTheLabelSurviveTheException() {
        // The local is read before the block and written inside it: the read keeps the old value.
        val module =
            mainFunction(
                LocalGet(0u),
                Block(I32_RESULT),
                TryTable(EMPTY, listOf(catch(I32_TAG))),
                I32Const(1),
                LocalSet(0u),
                I32Const(PAYLOAD),
                Throw(I32_TAG),
                End,
                Unreachable,
                End,
                I32_ADD,
                LocalGet(0u),
                I32_ADD,
                parameters = ONE_I32,
                results = ONE_I32,
                around = around(),
            )
        assertEquals(listOf(i32(CAUGHT + PAYLOAD + 1)), run(module, i32(CAUGHT)))
    }

    @Test
    fun aClauseWhoseLabelIsTheFunctionReturnsTheValues() {
        val module =
            mainFunction(
                TryTable(EMPTY, listOf(catch(I32_TAG))),
                I32Const(PAYLOAD),
                Throw(I32_TAG),
                End,
                I32Const(NOT_CAUGHT),
                results = ONE_I32,
                around = around(),
            )
        assertEquals(listOf(i32(PAYLOAD)), run(module))
    }

    @Test
    fun aClauseWhoseLabelIsALoopStartsItAgain() {
        // loop (param i32): counts its parameter down by throwing it to its own header; returns at zero.
        val module =
            mainFunction(
                LocalGet(0u),
                Loop(BlockType.Function(2u)),
                LocalTee(0u),
                numeric(NumericOp.I32Eqz),
                BrIf(1u),
                TryTable(EMPTY, listOf(catch(I32_TAG))),
                LocalGet(0u),
                I32Const(1),
                I32_SUB,
                Throw(I32_TAG),
                End,
                End,
                parameters = ONE_I32,
                around = around(),
            )
        val metered = StoreLimits(gas = MANY.toLong() * MANY)
        for (limits in listOf(StoreLimits(), metered, StoreLimits(interruptible = true))) {
            assertEquals(emptyList(), instantiateValid(module, Store(limits)).invoke(MAIN, listOf(i32(MANY))))
        }
    }

    @Test
    fun theFirstClauseThatMatchesWinsAndInnerBlocksComeFirst() {
        // Each clause leads to another block, so the result tells which one ran.
        fun outcome(
            inner: List<CatchClause>,
            outer: List<CatchClause>,
        ): Value =
            run(
                mainFunction(
                    Block(EMPTY),
                    Block(EMPTY),
                    TryTable(EMPTY, outer),
                    TryTable(EMPTY, inner),
                    Throw(EMPTY_TAG),
                    End,
                    End,
                    Unreachable,
                    End,
                    I32Const(1),
                    Instruction.Return,
                    End,
                    I32Const(2),
                    results = ONE_I32,
                    around = around(),
                ),
            ).single()

        // From inside the outer try_table a label is one more than from outside it.
        assertEquals(i32(1), outcome(inner = emptyList(), outer = listOf(catch(EMPTY_TAG, 0u), catch(null, 1u))))
        assertEquals(i32(2), outcome(inner = emptyList(), outer = listOf(catch(null, 1u), catch(EMPTY_TAG, 0u))))
        assertEquals(i32(2), outcome(inner = listOf(catch(null, 2u)), outer = listOf(catch(null, 0u))))
        assertEquals(i32(1), outcome(inner = listOf(catch(EMPTY_TAG, 1u)), outer = listOf(catch(null, 1u))))
    }

    /** main: `(block (try_table (catch_all 0) [body]) (return 1)) 40`. */
    private fun catchAll(
        vararg body: Instruction,
        around: Module = around(),
    ): Module =
        mainFunction(
            Block(EMPTY),
            TryTable(EMPTY, listOf(catch(null))),
            *body,
            End,
            I32Const(NOT_CAUGHT),
            Instruction.Return,
            End,
            I32Const(CAUGHT),
            results = ONE_I32,
            around = around,
        )

    @Test
    fun anExceptionDropsTheFramesUpToTheOneThatCatchesIt() {
        val others = around(arrayOf(Call(2u)), arrayOf(Throw(EMPTY_TAG)))
        val instance = instantiateValid(catchAll(Call(1u), around = others))
        // Twice: the frames of the first call must be gone.
        repeat(2) { assertEquals(listOf(i32(CAUGHT)), instance.invoke(MAIN)) }
    }

    @Test
    fun codeAfterTheBlockIsNotCovered() {
        val module =
            mainFunction(
                Block(EMPTY),
                TryTable(EMPTY, listOf(catch(null))),
                Call(1u),
                End,
                Throw(EMPTY_TAG),
                End,
                around = around(arrayOf(Instruction.Nop)),
            )
        assertFailsWith<GuestException> { run(module) }
    }

    @Test
    fun aTrapIsNotAnException() {
        assertTrap(TrapKind.Unreachable) { run(catchAll(Unreachable)) }
        assertTrap(TrapKind.Unreachable) { run(catchAll(Call(1u), around = around(arrayOf(Unreachable)))) }
        assertTrap(TrapKind.CallStackExhausted) { run(catchAll(Call(1u), around = around(arrayOf(Call(1u))))) }
        assertTrap(TrapKind.NullExceptionReference) { run(catchAll(RefNull(ExnRef), ThrowRef)) }
    }

    @Test
    fun anExceptionNobodyCatchesReachesTheHostWithItsValues() {
        val module =
            mainFunction(I32Const(PAYLOAD), Throw(I32_TAG), around = around()).copy(
                exports = listOf(Export(MAIN, ExternalKind.Function, 0u), Export("tag", ExternalKind.Tag, I32_TAG)),
            )
        val instance = instantiateValid(module)
        val exception = assertFailsWith<GuestException> { instance.invoke(MAIN) }.exception
        assertSame(instance.export("tag"), exception.tag)
        assertEquals(listOf(i32(PAYLOAD)), exception.arguments)
        assertEquals(0, instance.store.nesting)
        assertTrue(instance.store.interpreters.isEmpty())
    }

    /** A module that imports the tag `env.t`, carrying an i32, and the function `env.f`, and runs [body]. */
    private fun importing(vararg body: Instruction): Module =
        mainFunction(
            *body,
            results = ONE_I32,
            around =
                testModule(
                    types = TYPES,
                    imports =
                        listOf(
                            Import("env", "t", ImportDescriptor.Tag(TagType(2u))),
                            Import("env", "f", ImportDescriptor.Function(1u)),
                        ),
                    tags = listOf(TagType(2u)),
                ),
        )

    /** Catches `env.t` around a call of `env.f` and returns the value it carries. */
    private val catchImported =
        importing(
            TryTable(EMPTY, listOf(catch(0u))),
            Call(0u),
            End,
            I32Const(NOT_CAUGHT),
        )

    private fun link(
        module: Module,
        store: Store,
        tag: TagInstance,
        body: () -> Unit,
    ): ModuleInstance {
        val function =
            store.hostFunction(PROCEDURE) {
                body()
                emptyList()
            }
        return instantiateValid(module, store) { _, name -> if (name == "t") tag else function }
    }

    @Test
    fun aHostFunctionThrowsAnExceptionTheGuestCatches() {
        val store = Store()
        val tag = store.tag(CARRIES_I32)
        val instance =
            link(catchImported, store, tag) { throw GuestException(store.exception(tag, listOf(i32(PAYLOAD)))) }
        assertEquals(listOf(i32(PAYLOAD)), instance.invoke(MAIN))
    }

    @Test
    fun noOtherKotlinExceptionReachesTheGuestsCatch() {
        class Stop : HostExit("stop")

        val store = Store()
        val tag = store.tag(CARRIES_I32)
        val catchEverything =
            importing(Block(EMPTY), TryTable(EMPTY, listOf(catch(null))), Call(0u), End, End, I32Const(CAUGHT))
        assertTrap(TrapKind.HostFunction) {
            link(catchEverything, store, tag) { throw IllegalStateException("a bug in the host") }.invoke(MAIN)
        }
        assertFailsWith<Stop> { link(catchEverything, store, tag) { throw Stop() }.invoke(MAIN) }
        assertTrap(TrapKind.HostFunction) {
            val foreign = Store().run { exception(tag(PROCEDURE)) }
            link(catchEverything, store, tag) { throw GuestException(foreign) }.invoke(MAIN)
        }
    }

    @Test
    fun anExceptionPassesThroughAHostFunctionUnchanged() {
        val store = Store()
        val tag = store.tag(CARRIES_I32)
        val thrower = importing(I32Const(PAYLOAD), Throw(0u))
        val inner = link(thrower, store, tag) {}
        assertEquals(listOf(i32(PAYLOAD)), link(catchImported, store, tag) { inner.invoke(MAIN) }.invoke(MAIN))
    }

    @Test
    fun tagsAreComparedByIdentityAndLinkedByType() {
        val store = Store()
        val tag = store.tag(CARRIES_I32)
        // The module's own tag has the same type as the imported one, and does not catch its exceptions.
        val own = importing(TryTable(EMPTY, listOf(catch(1u))), Call(0u), End, I32Const(NOT_CAUGHT))
        assertFailsWith<GuestException> {
            link(own, store, tag) { throw GuestException(store.exception(tag, listOf(i32(PAYLOAD)))) }.invoke(MAIN)
        }

        fun refused(wrong: Extern) {
            val failure = assertFailsWith<LinkException> { instantiateValid(catchImported, store) { _, _ -> wrong } }
            assertEquals(LinkError.IncompatibleImportType, failure.error)
        }
        refused(store.tag(PROCEDURE))
        refused(Store().tag(CARRIES_I32))
        refused(store.global(GlobalType(I32, false), i32(0)))
        assertFailsWith<IllegalArgumentException> { store.tag(FunctionType(emptyList(), ONE_I32)) }
        assertFailsWith<IllegalArgumentException> { store.exception(tag) }
    }

    @Test
    fun anExceptionReferenceGoesToTheHostAndBack() {
        val signature = listOf(ExnRef)
        val catch =
            mainFunction(
                TryTable(EMPTY, listOf(catchRef(null))),
                Throw(EMPTY_TAG),
                End,
                Unreachable,
                results = signature,
                around = around(),
            )
        val store = Store()
        val reference = instantiateValid(catch, store).invoke(MAIN).single() as Value.ExnRef
        val rethrow = instantiateValid(mainFunction(LocalGet(0u), ThrowRef, parameters = signature), store)
        val thrown = assertFailsWith<GuestException> { rethrow.invoke(MAIN, listOf(reference)) }
        assertSame(reference.exception, thrown.exception)
        assertTrap(TrapKind.NullExceptionReference) { rethrow.invoke(MAIN, listOf(Value.default(ExnRef))) }
        assertFailsWith<IllegalArgumentException> {
            instantiateValid(mainFunction(LocalGet(0u), ThrowRef, parameters = signature), Store())
                .invoke(MAIN, listOf(reference))
        }
        assertNull((Value.default(ExnRef) as Value.ExnRef).exception)
    }

    /** Tag 2 of the module below: carries an exception. */
    private val nestedTag: UInt = 2u

    /**
     * Keeps an exception that carries another exception in global 0, catches and forgets as many
     * exceptions as its parameter says, and then returns what the inner exception carries.
     */
    private val keepOneForgetMany: Module =
        mainFunction(
            Block(BlockType.Value(ExnRef)),
            TryTable(EMPTY, listOf(catchRef(null))),
            Block(BlockType.Value(ExnRef)),
            TryTable(EMPTY, listOf(catchRef(null))),
            I32Const(PAYLOAD),
            Throw(I32_TAG),
            End,
            Unreachable,
            End,
            Throw(nestedTag),
            End,
            Unreachable,
            End,
            GlobalSet(0u),
            Loop(EMPTY),
            Block(BlockType.Value(ExnRef)),
            TryTable(EMPTY, listOf(catchRef(null))),
            Throw(EMPTY_TAG),
            End,
            Unreachable,
            End,
            Drop,
            LocalGet(0u),
            I32Const(1),
            I32_SUB,
            LocalTee(0u),
            BrIf(0u),
            End,
            Block(BlockType.Value(ExnRef)),
            TryTable(EMPTY, listOf(catch(nestedTag))),
            GlobalGet(0u),
            ThrowRef,
            End,
            Unreachable,
            End,
            LocalSet(1u),
            TryTable(EMPTY, listOf(catch(I32_TAG))),
            LocalGet(1u),
            ThrowRef,
            End,
            Unreachable,
            parameters = ONE_I32,
            results = ONE_I32,
            locals = listOf(LocalGroup(1u, ExnRef)),
            around =
                testModule(
                    types = TYPES + FunctionType(listOf(ExnRef), emptyList()),
                    tags = TAGS + TagType(3u),
                    globals = listOf(global(ExnRef, RefNull(ExnRef), mutable = true)),
                ),
        )

    @Test
    fun handlesOfForgottenExceptionsAreReusedAndLiveOnesKept() {
        val instance = instantiateValid(keepOneForgetMany)
        assertEquals(listOf(i32(PAYLOAD)), instance.invoke(MAIN, listOf(i32(MANY))))
        assertTrue(instance.store.exceptions.size < MANY / 2, "${instance.store.exceptions.size} handles")
    }

    @Test
    fun aTailCallOutOfTheEntryFrameKeepsTheExceptionItReturns() {
        // The entry frame has no registers, so the search for unused handles cannot find the result.
        val store = Store()
        val tag = store.tag(PROCEDURE)
        val kept = Value.ExnRef(store.exception(tag))
        val type = FunctionType(emptyList(), listOf(ExnRef))
        val host =
            store.hostFunction(type) {
                repeat(MANY) { store.exceptions.slotOf(store.exception(tag)) }
                listOf(kept)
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
        assertEquals(listOf<Value>(kept), instantiateValid(module, store) { _, _ -> host }.invoke(MAIN))
    }

    @Test
    fun tablesAndGlobalsKeepTheirExceptions() {
        val store = Store()
        val tag = store.tag(PROCEDURE)
        // Handles nothing refers to; the numbers of the next ones are too large to be in a register by chance.
        repeat(MANY) { store.exceptions.slotOf(store.exception(tag)) }
        val inTable = store.exception(tag)
        val inGlobal = store.exception(tag)
        val exceptions = store.table(table(ExnRef)).also { it[0] = Value.ExnRef(inTable) }
        val global = store.global(GlobalType(ExnRef, false), Value.ExnRef(inGlobal))
        instantiateValid(mainFunction(Instruction.Nop), store).invoke(MAIN)
        assertSame(inTable, (exceptions[0] as Value.ExnRef).exception)
        assertSame(inGlobal, (global.value as Value.ExnRef).exception)
        assertEquals(2, store.exceptions.size)
    }

    @Test
    fun aTailCallTakesNoStack() {
        // main counts down with a tail call to itself, through a table and directly.
        fun countDown(call: List<Instruction>) =
            mainFunction(
                Block(EMPTY),
                LocalGet(0u),
                BrIf(0u),
                I32Const(CAUGHT),
                Instruction.Return,
                End,
                LocalGet(0u),
                I32Const(1),
                I32_SUB,
                *call.toTypedArray(),
                parameters = ONE_I32,
                results = ONE_I32,
                around =
                    testModule(
                        tables = listOf(table(FuncRef)),
                        elements =
                            listOf(
                                ElementSegment(
                                    FuncRef,
                                    ElementMode.Active(0u, const(I32Const(0))),
                                    listOf(const(Instruction.RefFunc(0u))),
                                ),
                            ),
                    ),
            )
        for (call in listOf(listOf(ReturnCall(0u)), listOf(I32Const(0), ReturnCallIndirect(0u, 0u)))) {
            assertEquals(listOf(i32(CAUGHT)), run(countDown(call), i32(MANY_TAIL_CALLS)))
        }
        val pastTheTable = countDown(listOf(I32Const(1), ReturnCallIndirect(0u, 0u)))
        assertTrap(TrapKind.UndefinedElement) { run(pastTheTable, i32(1)) }
    }

    @Test
    fun aTailCallLeavesTheBlockThatWouldCatch() {
        val module =
            mainFunction(
                Block(EMPTY),
                TryTable(EMPTY, listOf(catch(null))),
                ReturnCall(1u),
                End,
                End,
                around = around(arrayOf(Throw(EMPTY_TAG))),
            )
        assertFailsWith<GuestException> { run(module) }
    }

    @Test
    fun aTailCallToAHostFunctionReturnsItsResultsToTheCaller() {
        val store = Store()
        val tag = store.tag(CARRIES_I32)
        var fail = false
        val twice =
            store.hostFunction(FunctionType(ONE_I32, ONE_I32)) { (value) ->
                if (fail) throw GuestException(store.exception(tag, listOf(value)))
                listOf(i32((value as Value.I32).value * 2))
            }
        val imports =
            listOf(
                Import("env", "twice", ImportDescriptor.Function(1u)),
                Import("env", "t", ImportDescriptor.Tag(TagType(2u))),
            )
        val types = listOf(FunctionType(ONE_I32, ONE_I32), CARRIES_I32)

        // The entry frame itself makes the tail call: function 0 is the import, main is function 1.
        val direct =
            mainFunction(
                TryTable(EMPTY, listOf(catch(0u))),
                I32Const(PAYLOAD),
                ReturnCall(0u),
                End,
                Unreachable,
                results = ONE_I32,
                around = testModule(types = types, imports = imports),
            )
        // main calls function 2, which makes it; main's own clause catches what the host throws.
        val nested =
            mainFunction(
                TryTable(I32_RESULT, listOf(catch(0u))),
                I32Const(PAYLOAD),
                Call(2u),
                End,
                I32Const(1),
                I32_ADD,
                results = ONE_I32,
                around =
                    testModule(
                        types = types,
                        imports = imports,
                        functions = listOf(1u),
                        code = listOf(body(LocalGet(0u), ReturnCall(0u))),
                    ),
            )
        val resolver = ImportResolver { _, name -> if (name == "t") tag else twice }
        val first = instantiateValid(direct, store, resolver)
        val second = instantiateValid(nested, store, resolver)
        assertEquals(listOf(i32(PAYLOAD * 2)), first.invoke(MAIN))
        assertEquals(listOf(i32(PAYLOAD * 2 + 1)), second.invoke(MAIN))
        fail = true
        assertFailsWith<GuestException> { first.invoke(MAIN) }
        assertEquals(listOf(i32(PAYLOAD)), second.invoke(MAIN))
    }

    @Test
    fun aTableHoldsExceptionReferences() {
        val store = Store()
        val exceptions = store.table(table(ExnRef))
        val exception = store.exception(store.tag(PROCEDURE))
        exceptions[0] = Value.ExnRef(exception)
        assertSame(exception, (exceptions[0] as Value.ExnRef).exception)
        assertEquals(ValueType.ExnRef, exceptions.elementType)
    }
}
