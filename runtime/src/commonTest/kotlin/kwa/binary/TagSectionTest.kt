package kwa.binary

import kwa.module.BlockType
import kwa.module.CatchClause
import kwa.module.Export
import kwa.module.ExternalKind
import kwa.module.Import
import kwa.module.ImportDescriptor
import kwa.module.Instruction
import kwa.module.TagType
import kwa.module.ValueType
import kwa.validation.ModuleValidationException
import kwa.validation.ValidationError
import kwa.validation.validateModule
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private const val TAG_SECTION = 13
private const val TAG_KIND = 0x04

/** try, catch, rethrow, delegate and catch_all of the first exception handling proposal. */
private val LEGACY_OPCODES = listOf(0x06, 0x07, 0x09, 0x18, 0x19)
private val I32_TAG_SIGNATURE = Wasm.bytes(0x60, 0x01, 0x7F, 0x00)
private val EMPTY_SIGNATURE = Wasm.bytes(0x60, 0x00, 0x00)
private val I32_RESULT_SIGNATURE = Wasm.bytes(0x60, 0x00, 0x01, 0x7F)

class TagSectionTest {
    @Test
    fun validatesADeclaredTagBetweenMemoryAndGlobalSections() {
        val types = Wasm.section(Wasm.TYPE, Wasm.vec(I32_TAG_SIGNATURE))
        val memories = Wasm.section(Wasm.MEMORY, Wasm.vec(Wasm.bytes(0x00, 0x01)))
        val tags = tagSection(Wasm.bytes(0x00, 0x00))
        val globals = Wasm.section(Wasm.GLOBAL, Wasm.vec(Wasm.bytes(0x7F, 0x00, 0x41, 0x00, 0x0B)))
        val module = decodeModule(Wasm.module(types, memories, tags, globals))
        assertEquals(listOf(TagType(0u)), module.tags)
        validateModule(module)
        assertDecodeError(DecodeError.SectionOutOfOrder) {
            decodeModule(Wasm.module(types, tags, memories, globals))
        }
        assertDecodeError(DecodeError.SectionOutOfOrder) {
            decodeModule(Wasm.module(types, memories, globals, tags))
        }
        assertDecodeError(DecodeError.SectionOutOfOrder) {
            decodeModule(Wasm.module(types, memories, tags, tags, globals))
        }
    }

    @Test
    fun preservesDeclarationOrderAndAbsentTags() {
        val types = Wasm.section(Wasm.TYPE, Wasm.vec(I32_TAG_SIGNATURE, EMPTY_SIGNATURE))
        val tags = tagSection(Wasm.bytes(0x00, 0x01), Wasm.bytes(0x00, 0x00))
        val module = decodeModule(Wasm.module(types, tags))
        assertEquals(listOf(TagType(1u), TagType(0u)), module.tags)
        validateModule(module)
        assertTrue(decodeModule(Wasm.module(types)).tags.isEmpty())
    }

    @Test
    fun rejectsReservedAttributesAndTruncatedTypeIndicesAtTheBinaryBoundary() {
        assertDecodeError(DecodeError.InvalidTagAttribute, offset = Wasm.HEADER.size + 3) {
            decodeModule(Wasm.module(tagSection(Wasm.bytes(0x01, 0x00))))
        }
        val truncated = Wasm.module(tagSection(Wasm.bytes(0x00)))
        assertDecodeError(DecodeError.UnexpectedEnd, offset = truncated.size) {
            decodeModule(truncated)
        }
    }

    @Test
    fun decodesUnknownTagTypeIndicesButValidationRejectsThem() {
        val types = Wasm.section(Wasm.TYPE, Wasm.vec(I32_TAG_SIGNATURE))
        val tags = tagSection(Wasm.bytes(0x00) + Wasm.u32(-1))
        val module = decodeModule(Wasm.module(types, tags))
        assertEquals(listOf(TagType(UInt.MAX_VALUE)), module.tags)
        assertEquals(ValidationError.UnknownType, assertFailsWith<ModuleValidationException> { validateModule(module) }.error)
    }

    @Test
    fun tagSignatureCannotReturnValues() {
        val types = Wasm.section(Wasm.TYPE, Wasm.vec(I32_RESULT_SIGNATURE))
        val module = decodeModule(Wasm.module(types, tagSection(Wasm.bytes(0x00, 0x00))))
        assertEquals(
            ValidationError.InvalidTagType,
            assertFailsWith<ModuleValidationException> { validateModule(module) }.error,
        )
    }

