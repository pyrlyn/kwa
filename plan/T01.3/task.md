---
status: in progress
priority: P0
complexity: 5
readiness: 100%
agent: Grok Bot
---

# T01.3. Interpreter, module instances and execution tests

The last part of [T01](../T01/task.md). T01.2 decodes and validates a module; nothing runs it.
This task adds the first execution engine, so that KWA meets the Phase 1 exit criteria of the
README: the MVP plus the baseline post-MVP features executing, with linear memory, globals, tables,
direct and indirect calls and traps, and the official `test/core` passing for that subset.

Scope: the instruction set T01.2 validates (WebAssembly 2.0 without SIMD). An interpreter, not a
JIT. No WASI (T05), no fuel (T16).

Done means:

- `kwa.execution`: a store, module instances, instantiation (imports checked, globals, tables,
  memories, element and data segments, start function), host functions, typed values at the
  boundary, structured traps.
- An interpreter for every instruction the validator accepts, with an internal IR whose branch
  targets are resolved ahead of time.
- `kwa run <file.wasm> <export> [argument...]`.
- `scripts/spec.py` runs the executing commands of the official core tests (`assert_return`,
  `assert_trap`, `assert_exhaustion`, `assert_unlinkable`, `assert_uninstantiable`, `action`,
  `register`) and reports pass and fail counts per script.
- Docs: how execution works, the API, how to test it, the limits; a decision record.

Check: `./gradlew check`, `scripts/smoke.sh` and `scripts/spec.py` pass locally and in CI.

## Execution plan

1. Tests first for the numeric operators (`NumericsTest`): division and truncation traps, NaN
   payloads, rounding, unsigned conversions.
2. Store, extern instances, `Value`, `Trap`, `LinkException`; instantiation in the order of the
   specification.
3. Compiler from the instruction list to a flat `IntArray` with resolved branch targets and
   per-function stack bounds.
4. Interpreter loop with explicit value, label and call stacks (`InterpreterTest`).
5. `kwa run` and `kwa script` with CLI tests; `testdata/run.wat` and smoke checks.
6. `scripts/spec.py`: write one `kwa script` file per `.wast` script from the converted JSON, run it,
   report per script.
7. Docs: `docs/execution.md`, `docs/decisions/0003-interpreter.md`, `docs/usage.md`, the README
   status section.
