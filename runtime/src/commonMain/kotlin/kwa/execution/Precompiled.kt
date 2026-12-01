package kwa.execution

import kwa.module.Module

/**
 * Native code for some of the functions of a [module], made ahead of time and loaded from an
 * artifact by [kwa.execution.aot.loadArtifact]. Pass it to [instantiate] together with [module]:
 * the functions in [compiledFunctions] then run as native code, and every other function of the
 * module runs in the interpreter as before.
 */
public abstract class PrecompiledCode internal constructor() {
    /** The module the code was compiled from, decoded and validated from the artifact. */
    public abstract val module: Module

    /** The indexes, in the function index space, of the functions that have native code. */
    public abstract val compiledFunctions: List<Int>

    /** The native entry point of each compiled function, bound to [instance]. */
    internal abstract fun bind(instance: ModuleInstance): Map<Int, NativeFunction>
}

/** A compiled function bound to its instance: takes and returns 64-bit slots, throws [Trap]. */
internal fun interface NativeFunction {
    fun call(arguments: LongArray): LongArray
}
