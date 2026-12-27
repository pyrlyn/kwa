package kwa.execution.aot

import kwa.execution.PrecompiledCode

public actual fun hostTargetTriple(): String = unsupportedAot()

public actual fun compileArtifact(
    wasm: ByteArray,
    options: AotOptions,
): CompiledArtifact = unsupportedAot()

public actual fun loadArtifact(
    artifact: ByteArray,
    options: AotOptions,
): PrecompiledCode = unsupportedAot()

private fun unsupportedAot(): Nothing =
    throw AotException(AotError.TargetMismatch, "AOT is not supported on Windows; use the interpreter")
