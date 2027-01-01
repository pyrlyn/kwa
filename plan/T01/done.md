# T01. Done

Pull requests: https://github.com/pyrlyn/kwa/pull/3 (T01.1), https://github.com/pyrlyn/kwa/pull/4 (T01.2), https://github.com/pyrlyn/kwa/pull/5 (T01.3)

## What was done

- The three subtasks are merged and closed: [T01.1](../T01.1/done.md) the project skeleton, the
  decoder and `kwa inspect`; [T01.2](../T01.2/done.md) instruction decoding, the validator and the
  official core tests; [T01.3](../T01.3/done.md) the interpreter, module instances and the executing
  core tests.
- T01.3 also delivered T03 (stack and locals), T04 (direct and indirect calls) and T15
  (instantiation, linking, tables and globals) of the README's task list: `docs/execution.md`
  describes them, `InterpreterTest` and the official core tests cover them.

## How it was checked

- Each subtask's `done.md` has its own results.
- Task check "`./gradlew check` passes on `main`": the CI job `linuxX64` passed on `main` at 5895712;
  it runs the unit tests, the smoke test, the core tests and the WASI tests.

## Left open

- SIMD (T11), a memory over 32767 pages and growth without copying (T02).
