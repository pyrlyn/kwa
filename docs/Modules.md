---
title: Modules
tags:
  - kwa
  - module
---

# Modules

The Gradle build ([settings.gradle.kts](../settings.gradle.kts)) has two modules: `runtime`, the
library, and `cli`, the `kwa` executable. Both are built for `macosArm64` and `linuxX64` with
warnings treated as errors ([build.gradle.kts](../build.gradle.kts)). How the pieces fit together
is in [[Architecture]].

## runtime

[runtime/](../runtime) is the library embedders depend on. It has no dependencies and is compiled
with `explicitApi()`, so its public surface is declared on purpose. Its packages:

### kwa.module

[runtime/src/commonMain/kotlin/kwa/module/](../runtime/src/commonMain/kotlin/kwa/module)

The decoded module model. `Module` holds the content of every section and the index spaces
(`functionSpace`, `tableSpace`, `memorySpace`, `globalSpace`, `tagSpace`). `Types.kt` has `ValueType`,
`FunctionType`, `Limits`, `TableType`, `MemoryType` and `GlobalType`; `Instruction.kt` the
instruction model and `ConstExpression`; `Operators.kt` the numeric, load and store operators.
Depends on nothing.

### kwa.binary

[runtime/src/commonMain/kotlin/kwa/binary/](../runtime/src/commonMain/kotlin/kwa/binary)

The binary decoder. Entry point: `decodeModule(bytes: ByteArray): Module` in `ModuleDecoder.kt`.
Malformed input throws `ModuleDecodeException` with a `DecodeError`. `ByteReader.kt` and
`InstructionDecoder.kt` are internal. Depends on `kwa.module`. Documented in [[decoder]].

### kwa.validation

[runtime/src/commonMain/kotlin/kwa/validation/](../runtime/src/commonMain/kotlin/kwa/validation)

The validator. Entry point: `validateModule(module: Module)` in `ModuleValidator.kt`; function
bodies are checked by the internal `FunctionValidator`. An invalid module throws
`ModuleValidationException` with a `ValidationError`. Depends on `kwa.module`. Documented in
[[validation]].

### kwa.execution

[runtime/src/commonMain/kotlin/kwa/execution/](../runtime/src/commonMain/kotlin/kwa/execution)

The store, instantiation and the interpreter.

| File | Holds |
| --- | --- |
| `Store.kt` | `Store`, `StoreLimits`, the externs `FunctionInstance`, `TableInstance`, `MemoryInstance`, `GlobalInstance`, and the size constants. |
| `Instance.kt` | `Store.instantiate`, `ImportResolver`, `ModuleInstance`. |
| `Values.kt` | `Value`, `Trap`, `TrapKind`, `HostExit`, `LinkException`. |
| `Exceptions.kt` | `TagInstance`, `ExceptionInstance`, `GuestException`, and the list behind `exnref` values. |
| `Compiler.kt` | Translation of a function's stack code into register code (internal). |
| `Opcodes.kt` | The register instruction set and `disassemble` (internal). |
| `Interpreter.kt` | The interpreter loop (internal). |
| `Numerics.kt` | The numeric operators (internal). |
| `Precompiled.kt` | `PrecompiledCode`, what `instantiate` takes for native code. |

Depends on `kwa.module`. Documented in [[execution]].

### kwa.execution.aot

[runtime/src/commonMain/kotlin/kwa/execution/aot/](../runtime/src/commonMain/kotlin/kwa/execution/aot)
and
[runtime/src/posixMain/kotlin/kwa/execution/aot/](../runtime/src/posixMain/kotlin/kwa/execution/aot)

