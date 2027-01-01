---
title: "Ahead-of-time compilation"
tags:
  - kwa
  - reference
---

# Ahead-of-time compilation

KWA can compile a module ahead of time to native code and save the result as an artifact, a
`.cwasm` file. A later process loads the artifact and runs the compiled functions natively,
without interpreting them, as `wasmtime compile` and `wasmtime run --allow-precompiled` do.
Functions the compiler does not support stay in the [[execution|interpreter]]. The design is
recorded in [[0007-aot-compilation|decision 0007]].

## Quick start

```sh
kwa compile testdata/bench.wasm -o bench.cwasm          # needs clang, see Requirements
kwa run --allow-precompiled bench.cwasm fib 30
```

`kwa compile` prints how many functions became native code and why each of the others did not:

```text
run.cwasm: 3 of 4 functions compiled to native code
func 2: interpreter: more than one result
```

From Kotlin (package `kwa.execution.aot`):

```kotlin
val artifact: CompiledArtifact = compileArtifact(wasmBytes)        // decode, validate, lower, link
writeFile("module.cwasm", artifact.bytes)

val code: PrecompiledCode = loadArtifact(readFile("module.cwasm"))  // check the header, dlopen
val store = Store()
val instance = store.instantiate(code.module, imports, precompiled = code)
instance.invoke("fib", listOf(Value.I32(30)))
```

| API | Role |
| --- | --- |
| `compileArtifact(wasm, options)` | Decodes and validates the module, lowers the supported functions to LLVM IR, builds a shared library with clang, and returns a `CompiledArtifact` (`bytes`, `compiledFunctions`, `fallbacks` with a reason each, `llvmIr`). |
| `loadArtifact(bytes, options)` | Checks the header, decodes the embedded module, loads the library and returns a `PrecompiledCode` (`module`, `compiledFunctions`). |
| `Store.instantiate(module, imports, precompiled)` | Instantiates as usual; the covered functions get their native entry point. `module` must be `code.module`. |
| `readArtifactHeader(bytes)` | The header (format and engine version, target triple, module hash) without loading anything. |
| `AotOptions(compiler, scratchDirectory, stackBudgetBytes)` | The toolchain and files; every field has a default. |
| `AotException` | An artifact is refused or the toolchain failed; `error` is an `AotError`. |

## How it works

KWA is compiled by Kotlin/Native, which cannot generate and run machine code at run time. So the
compiler does what a C compiler would: it writes LLVM IR, lets clang turn it into a shared library,
and the runtime loads that library with `dlopen` and finds the functions with `dlsym`.

```text
kwa compile:  .wasm ─ decode ─ validate ─ LlvmEmitter ─ .ll ─ clang -O2 -shared ─ .so/.dylib ─┐
                                                                                             ├─ .cwasm
                                              header (versions, triple, SHA-256) + module ─┘
kwa run --allow-precompiled:  .cwasm ─ check header ─ decode module ─ dlopen ─ instantiate ─ call
```

The code is in `runtime/src/commonMain/kotlin/kwa/execution/aot/` (everything that does not touch
the operating system) and `runtime/src/posixMain/kotlin/kwa/execution/aot/` (clang, files,
`dlopen` and the calls into native code):

| File | What it holds |
| --- | --- |
| `AotAbi.kt` | The ABI between emitted code and runtime: context slots, trap codes, symbol names, `AOT_ABI_VERSION`, `ENGINE_VERSION`. |
| `LlvmEmitter.kt` | Which functions are supported (`unsupportedReason`) and the lowering of the structured instruction list of a validated function to LLVM IR. |
| `Artifact.kt` | The artifact format: encoding, decoding and the checks of the header. |
| `Sha256.kt` | SHA-256 for the module hash (no library dependency). |
| `Aot.kt` | The public API: `compileArtifact`, `loadArtifact`, `AotOptions`, `CompiledArtifact`. |
| `posixMain/.../AotNative.kt` | The native side of the API: running clang, loading and caching the library, binding entry points. |
| `posixMain/.../NativeBinding.kt` | One instance's context, the calls into native code and the callbacks out of it. |
| `posixMain/.../Posix.kt` | Scratch files, reading and writing files, running a program. |
| `execution/Precompiled.kt` | `PrecompiledCode`, what `instantiate` takes, and `NativeFunction`. |

