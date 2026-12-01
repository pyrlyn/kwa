# T17. Done

Pull request: https://github.com/pyrlyn/kwa/pull/10

## What was done

- `kwa compile <file.wasm> [-o <file.cwasm>] [--emit-llvm <file.ll>]` and
  `kwa run --allow-precompiled <file.cwasm>`, as `wasmtime compile` / `--allow-precompiled`;
  `kwa script --aot` and `scripts/spec.py --aot` run the official tests with every module compiled.
- `kwa.execution.aot`: an LLVM IR emitter over the validated instruction lists, clang builds a
  shared library, the artifact packs header (format/ABI version, engine version, target triple,
  SHA-256 of the module), module and library; `loadArtifact` refuses any mismatch, then `dlopen`s
  the library. `Store.instantiate(..., precompiled = code)` binds native entry points; calls work
  both ways between native and interpreted functions.
- Native code: `i32`/`i64`/`f32`/`f64` arithmetic, conversions, control flow (multi-value blocks
  included), calls and `call_indirect`, locals, globals, memory loads and stores, `memory.size`,
  `memory.grow`, `memory.fill`, `memory.copy`, traps, a stack check. Functions with references,
  table instructions, passive data segments or several results stay in the interpreter, with the
  reason printed by `kwa compile`.
- Integration with T24: `--max-memory` and `StoreLimits.maxMemoryBytes` apply to native code
  (sub-page memories included); a store with gas refuses native code.
- Bugs found and fixed, each with a test: LLVM folded `x - 0.0`, `x * 1.0`, `x / -1.0` and
  `demote(promote(x))` and returned signalling NaNs (constrained intrinsics, `strictfp`; found by
  `float_exprs.wast`); recursion through `call_indirect` stopped after 100 levels because native
  callbacks counted as host re-entry, and recursion alternating between two instances' native code
  was not bounded by one stack budget (store-wide stack limit; found by `call_indirect.wast`);
  `memory.size` of a sub-page memory said 0 pages; the x86-64 backend could not select
  `llvm.maximum` in a `strictfp` function (found by CI; `min`/`max` are now compares and selects,
  and a test compiles the IR for every target); LLVM's tail-call elimination turned infinite
  recursion into a loop that never hit the stack check (`notail`).
- Docs: `docs/aot.md`, `docs/execution.md`, `docs/usage.md`, decision 0007, `toolchain.md` (clang),
  CI runs the official tests with `--aot` too.
- WASI (T05) was merged in from `main`: `kwa run --allow-precompiled` runs WASI commands too
  (`_start` through native code, `proc_exit` across native frames), with a CLI test and two smoke
  checks. The decision record became 0007 because 0006 is WASI's.

## How it was checked

- `./gradlew check`: 291 runtime tests (16 in `AotTest`, plus `ArtifactTest`, `LlvmEmitterTest`,
  `Sha256Test`) and 45 CLI tests pass on macOS arm64, after the merge with WASI.
- `scripts/smoke.sh` passes, with 10 new AOT checks; `scripts/wasi.py` still passes 72 of 72.
- `scripts/spec.py`: 25 241 executing commands, 0 failures, interpreted and with `--aot`.
- Coverage: of the 4 547 functions in the 1 243 official test modules with code, 4 319 (95 %) are
  compiled to native code; the rest fall back (table instructions 103, several results 44, passive
  data segments 30, reference instructions 21, externref values 21, funcref values 9).
- Speed (M3 Max, hyperfine), register code → KWA AOT (Wasmtime AOT): `fib(30)` 94 → 7 ms (8),
  `fib(40)` 10 982 → 367 ms (406), `fib(35)` i64 1 042 → 37 ms (41), counting loop 603 → 5 ms (31),
  BLAKE3 102 → 9 ms (5), JSON 234 → 37 ms (9). See `docs/aot.md#speed`.

## Left open

- `call_indirect` through a callback, and explicit bounds checks: BLAKE3 and JSON are 1.8–4×
  behind Wasmtime. Inline table checks and guard pages are the next steps.
- Tables, references, passive data segments, functions with several results in native code.
- Gas metering in native code.
- Linux x86_64 was built and tested only in CI.
