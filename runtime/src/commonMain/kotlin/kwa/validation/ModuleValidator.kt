package kwa.validation

import kwa.module.ConstExpression
import kwa.module.DataMode
import kwa.module.ElementMode
import kwa.module.ExternalKind
import kwa.module.FunctionType
import kwa.module.ImportDescriptor
import kwa.module.Instruction
import kwa.module.Limits
import kwa.module.MemoryType
import kwa.module.Module
import kwa.module.TableType
import kwa.module.TagType
import kwa.module.ValueType
import kwa.module.at

/** A page is 64 KiB, and a 32-bit address reaches 4 GiB. */
internal const val MAX_MEMORY_PAGES: UInt = 65536u

/**
 * The limits other engines agreed on for the web. Without them the cost of checking one call or
 * branch would grow with the size of the type section instead of staying bounded.
 */
internal const val MAX_FUNCTION_PARAMETERS = 1000
internal const val MAX_FUNCTION_RESULTS = 1000

/**
 * Checks [module] against the validation rules of WebAssembly 2.0, exception handling and tail calls, and throws
 * [ModuleValidationException] at the first one it breaks. A module that passes is type-correct:
 * every index points at something and every instruction finds the operands it expects.
 *
 * [module] is untrusted. The work done is bounded by its size, and nothing here recurses on its
 * nesting.
 */
public fun validateModule(module: Module) {
    ModuleValidator(module).validate()
}