### Lowering

The emitter reuses the decoder, the validator and the decoded `Instruction` lists; it does not go
through the interpreter's register code, which is shaped for dispatch, not for a compiler. Each
supported function becomes an LLVM function `@kwa_f<index>(ptr %ctx, <params>)` with at most one
result:

- Locals are `alloca`s; the Wasm operand stack exists only while compiling, as a stack of SSA
  values. A block or loop that carries values gets one `alloca` per value; LLVM's `mem2reg` turns
  all of these into registers and phi nodes.
- Every operator is lowered to the matching LLVM instruction or intrinsic (`llvm.ctlz`,
  `llvm.fshl`, `llvm.roundeven`, `llvm.fptosi.sat`, …); `min` and `max` are spelled out with
  compares and selects, since the x86-64 backend cannot select `llvm.minimum` in a `strictfp`
  function. Division and remainder
  check for zero and overflow; the trapping truncations check the range first; shifts mask the
  amount; float constants are written as hexadecimal bit patterns, so NaN payloads survive.
- Float arithmetic (`add`, `sub`, `mul`, `div`, `sqrt`, `promote`, `demote`) uses LLVM's constrained
  intrinsics with strict exception semantics, and every function is `strictfp`. Plain LLVM IR lets
  the optimizer fold `x - 0.0`, `x * 1.0`, `x / -1.0` or `demote(promote(x))` to `x` (or `-x`),
  which returns a signalling NaN unchanged where Wasm requires a quiet one; the official
  `float_exprs.wast` caught this (26 failures before the change).
- Memory 0 is addressed as base + 33-bit effective address, checked against the byte size kept in
  the context. `memory.size`, `memory.grow`, `memory.fill` and `memory.copy` are supported;
  `memory.grow` calls back into the runtime, which grows the memory under the store's limits and
  updates the context.
- Globals are 64-bit slots the context points to.
- A direct call to another compiled function is a native call; a call to an import, to a function
  that stays in the interpreter, and every `call_indirect` go through a callback into the runtime,
  which applies the interpreter's own checks (undefined element, uninitialized element, type
  mismatch). All calls are `notail`, so LLVM keeps every Wasm frame on the native stack and the
  stack check below sees deep recursion.
- Every function starts with a stack check: `llvm.frameaddress` against a limit in the context. The
  outermost entry into native code sets the limit to its own frame minus a budget (4 MiB by
  default, `AotOptions.stackBudgetBytes`); going past it traps with `call stack exhausted`.
- Type-based alias tags keep context, memory and globals apart, and trap branches are marked cold.

The library exports `kwa_abi_version` and one entry point per compiled function,
`kwa_entry_<index>(ptr ctx, ptr args, ptr results)`, which takes and returns 64-bit slots like the
interpreter's.

### Traps and crossings

