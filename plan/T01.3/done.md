# T01.3. Done

Pull request: https://github.com/pyrlyn/kwa/pull/5

## What was done

- `kwa.execution`: `Store`, `ModuleInstance`, `instantiate` (imports checked against their types,
  globals, tables, memories, active and declarative element segments, data segments, start
  function), host functions, `Value`, `Trap` with `TrapKind`, `LinkException`.
- A compiler from a function body to a flat `IntArray` with resolved branch targets and per-function
  stack bounds, and an interpreter loop with explicit value, label and call stacks. Every
  instruction of WebAssembly 2.0 except SIMD.
- `kwa run <file.wasm> <export> [argument...]` and `kwa script <file>` (the test runner's entry).
- `scripts/spec.py` executes the official tests' commands through `kwa script` and prints pass and
  fail counts per script.
- Docs: `docs/execution.md`, `docs/decisions/0003-interpreter.md`, `docs/usage.md`, the README
  status section.

## How it was checked

- `./gradlew check`: 177 unit tests pass on macOS arm64 (45 new: 12 numeric, 27 interpreter, 6 CLI).
- `scripts/smoke.sh` passes, with 8 new `kwa run` checks on `testdata/run.wasm`.
- `scripts/spec.py`: 0 failures. Execution: 25 241 commands (21 453 `assert_return`, 2 354
  `assert_trap`, 15 `assert_exhaustion`, 83 `assert_unlinkable`, 34 `assert_uninstantiable`, 155
  `action`, 21 `register`, 1 126 `module`) in 83 scripts; validation as before (1 477
  `assert_invalid`, 719 `assert_malformed`, 1 243 valid modules).
- The first spec run found one engine bug and two in the new script runner, all fixed with a unit
  test: `f32`/`f64` `trunc`, `ceil`, `floor` and `nearest` returned a signaling NaN unchanged
  instead of quieting it; the runner rejected values that `wasm-tools` writes signed (`-1`); and it
  required trap messages to match exactly where the tests add a detail (`uninitialized element 2`).

## Left open

- SIMD (`simd/`, 58 scripts) until T11; text-format `assert_malformed` (581 commands) needs a text
  parser.
- WASI (T05): `kwa run` provides no imports.
- Fuel and time limits (T16); memories over 32767 pages and growth without copying (T02).
- Linux x86_64 was built and tested only in CI.