    @Test
    fun tagsAreImportedAndExported() {
        val types = Wasm.section(Wasm.TYPE, Wasm.vec(I32_TAG_SIGNATURE))
        val name = Wasm.name("t")
        val import = Wasm.section(Wasm.IMPORT, Wasm.vec(Wasm.name("env") + name + Wasm.bytes(TAG_KIND, 0x00, 0x00)))
        val export = Wasm.section(Wasm.EXPORT, Wasm.vec(name + Wasm.bytes(TAG_KIND, 0x01)))
        val module = decodeModule(Wasm.module(types, import, tagSection(Wasm.bytes(0x00, 0x00)), export))
        assertEquals(listOf(Import("env", "t", ImportDescriptor.Tag(TagType(0u)))), module.imports)
        assertEquals(listOf(Export("t", ExternalKind.Tag, 1u)), module.exports)
        assertEquals(2, module.tagSpace.size)
        assertEquals(listOf(ValueType.I32), module.tagType(0u)?.parameters)
        validateModule(module)

        val attribute = Wasm.section(Wasm.IMPORT, Wasm.vec(Wasm.name("env") + name + Wasm.bytes(TAG_KIND, 0x01, 0x00)))
        assertDecodeError(DecodeError.InvalidTagAttribute) { decodeModule(Wasm.module(types, attribute)) }
    }

    @Test
    fun decodesTheExceptionInstructions() {
        // try_table (result exnref) with one clause of each form, throw 1, throw_ref, end; ref.null exn; drop
        val body =
            Wasm.hex("00 1F 69 04 00 01 02 01 03 04 02 05 03 06 08 01 0A 0B D0 69 1A 0B")
        val expected =
            listOf(
                Instruction.TryTable(
                    BlockType.Value(ValueType.ExnRef),
                    listOf(
                        CatchClause(tag = 1u, withReference = false, label = 2u),
                        CatchClause(tag = 3u, withReference = true, label = 4u),
                        CatchClause(tag = null, withReference = false, label = 5u),
                        CatchClause(tag = null, withReference = true, label = 6u),
                    ),
                ),
                Instruction.Throw(1u),
                Instruction.ThrowRef,
                Instruction.End,
                Instruction.RefNull(ValueType.ExnRef),
                Instruction.Drop,
            )
        assertEquals(expected, decodeModule(functionModule(body)).code.single().instructions)
        assertDecodeError(DecodeError.InvalidCatchClause) {
            decodeModule(functionModule(Wasm.hex("00 1F 40 01 04 00 0B 0B")))
        }
        // The block needs an `end` of its own, and takes no `else`.
        assertDecodeError(DecodeError.MissingEnd) { decodeModule(functionModule(Wasm.hex("00 1F 40 00 0B"))) }
        assertDecodeError(DecodeError.MisplacedElse) { decodeModule(functionModule(Wasm.hex("00 1F 40 00 05 0B 0B"))) }
    }

    @Test
    fun decodesTailCalls() {
        val module = decodeModule(functionModule(Wasm.hex("00 12 05 13 06 07 0B")))
        assertEquals(
            listOf(Instruction.ReturnCall(5u), Instruction.ReturnCallIndirect(type = 6u, table = 7u)),
            module.code.single().instructions,
        )
    }

    @Test
    fun namesTheLegacyEncodingWhenItRefusesIt() {
        for (opcode in LEGACY_OPCODES) {
            val failure =
                assertFailsWith<ModuleDecodeException> {
                    decodeModule(functionModule(Wasm.bytes(0x00, opcode, 0x40, 0x0B, 0x0B)))
                }
            assertEquals(DecodeError.InvalidOpcode, failure.error)
            assertContains(failure.message!!, "legacy exception handling")
        }
    }

    /** A module with one function `() -> ()` whose body is [body], locals included. */
    private fun functionModule(body: ByteArray): ByteArray =
        Wasm.module(
            Wasm.section(Wasm.TYPE, Wasm.vec(EMPTY_SIGNATURE)),
            Wasm.section(Wasm.FUNCTION, Wasm.vec(Wasm.u32(0))),
            Wasm.section(Wasm.CODE, Wasm.vec(Wasm.u32(body.size) + body)),
        )

    private fun tagSection(vararg entries: ByteArray) = Wasm.section(TAG_SECTION, Wasm.vec(*entries))
}
