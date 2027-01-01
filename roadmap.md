# Roadmap

Approved tasks that nobody has started. The full text of each one
(description, dependencies, estimate) is in the README's
[implementation task list](README.md#implementation-task-list); this file is only the index of
what is still unclaimed. Remove a line when its task moves into [`plan/`](plan/README.md); work left
in a started task is listed under [Started, with work left](#started-with-work-left).

Critical path, in order:

- T06 — GC integration
- T07 — Object model
- T08 — Strings and arrays
- T09 — Coroutines and async
- T11 — SIMD
- T12 — Threads
- T13 — Debug info

Additional items:

- T18 — JIT compilation
- T19 — Performance profiling
- T20 — Component Model and WIT (then WASI 0.2 and `wasi:http`; the steps are in
  [docs/wasi.md](docs/wasi.md#preview-2-the-component-model-and-wasihttp))
- T21 — Reference types and multi-memory (`funcref` and `externref` work; multi-memory is open)

## Started, with work left

- T02 — Linear memory management: a memory over 32767 pages, and growth without copying
- T10 — Exceptions: [issue #13](https://github.com/pyrlyn/kwa/issues/13), after
  [T10.1](plan/T10.1/done.md)
- T14 — Test suite and CI: fuzzing and generated modules compared with Wasmtime,
  [issue #43](https://github.com/pyrlyn/kwa/issues/43)
- T16 — Traps, fuel, resource limits: tables and native code,
  [issue #42](https://github.com/pyrlyn/kwa/issues/42), after [T16.1](plan/T16.1/done.md)

T03, T04 and T15 are finished: [T01.3](plan/T01.3/done.md) delivered them.
