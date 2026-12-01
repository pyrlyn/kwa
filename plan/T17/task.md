---
status: in progress
priority: P1
complexity: 5
readiness: 100%
agent: Grok Bot
---

# T17. AOT compilation

See the [implementation task list](../../README.md#implementation-task-list): lower validated
modules to native code, with a cacheable object format and a fallback to the interpreter for
unsupported instructions. Based on `main` after T23 (register code, #7) and T24 (gas and memory
cap, #8).

Done means:

- `kwa compile <file.wasm> [-o <file.cwasm>]` writes an artifact with native code;
  `kwa run --allow-precompiled <file.cwasm>` loads and runs it without interpreting the compiled
  functions, as `wasmtime compile` / `--allow-precompiled` do.
- The artifact header holds the module hash, the engine version and the target triple; a mismatch
  of any of them refuses the artifact.
- Native code for `i32`/`i64`/`f32`/`f64` arithmetic, control flow, calls, locals and globals,
  memory loads and stores, and traps; unsupported functions fall back to the interpreter, listed by
  `kwa compile` and in the docs.
- Integration into `Store`/`instantiate` (`precompiled`), the CLI and `scripts/spec.py --aot`.
- The interpreter's official core tests stay at 0 failures; the same tests also run with AOT.
- Tests: compile → save → load → run equivalence, header mismatches, traps.
- Speed: `fib(30)`, `fib(40)`, BLAKE3, JSON and the counting loop against the stack interpreter,
  the register code and Wasmtime's AOT.
- Docs: `docs/aot.md`, `docs/execution.md`, `docs/usage.md`, decision 0006, `toolchain.md`.

Constraints: only toolchains already on the machines (clang), no new dependencies.

Check: `./gradlew check`, `scripts/smoke.sh`, `scripts/spec.py` and `scripts/spec.py --aot` pass
locally and in CI.

## Execution plan

1. Decision: LLVM IR text compiled by clang into a shared library inside the artifact, loaded with
   `dlopen` (decision 0006).
2. ABI (`AotAbi.kt`), artifact format and SHA-256 (`Artifact.kt`, `Sha256.kt`).
3. LLVM emitter for the supported subset, with the fallback reasons.
4. Native side: clang, scratch files, `dlopen`, the binding with callbacks and trap handling.
5. `PrecompiledCode` in `instantiate`; calls between native and interpreted code both ways.
6. CLI `compile`, `run --allow-precompiled`, `script --aot`; `spec.py --aot`.
7. Tests (unit, AOT, CLI, smoke), the official tests in both modes; fix what they find.
8. Benchmarks with hyperfine; docs; pull request with CI on macOS and Linux.
