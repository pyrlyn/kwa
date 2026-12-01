# Roadmap

Approved tasks that are not in [`plan/`](plan/README.md) yet. The full text of each one
(description, dependencies, estimate) is in the README's
[implementation task list](README.md#implementation-task-list); this file is only the index of
what is still unclaimed. Remove a line when its task moves into `plan/`.

Critical path, in order:

- T02 — Linear memory management
- T03 — Stack and locals
- T04 — Direct and indirect calls
- T06 — GC integration
- T07 — Object model
- T08 — Strings and arrays
- T09 — Coroutines and async
- T10 — Exceptions
- T11 — SIMD
- T12 — Threads
- T13 — Debug info
- T14 — Test suite and CI

Additional items:

- T15 — Instantiation, linking, tables, globals
- T16 — Traps, fuel, resource limits
- T17 — AOT compilation
- T18 — JIT compilation
- T19 — Performance profiling
- T20 — Component Model and WIT (then WASI 0.2 and `wasi:http`; the steps are in
  [docs/wasi.md](docs/wasi.md#preview-2-the-component-model-and-wasihttp))
- T21 — Reference types and multi-memory
