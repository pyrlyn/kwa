---
title: Remaining work
tags:
  - kwa
  - reference
---

# Remaining work

As of 2026-12-31, KWA decodes, validates and runs WebAssembly 2.0 without SIMD, compiles modules
ahead of time and passes the WASI preview 1 tests; Linux and macOS are complete hosts, and Windows
runs the library without host files. The last CI run on `main` passed on Linux and Windows; its
macOS job was cancelled because no hosted runner picked it up. There is no release. The root
[README](../README.md) stays the source of truth for tasks, and [plan/](../plan/README.md) holds
the task cards; this note only orders what is left.

## P1: blocks the main use case

- [ ] **Exception handling (T10).** Kotlin/Wasm output for `wasmWasi` always needs it. Done when
  `try_table`, `throw`, `throw_ref` and `exnref` run, tags can be imported and exported, the
  proposal's tests pass and the legacy encoding is decided. The tag section is done. Source:
  [#13](https://github.com/pyrlyn/kwa/issues/13), [T10.1](../plan/T10.1/task.md).

## P2: planned scope

- [ ] **WasmGC and typed references (T06, T07, T08).** Done when Kotlin/Wasm modules validate and
  run. Source: [#14](https://github.com/pyrlyn/kwa/issues/14).
- [ ] **Windows host (T26).** Clocks and randomness are done. Done when host files, standard streams
  and the CLI work there. Source: [#16](https://github.com/pyrlyn/kwa/issues/16),
  [T26](../plan/T26/task.md).
- [ ] **Text format, or a decision against it.** Source:
  [#17](https://github.com/pyrlyn/kwa/issues/17).
- [ ] **SIMD (T11).** Done when `simd/` leaves the skip list of the official tests and passes.
  Source: [`spec-skip.txt`](../testdata/spec-skip.txt), [[execution]].
- [ ] **Remaining resource limits (T16).** Done when tables can be capped, and native code can be
  metered or interrupted, or refuses such stores for a documented reason. Source: [[execution]],
  [[aot]].
- [ ] **Fuzzing and differential tests (T14).** Done when generated modules are compared with
  Wasmtime out of process, with a bounded run in CI. Source: README, "Testing strategy".
- [ ] **Open host paths step by step.** Another process that changes symbolic links during a call can
  redirect it. Done when paths are opened one component at a time without following links. Source:
  [[wasi]], "Limits".

## P3: later and polish

- [ ] **Memory growth (T02).** Done when `memory.grow` no longer copies the memory and a memory can
  pass 2 GiB. Source: [[execution]], [[RESEARCH]].
- [ ] **Multi-memory (T21) and tail calls.** Done when their official tests pass. Source:
  [[validation]], README.
- [ ] **Later phases.** Async host functions (T09), threads (T12), debug information (T13), JIT if
  measurements ask for it (T18), profiling (T19), Component Model and `wasi:http` (T20). Source:
  README, "Implementation task list"; [[wasi]].
- [ ] **Bring the plan files in line with the code.** Merged tasks T01, T10.1, T16.1, T25, T26.1
  and T26.2 have no `done.md`, and [roadmap.md](../roadmap.md) still lists finished ones such as
  T17. Done when cards, roadmap and the README status agree.
- [ ] **Choose a license.** An owner decision. Done when `LICENSE` exists and the README names it.

## In progress

No open pull requests. Dependency updates are listed in
[#29](https://github.com/pyrlyn/kwa/issues/29).
