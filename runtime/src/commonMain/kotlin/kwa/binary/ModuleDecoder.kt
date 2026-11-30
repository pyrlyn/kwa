package kwa.binary

import kwa.module.ConstExpression
import kwa.module.ConstInstruction
import kwa.module.CustomSection
import kwa.module.DataMode
import kwa.module.DataSegment
import kwa.module.ElementMode
import kwa.module.ElementSegment
import kwa.module.Export
import kwa.module.ExternalKind
import kwa.module.FunctionBody
import kwa.module.FunctionType
import kwa.module.Global
import kwa.module.GlobalType
import kwa.module.Import
import kwa.module.ImportDescriptor
import kwa.module.Limits
import kwa.module.LocalGroup
import kwa.module.MemoryType
import kwa.module.Module
import kwa.module.TableType
import kwa.module.ValueType

/**
 * Decodes a module in the WebAssembly binary format.
 *
 * The result reflects the shape of the binary only: indices are not resolved and function bodies
 * are kept as bytes. [bytes] is untrusted input; any malformed binary ends in a
 * [ModuleDecodeException], never in another exception or an allocation sized by the input's claims.
 */
public fun decodeModule(bytes: ByteArray): Module = ModuleDecoder(ByteReader(bytes)).decode()

private class ModuleDecoder(
    private val input: ByteReader,
) {
    private var types: List<FunctionType> = emptyList()
    private var imports: List<Import> = emptyList()
    private var functions: List<UInt> = emptyList()
    private var tables: List<TableType> = emptyList()
    private var memories: List<MemoryType> = emptyList()
    private var globals: List<Global> = emptyList()
    private var exports: List<Export> = emptyList()
    private var start: UInt? = null
    private var elements: List<ElementSegment> = emptyList()
    private var dataCount: UInt? = null
    private var code: List<FunctionBody> = emptyList()
    private var data: List<DataSegment> = emptyList()
    private val customSections = mutableListOf<CustomSection>()

    fun decode(): Module {
        readHeader()
        var last = SectionId.Custom
        while (!input.isAtEnd) {
            val idOffset = input.offset
            val idByte = input.readByte()
            val id =
                SectionId.fromId(idByte)
                    ?: input.fail(DecodeError.InvalidSectionId, "malformed section id ${hex(idByte)}", idOffset)
            val section = input.slice(input.readCount("section size"))
            if (id != SectionId.Custom) {
                if (id.ordinal <= last.ordinal) {
                    input.fail(
                        DecodeError.SectionOutOfOrder,
                        "section $id is repeated or follows section $last",
                        idOffset,
                    )
                }
                last = id
            }
            readSection(id, section)
            if (!section.isAtEnd) {
                section.fail(
                    DecodeError.SectionSizeMismatch,
                    "section $id has ${section.remaining} bytes after its content",
                )
            }
        }
        checkCounts()
        return Module(
            types = types,
            imports = imports,
            functions = functions,
            tables = tables,
            memories = memories,
            globals = globals,
            exports = exports,
            start = start,
            elements = elements,
            dataCount = dataCount,
            code = code,
            data = data,
            customSections = customSections,
        )
    }

    private fun readHeader() {
        val magicOffset = input.offset
        if (!input.readBytes(MAGIC.size).contentEquals(MAGIC)) {
            input.fail(DecodeError.BadMagic, "magic header not detected", magicOffset)
        }
        val versionOffset = input.offset
        val version = input.readFixedU32()
        if (version != VERSION) {
            input.fail(DecodeError.UnsupportedVersion, "unknown binary version $version", versionOffset)
        }
    }

    private fun readSection(
        id: SectionId,
        section: ByteReader,
    ) {
        when (id) {
            SectionId.Custom ->
                customSections += CustomSection(section.readName(), section.readBytes(section.remaining))
            SectionId.Type -> types = section.readVector("types") { readFunctionType() }
            SectionId.Import -> imports = section.readVector("imports") { readImport() }
            SectionId.Function -> functions = section.readVector("functions") { readU32() }
            SectionId.Table -> tables = section.readVector("tables") { readTableType() }
            SectionId.Memory -> memories = section.readVector("memories") { MemoryType(readLimits()) }
            SectionId.Global ->
                globals = section.readVector("globals") { Global(readGlobalType(), readConstExpression()) }
            SectionId.Export ->
                exports = section.readVector("exports") { Export(readName(), readExternalKind(), readU32()) }
            SectionId.Start -> start = section.readU32()
            SectionId.Element -> elements = section.readVector("element segments") { readElementSegment() }
            SectionId.DataCount -> dataCount = section.readU32()
            SectionId.Code -> code = section.readVector("function bodies") { readFunctionBody() }
            SectionId.Data -> data = section.readVector("data segments") { readDataSegment() }
        }
    }

    // These two rules span sections, so they can only be checked once every section is read.
    private fun checkCounts() {
        if (functions.size != code.size) {
            input.fail(
                DecodeError.FunctionCodeCountMismatch,
                "function and code section have inconsistent lengths: ${functions.size} and ${code.size}",
            )
        }
        val declared = dataCount
        if (declared != null && declared != data.size.toUInt()) {
            input.fail(
                DecodeError.DataCountMismatch,
                "data count and data section have inconsistent lengths: $declared and ${data.size}",
            )
        }
    }
}