Ahead-of-time compilation. Entry points in `Aot.kt`: `compileArtifact(wasm, options)`,
`loadArtifact(artifact, options)`, `hostTargetTriple()` and `readArtifactHeader(artifact)`, with
`AotOptions`, `CompiledArtifact`, `ArtifactHeader` and `AotException`. The first three are
`expect` functions backed by POSIX in `posixMain`; on Windows they report that AOT is unsupported.
The file-by-file table is in [[aot#How it works|aot.md]]. Depends on `kwa.module`, `kwa.binary`, `kwa.validation`,
`kwa.execution` and, at compile time only, an external clang.

### kwa.wasi

[runtime/src/commonMain/kotlin/kwa/wasi/](../runtime/src/commonMain/kotlin/kwa/wasi),
[runtime/src/posixMain/kotlin/kwa/wasi/](../runtime/src/posixMain/kotlin/kwa/wasi) and the
per-platform `HostStat.kt` in `macosMain` and `linuxMain`

WASI preview 1. Entry points: `Wasi(WasiConfig(...))`, then `imports(store, fallback)`, `start`,
`initialize` or `bind`. The guest's world is built from interfaces: `WasiClock`, `WasiRandom`,
`WasiInput`, `WasiOutput`, `WasiFileSystem`.

| Where | Implementations |
| --- | --- |
| `commonMain` | `ManualClock`, `SeededRandom`, `CapturedOutput`, `MemoryFileSystem` |
| `posixMain` | `HostClock`, `HostRandom`, `HostStdin`, `HostOutput`, `HostFileSystem` |
| `mingwX64Main` | Windows SDK-backed `HostClock` and `HostRandom`; the host filesystem and streams are not yet available |

`WasiCalls.kt` holds the calls, `GuestMemory.kt` the bounds-checked access to guest memory,
`Paths.kt` the path resolution of the sandbox, `WindowsNames.kt` the check of one path component for
a future Windows file system, `Descriptors.kt` the descriptor kinds and `Abi.kt`
the ABI enums (`Errno`, `FileType`, `ClockId`, rights). Depends on `kwa.execution` and
`kwa.module`. Documented in [[wasi]].

## cli

[cli/](../cli) builds the `kwa` executable (`baseName = "kwa"`, entry point `kwa.cli.main`) and
depends on `runtime`. Everything is in the package `kwa.cli`.

| File | Holds |
| --- | --- |
| `commonMain/.../Cli.kt` | `runCli`, the usage text, `inspect` and `validate`, the `CliIo` interface. |
| `commonMain/.../Run.kt`, `RunOptions.kt` | `kwa run` and the parsing of its options. |
| `commonMain/.../Wasi.kt` | `WasiHost` and the `WasiConfig` that `kwa run` gives a guest. |
| `commonMain/.../Compile.kt` | `kwa compile`. |
| `commonMain/.../Script.kt` | `kwa script`, the runner of the scripts `scripts/spec.py` writes. |
| `nativeMain/.../Main.kt` | `main`, and the POSIX implementations `PosixIo` and `PosixWasiHost`. |

The commands, options and exit statuses are documented in [[usage#Commands|usage.md]].

## Tests and scripts

- Unit tests sit next to each package in `commonTest`, the runtime's `posixTest` and
  `mingwX64Test`, or the CLI's `nativeTest`
  ([runtime/src/](../runtime/src), [cli/src/](../cli/src)).
- [scripts/](../scripts): `smoke.sh` (end-to-end check of a built executable), `spec.py` (the
  official core tests), `wasi.py` (the official WASI tests), `wasi-guests.sh` (guest fixtures
  compared with wasmtime) and `fuzz.py` (generated modules compared with wasmtime). They are run
  through the tasks in [mise.toml](../mise.toml).
- [testdata/](../testdata): committed `.wasm` fixtures with their `.wat` sources, the skip lists
  `spec-skip.txt` and `wasi-skip.txt`, the Rust guest under `testdata/wasi/guest`, and modules that
  once failed the fuzzer under `testdata/fuzz`.
- `third_party/spec`, `third_party/exception-handling` and `third_party/wasi-testsuite`: the official
  test suites as submodules.

How to run them is in [[usage#Tests|usage.md]].
