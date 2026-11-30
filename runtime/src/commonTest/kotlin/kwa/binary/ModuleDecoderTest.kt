package kwa.binary

import kwa.module.ConstExpression
import kwa.module.DataMode
import kwa.module.ElementMode
import kwa.module.Export
import kwa.module.ExternalKind
import kwa.module.FunctionType
import kwa.module.Global
import kwa.module.GlobalType
import kwa.module.Import
import kwa.module.ImportDescriptor
import kwa.module.Instruction
import kwa.module.Limits
import kwa.module.LocalGroup
import kwa.module.MemoryType
import kwa.module.NumericOp
import kwa.module.TableType
import kwa.module.ValueType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModuleDecoderTest {
    private val i32Const0 = Wasm.bytes(0x41, 0x00, 0x0B)
    private val offset0 = ConstExpression(listOf(Instruction.I32Const(0)))

    private fun refFunc(index: UInt) = ConstExpression(listOf(Instruction.RefFunc(index)))

    // Header

    @Test
    fun emptyModuleHasNothing() {
        val module = decodeModule(Wasm.HEADER)
        assertTrue(module.types.isEmpty())
        assertTrue(module.imports.isEmpty())
        assertTrue(module.functions.isEmpty())
        assertTrue(module.exports.isEmpty())
        assertTrue(module.customSections.isEmpty())
        assertNull(module.start)
        assertNull(module.dataCount)
    }

    @Test
    fun headerIsChecked() {
        assertDecodeError(DecodeError.UnexpectedEnd) { decodeModule(ByteArray(0)) }
        assertDecodeError(DecodeError.UnexpectedEnd) { decodeModule(Wasm.bytes(0x00, 0x61, 0x73)) }
        assertDecodeError(DecodeError.BadMagic, offset = 0) {
            decodeModule(Wasm.bytes(0x00, 0x61, 0x73, 0x6E, 0x01, 0x00, 0x00, 0x00))
        }
        assertDecodeError(DecodeError.UnexpectedEnd) { decodeModule(Wasm.bytes(0x00, 0x61, 0x73, 0x6D, 0x01, 0x00)) }
        assertDecodeError(DecodeError.UnsupportedVersion, offset = 4) {
            decodeModule(Wasm.bytes(0x00, 0x61, 0x73, 0x6D, 0x02, 0x00, 0x00, 0x00))
        }
    }

    // Sections, one by one

    @Test
    fun typeSection() {
        val module =
            decodeModule(
                Wasm.module(
                    Wasm.section(
                        Wasm.TYPE,
                        Wasm.vec(
                            Wasm.bytes(0x60, 0x02, 0x7F, 0x7E, 0x01, 0x7D),
                            Wasm.bytes(0x60, 0x00, 0x00),
                            Wasm.bytes(0x60, 0x03, 0x7C, 0x7B, 0x70, 0x02, 0x6F, 0x7F),
                        ),
                    ),
                ),
            )
        assertEquals(
            listOf(
                FunctionType(listOf(ValueType.I32, ValueType.I64), listOf(ValueType.F32)),
                FunctionType(emptyList(), emptyList()),
                FunctionType(
                    listOf(ValueType.F64, ValueType.V128, ValueType.FuncRef),
                    listOf(ValueType.ExternRef, ValueType.I32),
                ),
            ),
            module.types,
        )
    }

    @Test
    fun typeSectionRejectsUnknownForms() {
        assertDecodeError(DecodeError.InvalidTypeForm) {
            decodeModule(Wasm.module(Wasm.section(Wasm.TYPE, Wasm.vec(Wasm.bytes(0x5F, 0x00, 0x00)))))
        }
        assertDecodeError(DecodeError.InvalidValueType) {
            decodeModule(Wasm.module(Wasm.section(Wasm.TYPE, Wasm.vec(Wasm.bytes(0x60, 0x01, 0x40, 0x00)))))
        }
    }

    @Test
    fun importSection() {
        val module =
            decodeModule(
                Wasm.module(
                    Wasm.section(
                        Wasm.IMPORT,
                        Wasm.vec(
                            Wasm.name("env") + Wasm.name("f") + Wasm.bytes(0x00, 0x05),
                            Wasm.name("env") + Wasm.name("t") + Wasm.bytes(0x01, 0x70, 0x00, 0x01),
                            Wasm.name("env") + Wasm.name("m") + Wasm.bytes(0x02, 0x01, 0x01, 0x02),
                            Wasm.name("") + Wasm.name("g") + Wasm.bytes(0x03, 0x7E, 0x01),
                        ),
                    ),
                ),
            )
        assertEquals(
            listOf(
                Import("env", "f", ImportDescriptor.Function(5u)),
                Import("env", "t", ImportDescriptor.Table(TableType(ValueType.FuncRef, Limits(1u, null)))),
                Import("env", "m", ImportDescriptor.Memory(MemoryType(Limits(1u, 2u)))),
                Import("", "g", ImportDescriptor.Global(GlobalType(ValueType.I64, mutable = true))),
            ),
            module.imports,
        )
    }

    @Test
    fun importSectionRejectsBadDescriptors() {
        fun import(vararg descriptor: Int) =
            Wasm.module(Wasm.section(Wasm.IMPORT, Wasm.vec(Wasm.name("a") + Wasm.name("b") + Wasm.bytes(*descriptor))))

        assertDecodeError(DecodeError.InvalidExternalKind) { decodeModule(import(0x04, 0x00)) }
        assertDecodeError(DecodeError.InvalidReferenceType) { decodeModule(import(0x01, 0x7F, 0x00, 0x01)) }
        assertDecodeError(DecodeError.InvalidLimits) { decodeModule(import(0x02, 0x02, 0x01)) }
        assertDecodeError(DecodeError.InvalidMutability) { decodeModule(import(0x03, 0x7F, 0x02)) }
    }

    @Test
    fun functionAndCodeSections() {
        val body =
            Wasm.bytes(
                0x02, // two groups of locals
                0x03, 0x7F, // 3 x i32
                0x01, 0x7E, // 1 x i64
                0x20, 0x00, // local.get 0
                0x1A, // drop
                0x0B, // end
            )
        val module =
            decodeModule(
                Wasm.module(
                    Wasm.section(Wasm.FUNCTION, Wasm.bytes(0x02, 0x00, 0x07)),
                    Wasm.section(Wasm.CODE, Wasm.vec(Wasm.u32(body.size) + body, Wasm.EMPTY_BODY)),
                ),
            )
        assertEquals(listOf(0u, 7u), module.functions)
        assertEquals(2, module.code.size)
        assertEquals(listOf(LocalGroup(3u, ValueType.I32), LocalGroup(1u, ValueType.I64)), module.code[0].locals)
        assertEquals(listOf(Instruction.LocalGet(0u), Instruction.Drop), module.code[0].instructions)
        assertTrue(module.code[1].locals.isEmpty())
        assertTrue(module.code[1].instructions.isEmpty())
    }

    @Test
    fun functionAndCodeCountsMustMatch() {
        assertDecodeError(DecodeError.FunctionCodeCountMismatch) {
            decodeModule(Wasm.module(Wasm.section(Wasm.FUNCTION, Wasm.bytes(0x01, 0x00))))
        }
        assertDecodeError(DecodeError.FunctionCodeCountMismatch) {
            decodeModule(Wasm.module(Wasm.section(Wasm.CODE, Wasm.vec(Wasm.EMPTY_BODY))))
        }
        assertDecodeError(DecodeError.FunctionCodeCountMismatch) {
            decodeModule(
                Wasm.module(
                    Wasm.section(Wasm.FUNCTION, Wasm.bytes(0x02, 0x00, 0x00)),
                    Wasm.section(Wasm.CODE, Wasm.vec(Wasm.EMPTY_BODY)),
                ),
            )
        }
    }

    @Test
    fun functionBodyIsChecked() {
        fun code(vararg entry: Int) =
            Wasm.module(
                Wasm.section(Wasm.FUNCTION, Wasm.bytes(0x01, 0x00)),
                Wasm.section(Wasm.CODE, Wasm.vec(Wasm.bytes(*entry))),
            )

        // No `end` at the end of the body.
        assertDecodeError(DecodeError.MissingEnd) { decodeModule(code(0x02, 0x00, 0x01)) }
        // Nothing after the locals.
        assertDecodeError(DecodeError.MissingEnd) { decodeModule(code(0x01, 0x00)) }
        // The body goes on after the `end` that closes it.
        assertDecodeError(DecodeError.FunctionSizeMismatch) { decodeModule(code(0x03, 0x00, 0x0B, 0x01)) }
        assertDecodeError(DecodeError.FunctionSizeMismatch) { decodeModule(code(0x03, 0x00, 0x0B, 0x0B)) }
        // An instruction's immediate runs past the body, though the section has more bytes.
        assertDecodeError(DecodeError.UnexpectedEnd) {
            decodeModule(
                Wasm.module(
                    Wasm.section(Wasm.FUNCTION, Wasm.bytes(0x02, 0x00, 0x00)),
                    Wasm.section(Wasm.CODE, Wasm.vec(Wasm.bytes(0x02, 0x00, 0x41), Wasm.EMPTY_BODY)),
                ),
            )
        }
        assertDecodeError(DecodeError.InvalidOpcode) { decodeModule(code(0x03, 0x00, 0x06, 0x0B)) }
        // The body claims more bytes than the section holds.
        assertDecodeError(DecodeError.UnexpectedEnd) { decodeModule(code(0x05, 0x00, 0x0B)) }
        // 2^32 locals: two groups of 2^31.
        assertDecodeError(DecodeError.TooManyLocals) {
            decodeModule(
                code(
                    0x0E,
                    0x02,
                    0x80, 0x80, 0x80, 0x80, 0x08, 0x7F,
                    0x80, 0x80, 0x80, 0x80, 0x08, 0x7F,
                    0x0B,
                ),
            )
        }
    }

    @Test
    fun tableAndMemorySections() {
        val module =
            decodeModule(
                Wasm.module(
                    Wasm.section(Wasm.TABLE, Wasm.bytes(0x02, 0x70, 0x01, 0x01, 0x0A, 0x6F, 0x00, 0x00)),
                    Wasm.section(Wasm.MEMORY, Wasm.bytes(0x01, 0x01, 0x01, 0x80, 0x80, 0x04)),
                ),
            )
        assertEquals(
            listOf(TableType(ValueType.FuncRef, Limits(1u, 10u)), TableType(ValueType.ExternRef, Limits(0u, null))),
            module.tables,
        )
        assertEquals(listOf(MemoryType(Limits(1u, 65536u))), module.memories)
    }

    @Test
    fun sharedAndSixtyFourBitLimitsAreRejectedForNow() {
        assertDecodeError(DecodeError.InvalidLimits) {
            decodeModule(Wasm.module(Wasm.section(Wasm.MEMORY, Wasm.bytes(0x01, 0x03, 0x01, 0x02))))
        }
        assertDecodeError(DecodeError.InvalidLimits) {
            decodeModule(Wasm.module(Wasm.section(Wasm.MEMORY, Wasm.bytes(0x01, 0x04, 0x01))))
        }
    }

    @Test
    fun globalSectionDecodesEveryConstantInstruction() {
        val module =
            decodeModule(
                Wasm.module(
                    Wasm.section(
                        Wasm.GLOBAL,
                        Wasm.vec(
                            Wasm.bytes(0x7F, 0x01, 0x41, 0x7F, 0x0B), // (mut i32) i32.const -1
                            Wasm.bytes(0x7E, 0x00, 0x42, 0x2A, 0x0B), // i64 i64.const 42
                            Wasm.bytes(0x7D, 0x00, 0x43, 0x00, 0x00, 0xC0, 0x3F, 0x0B), // f32.const 1.5
                            // f64.const -2
                            Wasm.bytes(0x7C, 0x00, 0x44, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xC0, 0x0B),
                            Wasm.bytes(0x7F, 0x00, 0x23, 0x03, 0x0B), // global.get 3
                            Wasm.bytes(0x70, 0x00, 0xD0, 0x70, 0x0B), // ref.null func
                            Wasm.bytes(0x70, 0x00, 0xD2, 0x09, 0x0B), // ref.func 9
                        ),
                    ),
                ),
            )

        fun global(
            type: ValueType,
            instruction: Instruction,
            mutable: Boolean = false,
        ) = Global(GlobalType(type, mutable), ConstExpression(listOf(instruction)))

        assertEquals(
            listOf(
                global(ValueType.I32, Instruction.I32Const(-1), mutable = true),
                global(ValueType.I64, Instruction.I64Const(42)),
                global(ValueType.F32, Instruction.F32Const(1.5f.toRawBits())),
                global(ValueType.F64, Instruction.F64Const((-2.0).toRawBits())),
                global(ValueType.I32, Instruction.GlobalGet(3u)),
                global(ValueType.FuncRef, Instruction.RefNull(ValueType.FuncRef)),
                global(ValueType.FuncRef, Instruction.RefFunc(9u)),
            ),
            module.globals,
        )
    }

    @Test
    fun constantExpressionsDecodeLikeAnyOtherExpression() {
        // i32.const 1, i32.add: not a constant expression, but that is for validation to say.
        val global = Wasm.bytes(0x7F, 0x00, 0x41, 0x01, 0x6A, 0x0B)
        val module = decodeModule(Wasm.module(Wasm.section(Wasm.GLOBAL, Wasm.vec(global))))
        assertEquals(
            listOf(Instruction.I32Const(1), Instruction.Numeric(NumericOp.I32Add)),
            module.globals.single().init.instructions,
        )

        assertDecodeError(DecodeError.MissingEnd) {
            decodeModule(Wasm.module(Wasm.section(Wasm.GLOBAL, Wasm.vec(Wasm.bytes(0x7F, 0x00, 0x41, 0x01)))))
        }
        assertDecodeError(DecodeError.InvalidReferenceType) {
            decodeModule(Wasm.module(Wasm.section(Wasm.GLOBAL, Wasm.vec(Wasm.bytes(0x70, 0x00, 0xD0, 0x7F, 0x0B)))))
        }
        assertDecodeError(DecodeError.InvalidOpcode) {
            decodeModule(Wasm.module(Wasm.section(Wasm.GLOBAL, Wasm.vec(Wasm.bytes(0x7F, 0x00, 0xFF, 0x0B)))))
        }
    }

    @Test
    fun dataSegmentInstructionsInABodyNeedTheDataCountSection() {
        // No locals, data.drop 0, end.
        val body = Wasm.bytes(0x05, 0x00, 0xFC, 0x09, 0x00, 0x0B)
        val function = Wasm.section(Wasm.FUNCTION, Wasm.bytes(0x01, 0x00))
        val code = Wasm.section(Wasm.CODE, Wasm.vec(body))

        assertDecodeError(DecodeError.DataCountRequired) { decodeModule(Wasm.module(function, code)) }

        val dataCount = Wasm.section(Wasm.DATA_COUNT, Wasm.bytes(0x00))
        val module = decodeModule(Wasm.module(function, dataCount, code))
        assertEquals(listOf<Instruction>(Instruction.DataDrop(0u)), module.code.single().instructions)

        // The rule is about function bodies only: elsewhere validation rejects the instruction.
        val global = Wasm.section(Wasm.GLOBAL, Wasm.vec(Wasm.bytes(0x7F, 0x00, 0xFC, 0x09, 0x00, 0x0B)))
        assertEquals(1, decodeModule(Wasm.module(global)).globals.size)
    }

    @Test
    fun exportAndStartSections() {
        val module =
            decodeModule(
                Wasm.module(
                    Wasm.section(
                        Wasm.EXPORT,
                        Wasm.vec(
                            Wasm.name("run") + Wasm.bytes(0x00, 0x02),
                            Wasm.name("table") + Wasm.bytes(0x01, 0x00),
                            Wasm.name("memory") + Wasm.bytes(0x02, 0x00),
                            Wasm.name("π") + Wasm.bytes(0x03, 0x80, 0x01),
                        ),
                    ),
                    Wasm.section(Wasm.START, Wasm.bytes(0x02)),
                ),
            )
        assertEquals(
            listOf(
                Export("run", ExternalKind.Function, 2u),
                Export("table", ExternalKind.Table, 0u),
                Export("memory", ExternalKind.Memory, 0u),
                Export("π", ExternalKind.Global, 128u),
            ),
            module.exports,
        )
        assertEquals(2u, module.start)
    }

    @Test
    fun exportSectionRejectsBadEntries() {
        assertDecodeError(DecodeError.InvalidExternalKind) {
            decodeModule(Wasm.module(Wasm.section(Wasm.EXPORT, Wasm.vec(Wasm.name("x") + Wasm.bytes(0x04, 0x00)))))
        }
        assertDecodeError(DecodeError.InvalidUtf8) {
            decodeModule(Wasm.module(Wasm.section(Wasm.EXPORT, Wasm.bytes(0x01, 0x01, 0xFF, 0x00, 0x00))))
        }
    }

    @Test
    fun elementSectionDecodesAllEightForms() {
        val module =
            decodeModule(
                Wasm.module(
                    Wasm.section(
                        Wasm.ELEMENT,
                        Wasm.vec(
                            Wasm.bytes(0x00) + i32Const0 + Wasm.bytes(0x02, 0x01, 0x02),
                            Wasm.bytes(0x01, 0x00, 0x01, 0x03),
                            Wasm.bytes(0x02, 0x05) + i32Const0 + Wasm.bytes(0x00, 0x01, 0x04),
                            Wasm.bytes(0x03, 0x00, 0x00),
                            Wasm.bytes(0x04) + i32Const0 + Wasm.bytes(0x01, 0xD2, 0x06, 0x0B),
                            Wasm.bytes(0x05, 0x6F, 0x01, 0xD0, 0x6F, 0x0B),
                            Wasm.bytes(0x06, 0x07) + i32Const0 + Wasm.bytes(0x70, 0x01, 0xD0, 0x70, 0x0B),
                            Wasm.bytes(0x07, 0x70, 0x00),
                        ),
                    ),
                ),
            )
        val elements = module.elements
        assertEquals(8, elements.size)

        assertEquals(ElementMode.Active(0u, offset0), elements[0].mode)
        assertEquals(ValueType.FuncRef, elements[0].type)
        assertEquals(listOf(refFunc(1u), refFunc(2u)), elements[0].init)

        assertEquals(ElementMode.Passive, elements[1].mode)
        assertEquals(listOf(refFunc(3u)), elements[1].init)

        assertEquals(ElementMode.Active(5u, offset0), elements[2].mode)
        assertEquals(listOf(refFunc(4u)), elements[2].init)

        assertEquals(ElementMode.Declarative, elements[3].mode)
        assertTrue(elements[3].init.isEmpty())

        assertEquals(ElementMode.Active(0u, offset0), elements[4].mode)
        assertEquals(listOf(refFunc(6u)), elements[4].init)

        assertEquals(ElementMode.Passive, elements[5].mode)
        assertEquals(ValueType.ExternRef, elements[5].type)
        assertEquals(listOf(ConstExpression(listOf(Instruction.RefNull(ValueType.ExternRef)))), elements[5].init)

        assertEquals(ElementMode.Active(7u, offset0), elements[6].mode)
        assertEquals(ValueType.FuncRef, elements[6].type)

        assertEquals(ElementMode.Declarative, elements[7].mode)
    }

    @Test
    fun elementSectionRejectsBadFlagsAndKinds() {
        assertDecodeError(DecodeError.InvalidSegmentFlags) {
            decodeModule(Wasm.module(Wasm.section(Wasm.ELEMENT, Wasm.vec(Wasm.bytes(0x08, 0x00)))))
        }
        assertDecodeError(DecodeError.InvalidElementKind) {
            decodeModule(Wasm.module(Wasm.section(Wasm.ELEMENT, Wasm.vec(Wasm.bytes(0x01, 0x01, 0x00)))))
        }
    }

    @Test
    fun dataSectionDecodesAllThreeForms() {
        val module =
            decodeModule(
                Wasm.module(
                    Wasm.section(Wasm.DATA_COUNT, Wasm.bytes(0x03)),
                    Wasm.section(
                        Wasm.DATA,
                        Wasm.vec(
                            Wasm.bytes(0x00) + i32Const0 + Wasm.bytes(0x02, 0xAA, 0xBB),
                            Wasm.bytes(0x01, 0x00),
                            Wasm.bytes(0x02, 0x01) + i32Const0 + Wasm.bytes(0x01, 0xCC),
                        ),
                    ),
                ),
            )
        assertEquals(3u, module.dataCount)
        assertEquals(DataMode.Active(0u, offset0), module.data[0].mode)
        assertEquals(listOf(0xAA.toByte(), 0xBB.toByte()), module.data[0].bytes.toList())
        assertEquals(DataMode.Passive, module.data[1].mode)
        assertTrue(module.data[1].bytes.isEmpty())
        assertEquals(DataMode.Active(1u, offset0), module.data[2].mode)
        assertEquals(listOf(0xCC.toByte()), module.data[2].bytes.toList())
    }

    @Test
    fun dataCountMustMatchTheDataSection() {
        assertDecodeError(DecodeError.DataCountMismatch) {
            decodeModule(Wasm.module(Wasm.section(Wasm.DATA_COUNT, Wasm.bytes(0x01))))
        }
        assertDecodeError(DecodeError.DataCountMismatch) {
            decodeModule(
                Wasm.module(
                    Wasm.section(Wasm.DATA_COUNT, Wasm.bytes(0x00)),
                    Wasm.section(Wasm.DATA, Wasm.vec(Wasm.bytes(0x01, 0x00))),
                ),
            )
        }
        assertDecodeError(DecodeError.InvalidSegmentFlags) {
            decodeModule(Wasm.module(Wasm.section(Wasm.DATA, Wasm.vec(Wasm.bytes(0x03, 0x00)))))
        }
        // A data count of zero with no data section is consistent.
        assertEquals(0u, decodeModule(Wasm.module(Wasm.section(Wasm.DATA_COUNT, Wasm.bytes(0x00)))).dataCount)
    }

    @Test
    fun customSectionsMayAppearAnywhereAndRepeat() {
        val module =
            decodeModule(
                Wasm.module(
                    Wasm.section(Wasm.CUSTOM, Wasm.name("first") + Wasm.bytes(0x01, 0x02)),
                    Wasm.section(Wasm.TYPE, Wasm.vec()),
                    Wasm.section(Wasm.CUSTOM, Wasm.name("first")),
                    Wasm.section(Wasm.START, Wasm.bytes(0x00)),
                    Wasm.section(Wasm.CUSTOM, Wasm.name("name") + Wasm.bytes(0xFF)),
                ),
            )
        assertEquals(listOf("first", "first", "name"), module.customSections.map { it.name })
        assertEquals(listOf<Byte>(1, 2), module.customSections[0].bytes.toList())
        assertTrue(module.customSections[1].bytes.isEmpty())
    }

    @Test
    fun customSectionNeedsAName() {
        assertDecodeError(DecodeError.UnexpectedEnd) {
            decodeModule(Wasm.module(Wasm.section(Wasm.CUSTOM, ByteArray(0))))
        }
        // The name claims five bytes but the section holds two.
        assertDecodeError(DecodeError.UnexpectedEnd) {
            decodeModule(
                Wasm.module(Wasm.section(Wasm.CUSTOM, Wasm.bytes(0x05, 0x61, 0x62)) + Wasm.bytes(0x00, 0x00, 0x00)),
            )
        }
    }

    // Module structure

    @Test
    fun sectionsMustBeInOrderAndUnique() {
        val type = Wasm.section(Wasm.TYPE, Wasm.vec())
        val import = Wasm.section(Wasm.IMPORT, Wasm.vec())
        assertDecodeError(DecodeError.SectionOutOfOrder, offset = Wasm.HEADER.size + import.size) {
            decodeModule(Wasm.module(import, type))
        }
        assertDecodeError(DecodeError.SectionOutOfOrder) { decodeModule(Wasm.module(type, type)) }
        // The data count section sits between element and code even though its id is the highest.
        assertDecodeError(DecodeError.SectionOutOfOrder) {
            decodeModule(
                Wasm.module(
                    Wasm.section(Wasm.FUNCTION, Wasm.vec()),
                    Wasm.section(Wasm.CODE, Wasm.vec()),
                    Wasm.section(Wasm.DATA_COUNT, Wasm.bytes(0x00)),
                ),
            )
        }
        decodeModule(
            Wasm.module(
                Wasm.section(Wasm.ELEMENT, Wasm.vec()),
                Wasm.section(Wasm.DATA_COUNT, Wasm.bytes(0x00)),
                Wasm.section(Wasm.CODE, Wasm.vec()),
                Wasm.section(Wasm.DATA, Wasm.vec()),
            ),
        )
    }

    @Test
    fun unknownSectionIdsAreRejected() {
        assertDecodeError(DecodeError.InvalidSectionId, offset = Wasm.HEADER.size) {
            decodeModule(Wasm.module(Wasm.bytes(0x0D, 0x00)))
        }
        assertDecodeError(DecodeError.InvalidSectionId) { decodeModule(Wasm.module(Wasm.bytes(0x7F, 0x00))) }
    }

    @Test
    fun sectionSizeMustMatchItsContent() {
        // One byte of junk after a complete type section body.
        assertDecodeError(DecodeError.SectionSizeMismatch) {
            decodeModule(Wasm.module(Wasm.bytes(Wasm.TYPE, 0x02, 0x00, 0x00)))
        }
        // The size is one byte short of the content.
        assertDecodeError(DecodeError.UnexpectedEnd) {
            decodeModule(Wasm.module(Wasm.bytes(Wasm.TYPE, 0x03, 0x01, 0x60, 0x00, 0x00)))
        }
        // The section claims more bytes than the file has.
        assertDecodeError(DecodeError.UnexpectedEnd) { decodeModule(Wasm.module(Wasm.bytes(Wasm.TYPE, 0x10, 0x00))) }
        // A section id with no size.
        assertDecodeError(DecodeError.UnexpectedEnd) { decodeModule(Wasm.module(Wasm.bytes(Wasm.TYPE))) }
        // A section with no content cannot hold its vector count.
        assertDecodeError(DecodeError.UnexpectedEnd) { decodeModule(Wasm.module(Wasm.bytes(Wasm.TYPE, 0x00))) }
    }

    @Test
    fun hugeVectorCountIsRejectedWithoutAllocating() {
        assertDecodeError(DecodeError.UnexpectedEnd) {
            decodeModule(Wasm.module(Wasm.section(Wasm.TYPE, Wasm.bytes(0xFF, 0xFF, 0xFF, 0xFF, 0x0F))))
        }
        assertDecodeError(DecodeError.UnexpectedEnd) {
            decodeModule(Wasm.module(Wasm.section(Wasm.FUNCTION, Wasm.bytes(0xFF, 0xFF, 0xFF, 0xFF, 0x0F, 0x00))))
        }
    }

    // A module produced by a real toolchain

    @Test
    fun moduleFromWasmTools() {
        // Snapshot of testdata/exports.wasm (wasm-tools parse testdata/exports.wat).
        val module =
            decodeModule(
                Wasm.hex(
                    """
                    0061736d0100000001150460017f0060027f7f017f60027f7e027e7f60000002
                    0b0103656e76036c6f670000030403010203040401700001050401010102060b
                    027f0141000b7e00422a0b073b07066d656d6f72790200057461626c65010007
                    636f756e746572030006616e7377657203010361646400010473776170000206
                    5f737461727400030907010041000b01010a17030700200020016a0b06002001
                    20000b0600410710000b0b09010041080b036b7761000d046e616d6501060100
                    036c6f67
                    """,
                ),
            )
        assertEquals(4, module.types.size)
        assertEquals(listOf(Import("env", "log", ImportDescriptor.Function(0u))), module.imports)
        assertEquals(listOf(1u, 2u, 3u), module.functions)
        assertEquals(listOf(TableType(ValueType.FuncRef, Limits(1u, null))), module.tables)
        assertEquals(listOf(MemoryType(Limits(1u, 2u))), module.memories)
        assertEquals(2, module.globals.size)
        assertEquals(
            listOf("memory", "table", "counter", "answer", "add", "swap", "_start"),
            module.exports.map { it.name },
        )
        assertEquals(1, module.elements.size)
        assertEquals(3, module.code.size)
        assertEquals(
            listOf(Instruction.LocalGet(0u), Instruction.LocalGet(1u), Instruction.Numeric(NumericOp.I32Add)),
            module.code[0].instructions,
        )
        assertEquals(listOf(Instruction.I32Const(7), Instruction.Call(0u)), module.code[2].instructions)
        assertEquals("kwa", module.data.single().bytes.decodeToString())
        assertEquals(listOf("name"), module.customSections.map { it.name })

        // Function index space: the import first, then the three defined functions.
        assertEquals(FunctionType(listOf(ValueType.I32), emptyList()), module.functionType(0u))
        assertEquals(FunctionType(listOf(ValueType.I32, ValueType.I32), listOf(ValueType.I32)), module.functionType(1u))
        assertEquals(FunctionType(emptyList(), emptyList()), module.functionType(3u))
        assertNull(module.functionType(4u))
        assertEquals(GlobalType(ValueType.I32, mutable = true), module.globalType(0u))
        assertNull(module.globalType(2u))
        assertEquals(MemoryType(Limits(1u, 2u)), module.memoryType(0u))
        assertNull(module.tableType(1u))
    }
}