Native code never unwinds. A trap stores its code (the `TrapKind` ordinal plus one) into the
context and returns; every caller checks the slot after a call and returns too, so the trap reaches
the entry point, where the runtime throws the matching `Trap`. A failure inside a callback (a host
function's `Trap`, an exception) is held by the runtime, the context gets a "foreign" code, and the
held failure is rethrown once native code has returned. Kotlin exceptions are never thrown through
C frames.

On every crossing between native code and the runtime the binding keeps both views in step: global
slots are copied in and out (the interpreter's globals and the native slots are the same values),
and the memory is pinned and re-pinned when `memory.grow` replaces its array. Calls from the
interpreter to a compiled function, and from compiled code to interpreted functions, work both
ways; host functions that re-enter the engine count towards the usual nesting limit, but calls made by
native code through its callbacks do not (recursion through `call_indirect` would otherwise stop
after 100 levels; `call_indirect.wast` caught this). Those are bounded by the stack check instead,
whose limit is kept in the store, so recursion that alternates between instances hits the same
budget.

### The artifact

| Field | Content |
| --- | --- |
| Magic | `\0kwaaot\1` |
| Format version | u32, `AOT_ABI_VERSION` (1) |
| Engine version | string, `ENGINE_VERSION` (`kwa-0.1.0`) |
| Target triple | string: `arm64-apple-macosx11.0.0` or `x86_64-unknown-linux-gnu` |
| Module hash | 32 bytes: SHA-256 of the embedded module |
| Compiled functions | u32 count, then u32 function indexes |
| Module | u32 length, then the `.wasm` bytes |
| Library | u32 length, then the shared library |

Integers are little-endian; a string is a u32 length and UTF-8 bytes. `loadArtifact` refuses an
artifact (with `AotException`) whose magic is wrong or that is truncated or has trailing bytes
(`Malformed`), whose format version (`FormatVersionMismatch`), engine version
(`EngineVersionMismatch`) or triple (`TargetMismatch`) differs from this engine's, or whose module
does not hash to the header's value (`ModuleHashMismatch`). The library's own `kwa_abi_version` is
checked again after loading (`FormatVersionMismatch`); a library that does not load or lacks an
entry point gives `Load`. The embedded module is decoded and validated again on load,
so a refused artifact never reaches native code; the artifact is still trusted code, as a `.cwasm`
is for Wasmtime: load only artifacts you built.

### Scratch files

`compileArtifact` hands clang the IR as a file and reads the library back from one. Both, and
clang's log, live in a directory made with `mkdtemp` under `AotOptions.scratchDirectory`, else
`TMPDIR`, else `/tmp`: only the calling user can enter it, so another user of a shared `/tmp`
cannot plant or swap those files. The directory and its files are deleted when the call returns.

### Loading

`dlopen` needs a file, so the library is written to a scratch file in `TMPDIR` (or `/tmp`), opened
with `RTLD_NOW | RTLD_LOCAL` and deleted at once; the mapping stays. On macOS the first `dlopen`
of library *content* the system has not seen before costs about 100 ms for the code-signature
check; later loads of the same artifact, from any path, cost under a millisecond, so `kwa run
--allow-precompiled` starts in about 4 ms, like the interpreter and Wasmtime. An earlier draft kept
the libraries in a content-addressed cache directory to avoid that check; measured, it saved
nothing (the system caches the check by content) and cost about 6 ms of hashing, so it was dropped.

## Requirements

- macOS on Apple Silicon or Linux x86_64 (the two targets KWA builds for).
- clang for `kwa compile` and `compileArtifact` only; loading and running an artifact needs no
  toolchain. The compiler is `AotOptions.compiler`, else the `KWA_CC` variable, else `clang` on the
  `PATH`: Apple's clang from the Xcode command-line tools on macOS, the distribution's clang on Linux
  (the CI runners have one preinstalled). On Linux the library is linked with `-nostdlib`; its only
  imports are `memmove` and `memset`, resolved against the C library already in the process.
- On macOS, a version manager's clang shim adds about 150 ms per compile; `KWA_CC=/usr/bin/clang`
  avoids it.

## Turning it on and off

- On: compile with `kwa compile` (or `compileArtifact`), then run with
  `kwa run --allow-precompiled <file.cwasm>` (or pass `precompiled` to `instantiate`).
  `--max-memory` and `--max-table-elements` apply to native code as well, and so do WASI commands and the WASI options
  ([[wasi]]): the WASI imports are host functions that native code reaches through its
  call callback, and `proc_exit` crosses native frames like a trap.
- Off: run the `.wasm` file as before. Nothing changes for code that does not pass `precompiled`;
  the interpreter is the default and always present.
- Per function: unsupported functions fall back to the interpreter automatically (see below).
- Gas: native code does not meter, so a store with `StoreLimits(gas = …)` refuses `precompiled`
  (`IllegalArgumentException`) and `kwa run --allow-precompiled --gas` is a usage error.

## What is compiled and what falls back

Compiled: everything a function of numeric types can contain except the instructions below:
`i32`/`i64`/`f32`/`f64` arithmetic, comparisons, conversions (trapping and saturating), sign
extension, reinterpretation; `block`, `loop`, `if`, `br`, `br_if`, `br_table`, `return`,
`unreachable`, `select`, multi-value blocks; locals and globals; `call` and `call_indirect`; every
load and store of memory 0, `memory.size`, `memory.grow`, `memory.fill`, `memory.copy`.

A function stays in the interpreter, with the reason `kwa compile` prints, when it has:

| Reason | Example |
| --- | --- |
| `a parameter, result or local of type funcref/externref/v128` | functions that pass references or vectors |
| `more locals than a frame holds` | parameters plus declared locals above `MAX_STACK_SLOTS`; calling it traps with `call stack exhausted` |
| `more than one result` | `(result i32 i64)`; multi-value *blocks* are compiled |
| `reference instructions` | `ref.null`, `ref.is_null`, `ref.func` |
| `table instructions` | `table.get`, `table.set`, `table.size`, `table.grow`, `table.fill`, `table.copy`, `table.init`, `elem.drop` |
| `exception instructions` | `try_table`, `throw`, `throw_ref` |
| `tail calls` | `return_call`, `return_call_indirect` |
| `passive data segments` | `memory.init`, `data.drop` |
| `vector instructions` | every `v128` instruction |
| `select of type …`, `a block of type …`, `a call or block with a value of type …` | references or vectors on the operand stack |

Such a function is still called directly from native code (through the call callback) and can call
native code itself; only its own body is interpreted. An exception thrown there passes through native
frames like a host failure does: the runtime holds it, the native code returns, and the call that
entered native code throws it again, so an interpreted caller can catch it.

## Tests

- `runtime/src/posixTest/kotlin/kwa/execution/aot/AotTest.kt` compiles `testdata/aot.wat` (every
  supported construct, a host import, a fallback in each direction) with the local clang and checks
  that native code and the interpreter agree on every export, memory included, after a
  compile → save → load → run round trip; every trap kind; a host trap and an exception (`testdata/exceptions.wat`) crossing native frames;
  stack exhaustion; the memory cap (a sub-page memory included) and the refusal of gas; the fallback
  list; the header fields and the rejection of every mismatch (magic, format, engine, triple, hash,
  module bytes, truncation, trailing bytes, another module); a missing compiler; re-entrant calls;
  recursion through `call_indirect` and across instances; quiet NaNs; and that the emitted IR
  compiles for every target, not only the host (`clang -c` for the other triple).
- `runtime/src/commonTest/kotlin/kwa/execution/aot/`: SHA-256 against the standard vectors,
  artifact encoding and decoding, and the emitter's fallback reasons and output.
- `cli/src/commonTest/kotlin/kwa/cli/CompileTest.kt`: `kwa compile` and `run --allow-precompiled`.
- `scripts/smoke.sh` compiles `testdata/run.wasm` and runs it natively: results, multi-value
  fallback, traps, the memory cap, stack exhaustion, a module passed as an artifact, and gas; and
  `testdata/exceptions.wasm`: an exception caught and not caught across native code.
- The official core tests run with every module compiled ahead of time:
  `scripts/spec.py <kwa> --aot` (`kwa script --aot`, which compiles each module, saves and reloads
  the artifact, and instantiates from it). It is slower than the interpreted run because clang runs
  once per module (about 1 300 modules).

```sh
./gradlew check                                   # unit tests, AOT tests included (need clang)
scripts/smoke.sh cli/build/bin/macosArm64/releaseExecutable/kwa.kexe
scripts/spec.py cli/build/bin/macosArm64/releaseExecutable/kwa.kexe          # interpreter
scripts/spec.py cli/build/bin/macosArm64/releaseExecutable/kwa.kexe --aot    # native code
```

## Speed

Measured on an Apple M3 Max on 2026-12-01 with [hyperfine](https://github.com/sharkdp/hyperfine)
(`-N -w 2`, 10 runs; 5 for the counting loop and `fib(35)`, 3 for `fib(40)`): wall time of the whole
process, mean ± σ, start-up and loading included. "Stack code" is the interpreter of T01.3 (commit
`eaa921c`), "register code" today's interpreter (T23 and T24, `main` at `377db23`), "AOT" this
task's `kwa run --allow-precompiled`, and Wasmtime is 50.0.1 with Cranelift, `wasmtime compile` and
`wasmtime run --allow-precompiled`. Compile time is not included for either AOT.

| Workload | Stack code | Register code | KWA AOT | Wasmtime AOT |
| --- | --- | --- | --- | --- |
| `fib(30)`, i32 (`testdata/bench.wasm`) | 207 ± 4 ms | 94 ± 4 ms | 7 ± 0 ms | 8 ± 0 ms |
| `fib(40)`, i32 (`testdata/bench.wasm`) | 24 956 ± 88 ms | 10 982 ± 95 ms | 367 ± 14 ms | 406 ± 10 ms |
| `fib(35)`, i64 (the research fib module) | 2 324 ± 53 ms | 1 042 ± 9 ms | 37 ± 1 ms | 41 ± 0 ms |
| Counting loop, 10^8 iterations (`testdata/bench.wasm`) | 4 345 ± 17 ms | 603 ± 7 ms | 5 ± 0 ms | 31 ± 2 ms |
| BLAKE3, 1000 × 1 KiB (Zig module) | 315 ± 14 ms | 102 ± 0 ms | 9 ± 0 ms | 5 ± 0 ms |
| JSON, 1000 parses (Zig module) | 683 ± 11 ms | 234 ± 7 ms | 37 ± 0 ms | 9 ± 0 ms |
| Start-up, `fib(1)` | — | 4.2 ± 0.1 ms | 4.2 ± 0.4 ms | 4.4 ± 0.1 ms |

- Calls (`fib`) run 30× faster than the register code and slightly faster than Wasmtime: direct
  native calls with LLVM's register allocation.
- The counting loop is gone: LLVM turns the sum into a closed form, so it measures start-up. Wasmtime
  keeps the loop.
- BLAKE3 and JSON are 1.8× and 4× behind Wasmtime. Both modules use `call_indirect` (every one is a
  callback into Kotlin here, inlined table checks in Cranelift) and much memory traffic, whose bounds
  checks Wasmtime removes with guard pages. These are the next steps (see decision 0007).
- `kwa compile` itself takes about 50 ms for `bench.wasm` and 0.7 s for the 60 KB Zig module (clang
  at `-O2`).

To repeat (the Zig and fib modules are the guests of the runtime research, T22, not in the
repository):

```sh
kwa=cli/build/bin/macosArm64/releaseExecutable/kwa.kexe
$kwa compile testdata/bench.wasm -o bench.cwasm
wasmtime compile testdata/bench.wasm -o bench.wt.cwasm
hyperfine -N -w 2 -r 10 \
  "$kwa run testdata/bench.wasm fib 30" \
  "$kwa run --allow-precompiled bench.cwasm fib 30" \
  "wasmtime run --allow-precompiled --invoke fib bench.wt.cwasm 30"
```

## Limitations

- Needs clang at compile time; there is no built-in code generator (decision 0007).
- Two targets: `arm64-apple-macosx11.0.0` and `x86_64-unknown-linux-gnu`. An artifact runs only on
  the target and engine version that built it.
- No gas metering in native code; no interruption of native code other than a trap. Checks at every
  loop header would be needed in the generated code. Until then `instantiate` refuses an artifact in
  a store with `gas` or `interruptible`, and `kwa run` refuses `--gas` with `--allow-precompiled`,
  so a limit is never silently ignored. A store without them can run native code that loops
  forever: use the interpreter for a guest that must be stoppable
  ([[execution#Limits for guests|limits for guests]]).
- Tables, references, `memory.init`/`data.drop` and functions with several results fall back to
  the interpreter. `call_indirect` always goes through the runtime (a callback per call).
- Memory 0 only (KWA has no multi-memory yet, task T21).
- The stack budget is per outermost native call of a store (shared by all its instances): 4 MiB by
  default; the thread must have that much stack left. Direct calls between compiled functions cost
  only their native frames, but every call through a callback (`call_indirect`, imports,
  interpreted functions) also puts Kotlin frames on the stack, about 4 KiB per level in the debug
  test build, so such recursion reaches about a thousand levels, where the interpreter allows
  100 000. Raise `AotOptions.stackBudgetBytes` (on a thread with a big enough stack) for deeper
  recursion.
- A loaded library is never unloaded (`dlclose` is not called), so a process that loads very many
  different artifacts keeps them all mapped.
- An artifact is native code: loading one from an untrusted source is as unsafe as loading any
  shared library.