private class ModuleValidator(
    private val module: Module,
) {
    fun validate() {
        checkTypes()
        checkImports()
        checkFunctions()
        module.tables.forEachIndexed { index, table -> checkTable(table, "table $index") }
        module.memories.forEachIndexed { index, memory -> checkMemory(memory, "memory $index") }
        if (module.memorySpace.size > 1) {
            fail(ValidationError.MultipleMemories, "module", "multiple memories: ${module.memorySpace.size}")
        }
        checkTags()
        module.globals.forEachIndexed { index, global ->
            checkConstExpression(global.init, global.type.valueType, "global $index")
        }
        checkExports()
        checkStart()
        checkElements()
        checkData()
        checkBodies()
    }

    private fun fail(
        error: ValidationError,
        where: String,
        detail: String,
    ): Nothing = throw ModuleValidationException(error, "$where: $detail")

    private fun checkTypes() {
        module.types.forEachIndexed { index, type ->
            if (type.parameters.size > MAX_FUNCTION_PARAMETERS || type.results.size > MAX_FUNCTION_RESULTS) {
                fail(
                    ValidationError.ImplementationLimit,
                    "type $index",
                    "a function type may have at most $MAX_FUNCTION_PARAMETERS parameters " +
                        "and $MAX_FUNCTION_RESULTS results",
                )
            }
        }
    }

    private fun checkImports() {
        module.imports.forEachIndexed { index, import ->
            val where = "import $index"
            when (val descriptor = import.descriptor) {
                is ImportDescriptor.Function -> checkTypeIndex(descriptor.typeIndex, where)
                is ImportDescriptor.Table -> checkTable(descriptor.type, where)
                is ImportDescriptor.Memory -> checkMemory(descriptor.type, where)
                is ImportDescriptor.Global -> Unit
                is ImportDescriptor.Tag -> checkTag(descriptor.type, where)
            }
        }
    }

    private fun checkTypeIndex(
        index: UInt,
        where: String,
    ): FunctionType = module.types.at(index) ?: fail(ValidationError.UnknownType, where, "unknown type $index")

    private fun checkTags() {
        val imported = module.tagSpace.size - module.tags.size
        module.tags.forEachIndexed { index, tag -> checkTag(tag, "tag ${imported + index}") }
    }

    private fun checkTag(
        tag: TagType,
        where: String,
    ) {
        if (checkTypeIndex(tag.typeIndex, where).results.isNotEmpty()) {
            fail(ValidationError.InvalidTagType, where, "invalid exception type: non-empty tag result type")
        }
    }

    private fun checkFunctions() {
        if (module.functions.size != module.code.size) {
            fail(
                ValidationError.InvalidStructure,
                "module",
                "${module.functions.size} functions are declared, but ${module.code.size} have a body",
            )
        }
        module.functions.forEachIndexed { index, typeIndex ->
            checkTypeIndex(typeIndex, "function ${definedFunction(index)}")
        }
    }

    /** The index in the function index space of the [index]-th function the module defines. */
    private fun definedFunction(index: Int): Int = module.functionSpace.size - module.functions.size + index

    private fun checkLimits(
        limits: Limits,
        where: String,
    ) {
        val max = limits.max
        if (max != null && limits.min > max) {
            fail(
                ValidationError.InvalidLimits,
                where,
                "size minimum ${limits.min} must not be greater than maximum $max",
            )
        }
    }

    private fun checkTable(
        table: TableType,
        where: String,
    ) {
        requireReferenceType(table.elementType, where)
        checkLimits(table.limits, where)
    }

    private fun checkMemory(
        memory: MemoryType,
        where: String,
    ) {
        val limits = memory.limits
        if (limits.min > MAX_MEMORY_PAGES || (limits.max ?: 0u) > MAX_MEMORY_PAGES) {
            fail(ValidationError.MemoryTooLarge, where, "memory size must be at most $MAX_MEMORY_PAGES pages (4 GiB)")
        }
        checkLimits(limits, where)
    }

    private fun requireReferenceType(
        type: ValueType,
        where: String,
    ) {
        if (!type.isReference) fail(ValidationError.InvalidStructure, where, "${type.text} is not a reference type")
    }

    /**
     * A constant expression is one constant instruction of type [expected]. It may read an
     * imported immutable global and nothing else: the module's own globals are not initialized
     * yet when it runs.
     */
    private fun checkConstExpression(
        expression: ConstExpression,
        expected: ValueType,
        where: String,
    ) {
        val produced =
            expression.instructions.map { instruction ->
                when (instruction) {
                    is Instruction.I32Const -> ValueType.I32
                    is Instruction.I64Const -> ValueType.I64
                    is Instruction.F32Const -> ValueType.F32
                    is Instruction.F64Const -> ValueType.F64
                    is Instruction.V128Const -> ValueType.V128
                    is Instruction.RefNull -> instruction.type.also { requireReferenceType(it, where) }
                    is Instruction.RefFunc -> {
                        module.functionSpace.at(instruction.function)
                            ?: fail(ValidationError.UnknownFunction, where, "unknown function ${instruction.function}")
                        ValueType.FuncRef
                    }
                    is Instruction.GlobalGet -> {
                        val global =
                            module.importedGlobals.at(instruction.global)
                                ?: fail(
                                    ValidationError.UnknownGlobal,
                                    where,
                                    "unknown global ${instruction.global}: only imported globals are visible here",
                                )
                        if (global.mutable) {
                            fail(
                                ValidationError.ConstantExpressionRequired,
                                where,
                                "constant expression required: global ${instruction.global} is mutable",
                            )
                        }
                        global.valueType
                    }
                    else -> fail(ValidationError.ConstantExpressionRequired, where, "constant expression required")
                }
            }
        if (produced != listOf(expected)) {
            val found = produced.joinToString(" ") { it.text }
            fail(ValidationError.TypeMismatch, where, "type mismatch: expected [${expected.text}], found [$found]")
        }
    }

    private fun checkExports() {
        val names = HashSet<String>()
        module.exports.forEachIndexed { position, export ->
            val where = "export $position"
            val index = export.index
            when (export.kind) {
                ExternalKind.Function ->
                    module.functionSpace.at(index) ?: fail(
                        ValidationError.UnknownFunction,
                        where,
                        "unknown function $index",
                    )
                ExternalKind.Table ->
                    module.tableType(index) ?: fail(ValidationError.UnknownTable, where, "unknown table $index")
                ExternalKind.Memory ->
                    module.memoryType(index) ?: fail(ValidationError.UnknownMemory, where, "unknown memory $index")
                ExternalKind.Global ->
                    module.globalType(index) ?: fail(ValidationError.UnknownGlobal, where, "unknown global $index")
                ExternalKind.Tag ->
                    module.tagSpace.at(index) ?: fail(ValidationError.UnknownTag, where, "unknown tag $index")
            }
            // The name comes from the module, so it stays out of the message.
            if (!names.add(export.name)) fail(ValidationError.DuplicateExportName, where, "duplicate export name")
        }
    }

    private fun checkStart() {
        val start = module.start ?: return
        val type =
            module.functionType(start) ?: fail(
                ValidationError.UnknownFunction,
                "start function",
                "unknown function $start",
            )
        if (type.parameters.isNotEmpty() || type.results.isNotEmpty()) {
            fail(
                ValidationError.InvalidStartFunction,
                "start function",
                "function $start takes parameters or returns results",
            )
        }
    }

    private fun checkElements() {
        module.elements.forEachIndexed { index, segment ->
            val where = "element segment $index"
            requireReferenceType(segment.type, where)
            segment.init.forEach { checkConstExpression(it, segment.type, where) }
            val mode = segment.mode
            if (mode is ElementMode.Active) {
                val table =
                    module.tableType(mode.tableIndex)
                        ?: fail(ValidationError.UnknownTable, where, "unknown table ${mode.tableIndex}")
                if (table.elementType != segment.type) {
                    fail(
                        ValidationError.TypeMismatch,
                        where,
                        "type mismatch: ${segment.type.text} items for a table of ${table.elementType.text}",
                    )
                }
                checkConstExpression(mode.offset, ValueType.I32, where)
            }
        }
    }

    private fun checkData() {
        module.data.forEachIndexed { index, segment ->
            val where = "data segment $index"
            val mode = segment.mode
            if (mode is DataMode.Active) {
                module.memoryType(mode.memoryIndex)
                    ?: fail(ValidationError.UnknownMemory, where, "unknown memory ${mode.memoryIndex}")
                checkConstExpression(mode.offset, ValueType.I32, where)
            }
        }
    }

    private fun checkBodies() {
        val validator = FunctionValidator(module, declaredFunctions())
        module.code.forEachIndexed { index, body ->
            val function = definedFunction(index)
            // checkFunctions has made sure the type exists.
            val type = checkTypeIndex(module.functions[index], "function $function")
            validator.validate(function, type, body)
        }
    }

    /**
     * The functions `ref.func` may name inside a body: those the module mentions outside its
     * function bodies and its start function. An engine can then tell, before running anything,
     * which functions may ever be referenced.
     */
    private fun declaredFunctions(): Set<UInt> {
        val declared = HashSet<UInt>()

        fun collect(expression: ConstExpression) {
            expression.instructions.forEach { if (it is Instruction.RefFunc) declared += it.function }
        }
        module.globals.forEach { collect(it.init) }
        module.elements.forEach { segment ->
            segment.init.forEach(::collect)
            (segment.mode as? ElementMode.Active)?.let { collect(it.offset) }
        }
        module.data.forEach { segment -> (segment.mode as? DataMode.Active)?.let { collect(it.offset) } }
        module.exports.forEach { if (it.kind == ExternalKind.Function) declared += it.index }
        return declared
    }
}
