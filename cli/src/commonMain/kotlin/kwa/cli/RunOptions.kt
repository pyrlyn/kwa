package kwa.cli

import kwa.execution.StoreLimits

internal const val OPTION_GAS = "--gas"
internal const val OPTION_MAX_MEMORY = "--max-memory"
internal const val OPTION_MAX_TABLE_ELEMENTS = "--max-table-elements"
internal const val OPTION_DIR = "--dir"
internal const val OPTION_MEMDIR = "--memdir"
internal const val OPTION_ENV = "--env"
internal const val END_OF_OPTIONS = "--"

/** `HOST::GUEST` in `--dir` and `--memdir`, as in Wasmtime. */
private const val MAPPING_SEPARATOR = "::"
private const val ENV_SEPARATOR = '='

/** One `--dir` or `--memdir`: [host] is null for an empty in-memory directory. */
internal class DirectoryOption(
    val host: String?,
    val guest: String,
    val inMemory: Boolean,
)

/**
 * The parsed operands of `kwa run`: [limits] from `--gas`, `--max-memory` and
 * `--max-table-elements` (decision 0005), the WASI setup from `--dir`, `--memdir` and `--env`, then the module. [export] is null for a WASI command, which runs `_start` with
 * [arguments] after the program name; otherwise [arguments] are the numbers passed to [export].
 */
internal class RunOptions(
    val limits: StoreLimits,
    val directories: List<DirectoryOption>,
    val environment: List<String>,
    val file: String,
    val export: String?,
    val arguments: List<String>,
    /** `--allow-precompiled`: [file] is an artifact of `kwa compile` rather than a module. */
    val precompiled: Boolean = false,
)

/** A usage error in the operands of `kwa run`. */
internal class RunUsageException(
    message: String,
) : Exception(message)

internal fun parseRunOptions(operands: List<String>): RunOptions {
    val directories = ArrayList<DirectoryOption>()
    val environment = ArrayList<String>()
    var gas: Long? = null
    var maxMemory: Long? = null
    var maxTableElements: Long? = null
    var precompiled = false
    var index = 0
    fun value(option: String): String =
        operands.getOrNull(++index) ?: throw RunUsageException("$option needs a value")
    fun count(option: String, previous: Long?): Long {
        if (previous != null) throw RunUsageException("$option is given twice")
        val text = value(option)
        return text.toLongOrNull()?.takeIf { it >= 0 } ?: throw RunUsageException("$option takes a whole number, got ${quote(text)}")
    }
    while (index < operands.size && operands[index].startsWith("--") && operands[index] != END_OF_OPTIONS) {
        when (val option = operands[index]) {
            OPTION_GAS -> {
                gas = count(option, gas)
            }

            OPTION_MAX_MEMORY -> {
                maxMemory = count(option, maxMemory)
            }

            OPTION_MAX_TABLE_ELEMENTS -> {
                maxTableElements = count(option, maxTableElements)
            }

            FLAG_ALLOW_PRECOMPILED -> {
                if (precompiled) throw RunUsageException("$option is given twice")
                precompiled = true
            }

            OPTION_DIR -> {
                directories += directoryOption(value(option), inMemory = false)
            }

            OPTION_MEMDIR -> {
                directories += directoryOption(value(option), inMemory = true)
            }

            OPTION_ENV -> {
                val pair = value(option)
                if (pair.indexOf(ENV_SEPARATOR) <= 0) throw RunUsageException("$OPTION_ENV takes KEY=VALUE, got ${quote(pair)}")
                environment += pair
            }

            else -> {
                throw RunUsageException("unknown option $option")
            }
        }
        index++
    }
    val file = operands.getOrNull(index) ?: throw RunUsageException("no module to run")
    val rest = operands.drop(index + 1)
    if (precompiled && gas != null) {
        throw RunUsageException("$OPTION_GAS cannot be used with $FLAG_ALLOW_PRECOMPILED: native code does not meter gas")
    }
    val limits = StoreLimits(maxMemoryBytes = maxMemory, gas = gas, maxTableElements = maxTableElements)
    return when {
        rest.isEmpty() -> RunOptions(limits, directories, environment, file, null, emptyList(), precompiled)
        rest.first() == END_OF_OPTIONS -> RunOptions(limits, directories, environment, file, null, rest.drop(1), precompiled)
        else -> RunOptions(limits, directories, environment, file, rest.first(), rest.drop(1), precompiled)
    }
}

/** `HOST::GUEST`, or a single path used for both; for `--memdir`, `GUEST` alone is an empty directory. */
private fun directoryOption(
    text: String,
    inMemory: Boolean,
): DirectoryOption {
    val separator = text.indexOf(MAPPING_SEPARATOR)
    if (separator < 0) {
        if (text.isEmpty()) throw RunUsageException("an empty directory")
        return if (inMemory) DirectoryOption(null, text, true) else DirectoryOption(text, text, false)
    }
    val host = text.substring(0, separator)
    val guest = text.substring(separator + MAPPING_SEPARATOR.length)
    if (host.isEmpty() || guest.isEmpty()) throw RunUsageException("${quote(text)} is not HOST::GUEST")
    return DirectoryOption(host, guest, inMemory)
}