private inline fun <T> ByteReader.readVector(
    what: String,
    item: ByteReader.() -> T,
): List<T> {
    val count = readCount("number of $what")
    return List(count) { item() }
}

private fun ByteReader.readValueType(): ValueType {
    val at = offset
    return when (val code = readByte()) {
        TYPE_I32 -> ValueType.I32
        TYPE_I64 -> ValueType.I64
        TYPE_F32 -> ValueType.F32
        TYPE_F64 -> ValueType.F64
        TYPE_V128 -> ValueType.V128
        TYPE_FUNCREF -> ValueType.FuncRef
        TYPE_EXTERNREF -> ValueType.ExternRef
        else -> fail(DecodeError.InvalidValueType, "malformed value type ${hex(code)}", at)
    }
}

private fun ByteReader.readReferenceType(): ValueType {
    val at = offset
    return when (val code = readByte()) {
        TYPE_FUNCREF -> ValueType.FuncRef
        TYPE_EXTERNREF -> ValueType.ExternRef
        else -> fail(DecodeError.InvalidReferenceType, "malformed reference type ${hex(code)}", at)
    }
}

private fun ByteReader.readFunctionType(): FunctionType {
    val at = offset
    val form = readByte()
    if (form != TYPE_FORM_FUNCTION) fail(DecodeError.InvalidTypeForm, "malformed type form ${hex(form)}", at)
    val parameters = readVector("parameter types") { readValueType() }
    return FunctionType(parameters, readVector("result types") { readValueType() })
}

private fun ByteReader.readLimits(): Limits {
    val at = offset
    return when (val flags = readByte()) {
        LIMITS_MIN_ONLY -> Limits(readU32(), null)
        LIMITS_MIN_AND_MAX -> Limits(readU32(), readU32())
        // Shared (threads) and 64-bit (memory64) limits use further flag bits; neither is supported yet.
        else -> fail(DecodeError.InvalidLimits, "malformed or unsupported limits flags ${hex(flags)}", at)
    }
}

private fun ByteReader.readTableType(): TableType = TableType(readReferenceType(), readLimits())

private fun ByteReader.readGlobalType(): GlobalType {
    val type = readValueType()
    val at = offset
    return when (val mutability = readByte()) {
        GLOBAL_IMMUTABLE -> GlobalType(type, mutable = false)
        GLOBAL_MUTABLE -> GlobalType(type, mutable = true)
        else -> fail(DecodeError.InvalidMutability, "malformed mutability ${hex(mutability)}", at)
    }
}

private fun ByteReader.readExternalKind(): ExternalKind {
    val at = offset
    return when (val kind = readByte()) {
        KIND_FUNCTION -> ExternalKind.Function
        KIND_TABLE -> ExternalKind.Table
        KIND_MEMORY -> ExternalKind.Memory
        KIND_GLOBAL -> ExternalKind.Global
        else -> fail(DecodeError.InvalidExternalKind, "malformed import or export kind ${hex(kind)}", at)
    }
}

private fun ByteReader.readImport(): Import {
    val module = readName()
    val name = readName()
    val descriptor =
        when (readExternalKind()) {
            ExternalKind.Function -> ImportDescriptor.Function(readU32())
            ExternalKind.Table -> ImportDescriptor.Table(readTableType())
            ExternalKind.Memory -> ImportDescriptor.Memory(MemoryType(readLimits()))
            ExternalKind.Global -> ImportDescriptor.Global(readGlobalType())
        }
    return Import(module, name, descriptor)
}

