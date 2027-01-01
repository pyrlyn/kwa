package kwa.validation

import kwa.module.BlockType
import kwa.module.CatchClause
import kwa.module.Export
import kwa.module.ExternalKind
import kwa.module.FunctionType
import kwa.module.Import
import kwa.module.ImportDescriptor
import kwa.module.Instruction
import kwa.module.Instruction.Block
import kwa.module.Instruction.Drop
import kwa.module.Instruction.End
import kwa.module.Instruction.LocalGet
import kwa.module.Instruction.RefNull
import kwa.module.Instruction.ReturnCall
import kwa.module.Instruction.ReturnCallIndirect
import kwa.module.Instruction.Throw
import kwa.module.Instruction.ThrowRef
import kwa.module.Instruction.TryTable
import kwa.module.TagType
import kotlin.test.Test

private val EMPTY = BlockType.Empty

/** Tag 0 carries nothing, tag 1 an `i32`. The function under test is type 0, so these are 1 and 2. */
private val TAGS =
    testModule(
        types = listOf(PROCEDURE, FunctionType(listOf(I32), NO_TYPES)),
        tags = listOf(TagType(1u), TagType(2u)),
    )
private const val EMPTY_TAG: UInt = 0u
private const val I32_TAG: UInt = 1u
private const val UNKNOWN_TAG: UInt = 2u

private fun catch(
    tag: UInt?,
    label: UInt = 0u,
) = CatchClause(tag, withReference = false, label = label)

private fun catchRef(
    tag: UInt?,
    label: UInt = 0u,
) = CatchClause(tag, withReference = true, label = label)

class ExceptionValidationTest {
    @Test
    fun aThrowTakesTheValuesOfItsTagAndEndsTheBlock() {
        assertValid(function(Throw(EMPTY_TAG), results = listOf(I64), around = TAGS))
        assertValid(function(i32(1), Throw(I32_TAG), around = TAGS))
        assertInvalid(ValidationError.TypeMismatch, function(Throw(I32_TAG), around = TAGS))
        assertInvalid(ValidationError.TypeMismatch, function(Instruction.I64Const(1), Throw(I32_TAG), around = TAGS))
        assertInvalid(ValidationError.UnknownTag, function(Throw(UNKNOWN_TAG), around = TAGS))
    }

    @Test
    fun throwRefTakesAnExceptionReference() {
        assertValid(function(RefNull(ExnRef), ThrowRef, results = listOf(I64)))
        assertInvalid(ValidationError.TypeMismatch, function(ThrowRef))
        assertInvalid(ValidationError.TypeMismatch, function(RefNull(ExternRef), ThrowRef))
    }

    /** `(func (result ...) (try_table clause) (unreachable))`: label 0 of the clause is the function's own. */
    private fun clause(
        clause: CatchClause,
        vararg results: kwa.module.ValueType,
    ) = function(
        TryTable(EMPTY, listOf(clause)),
        End,
        Instruction.Unreachable,
        results = results.toList(),
        around = TAGS,
    )

    @Test
    fun aCatchClauseSuppliesWhatItsLabelTakes() {
        assertValid(clause(catch(EMPTY_TAG)))
        assertValid(clause(catch(I32_TAG), I32))
        assertValid(clause(catchRef(EMPTY_TAG), ExnRef))
        assertValid(clause(catchRef(I32_TAG), I32, ExnRef))
        assertValid(clause(catch(null)))
        assertValid(clause(catchRef(null), ExnRef))

        assertInvalid(ValidationError.TypeMismatch, clause(catch(I32_TAG)))
        assertInvalid(ValidationError.TypeMismatch, clause(catch(EMPTY_TAG), ExnRef))
        assertInvalid(ValidationError.TypeMismatch, clause(catchRef(EMPTY_TAG)))
        assertInvalid(ValidationError.TypeMismatch, clause(catchRef(I32_TAG), ExnRef, I32))
        assertInvalid(ValidationError.TypeMismatch, clause(catch(null), ExnRef))
        assertInvalid(ValidationError.TypeMismatch, clause(catchRef(null)))
        assertInvalid(ValidationError.UnknownTag, clause(catch(UNKNOWN_TAG)))
    }

    @Test
    fun theLabelsOfTheClausesCountFromOutsideTheBlock() {
        // Label 0 would be the try_table itself, with its i32, if the block counted.
        assertValid(
            function(
                Block(BlockType.Value(ExnRef)),
                TryTable(BlockType.Value(I32), listOf(catchRef(null))),
                i32(1),
                End,
                Drop,
                RefNull(ExnRef),
                End,
                Drop,
            ),
        )
        assertInvalid(ValidationError.UnknownLabel, function(TryTable(EMPTY, listOf(catch(null, label = 1u))), End))
    }

    @Test
    fun aTagIsImportedAndExported() {
        val import = Import("env", "t", ImportDescriptor.Tag(TagType(0u)))
        val withResult = listOf(FunctionType(NO_TYPES, listOf(I32)))

        fun module(index: UInt) =
            testModule(
                types = listOf(PROCEDURE),
                imports = listOf(import),
                tags = listOf(TagType(0u)),
                exports = listOf(Export("t", ExternalKind.Tag, index)),
            )
        assertValid(module(1u))
        assertInvalid(ValidationError.UnknownTag, module(2u))
        assertInvalid(ValidationError.UnknownType, testModule(imports = listOf(import)))
        assertInvalid(ValidationError.InvalidTagType, testModule(types = withResult, imports = listOf(import)))
    }

    @Test
    fun aTailCallReturnsWhatTheFunctionReturns() {
        val callee =
            testModule(
                types = listOf(FunctionType(listOf(I32), listOf(I32))),
                functions = listOf(1u),
                code = listOf(body(LocalGet(0u))),
            )
        assertValid(function(i32(1), ReturnCall(1u), results = listOf(I32), around = callee))
        val otherResults = function(i32(1), ReturnCall(1u), results = listOf(I64), around = callee)
        assertInvalid(ValidationError.TypeMismatch, otherResults)
        assertInvalid(ValidationError.TypeMismatch, function(ReturnCall(1u), results = listOf(I32), around = callee))
        assertInvalid(ValidationError.UnknownFunction, function(ReturnCall(2u), around = callee))

        val table = testModule(types = callee.types, tables = listOf(table(FuncRef), table(ExternRef)))
        assertValid(function(i32(1), i32(0), ReturnCallIndirect(1u, 0u), results = listOf(I32), around = table))
        val noResults = function(i32(1), i32(0), ReturnCallIndirect(1u, 0u), around = table)
        assertInvalid(ValidationError.TypeMismatch, noResults)
        assertInvalid(
            ValidationError.TypeMismatch,
            function(i32(1), i32(0), ReturnCallIndirect(1u, 1u), results = listOf(I32), around = table),
        )
        assertInvalid(ValidationError.UnknownType, function(i32(0), ReturnCallIndirect(2u, 0u), around = table))
    }
}
