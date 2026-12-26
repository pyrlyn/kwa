package kwa.binary

import kwa.module.TagType
import kwa.validation.ModuleValidationException
import kwa.validation.ValidationError
import kwa.validation.validateModule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private const val TAG_SECTION = 13
private const val THROW_OPCODE = 0x08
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
    fun localTagSupportDoesNotEnableThrowInstructions() {
        val types = Wasm.section(Wasm.TYPE, Wasm.vec(EMPTY_SIGNATURE))
        val function = Wasm.section(Wasm.FUNCTION, Wasm.vec(Wasm.u32(0)))
        val tags = tagSection(Wasm.bytes(0x00, 0x00))
        val body = Wasm.bytes(0x00, THROW_OPCODE, 0x00, 0x0B)
        val code = Wasm.section(Wasm.CODE, Wasm.vec(Wasm.u32(body.size) + body))
        assertDecodeError(DecodeError.InvalidOpcode) {
            decodeModule(Wasm.module(types, function, tags, code))
        }
    }

    private fun tagSection(vararg entries: ByteArray) = Wasm.section(TAG_SECTION, Wasm.vec(*entries))
}