/**
 * Reads instructions up to `end`. Only the constant instructions of WebAssembly 2.0 are accepted;
 * anything else is reported as unsupported here, although the spec makes it a validation error.
 * This goes away when the full instruction decoder lands.
 */
private fun ByteReader.readConstExpression(): ConstExpression {
    val instructions = mutableListOf<ConstInstruction>()
    while (true) {
        val at = offset
        when (val opcode = readByte()) {
            OP_END -> return ConstExpression(instructions)
            OP_I32_CONST -> instructions += ConstInstruction.I32Const(readS32())
            OP_I64_CONST -> instructions += ConstInstruction.I64Const(readS64())
            OP_F32_CONST -> instructions += ConstInstruction.F32Const(readF32Bits())
            OP_F64_CONST -> instructions += ConstInstruction.F64Const(readF64Bits())
            OP_GLOBAL_GET -> instructions += ConstInstruction.GlobalGet(readU32())
            OP_REF_NULL -> instructions += ConstInstruction.RefNull(readReferenceType())
            OP_REF_FUNC -> instructions += ConstInstruction.RefFunc(readU32())
            else ->
                fail(
                    DecodeError.UnsupportedConstInstruction,
                    "opcode ${hex(opcode)} is not accepted in a constant expression",
                    at,
                )
        }
    }
}

private fun ByteReader.readElementKind(): ValueType {
    val at = offset
    val kind = readByte()
    if (kind != ELEMENT_KIND_FUNCREF) fail(DecodeError.InvalidElementKind, "malformed element kind ${hex(kind)}", at)
    return ValueType.FuncRef
}

private fun ByteReader.readElementSegment(): ElementSegment {
    val at = offset
    val flags = readU32()
    if (flags > ELEMENT_FLAGS_MAX.toUInt()) {
        fail(DecodeError.InvalidSegmentFlags, "malformed element segment flags $flags", at)
    }
    val bits = flags.toInt()
    val notActive = bits and ELEMENT_FLAG_NOT_ACTIVE != 0
    val secondBit = bits and ELEMENT_FLAG_EXPLICIT_TABLE_OR_DECLARATIVE != 0
    val usesExpressions = bits and ELEMENT_FLAG_EXPRESSIONS != 0

    val mode =
        when {
            !notActive -> ElementMode.Active(if (secondBit) readU32() else DEFAULT_INDEX, readConstExpression())
            secondBit -> ElementMode.Declarative
            else -> ElementMode.Passive
        }
    // Only the active form without a table index has no type field; it is always funcref.
    val hasTypeField = notActive || secondBit
    val type =
        when {
            !hasTypeField -> ValueType.FuncRef
            usesExpressions -> readReferenceType()
            else -> readElementKind()
        }
    val init =
        if (usesExpressions) {
            readVector("element expressions") { readConstExpression() }
        } else {
            readVector("function indices") { ConstExpression(listOf(ConstInstruction.RefFunc(readU32()))) }
        }
    return ElementSegment(type, mode, init)
}

private fun ByteReader.readDataSegment(): DataSegment {
    val at = offset
    val mode =
        when (val flags = readU32()) {
            DATA_ACTIVE.toUInt() -> DataMode.Active(DEFAULT_INDEX, readConstExpression())
            DATA_PASSIVE.toUInt() -> DataMode.Passive
            DATA_ACTIVE_EXPLICIT_MEMORY.toUInt() -> DataMode.Active(readU32(), readConstExpression())
            else -> fail(DecodeError.InvalidSegmentFlags, "malformed data segment flags $flags", at)
        }
    return DataSegment(mode, readBytes(readCount("data segment size")))
}

private fun ByteReader.readFunctionBody(): FunctionBody {
    val body = slice(readCount("function body size"))
    var total = 0UL
    val locals =
        body.readVector("local groups") {
            val at = offset
            val count = readU32()
            total += count
            if (total > UInt.MAX_VALUE) {
                fail(DecodeError.TooManyLocals, "too many locals: more than ${UInt.MAX_VALUE}", at)
            }
            LocalGroup(count, readValueType())
        }
    val codeOffset = body.offset
    val code = body.readBytes(body.remaining)
    if (code.lastOrNull()?.toInt() != OP_END) {
        body.fail(DecodeError.MissingEnd, "function body does not finish with end", codeOffset)
    }
    return FunctionBody(locals, code)
}
