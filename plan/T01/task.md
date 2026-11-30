---
status: in progress
priority: P0
complexity: 5
readiness: 60%
agent: Claude Code / claude-fable-5-2
---

# T01. Wasm target in the Kotlin/Native compiler

The foundation every later task hangs on: binary decode, validation, an internal IR, the module
and instance model and a first interpreter loop. The full description is in the README's
[implementation task list](../../README.md#implementation-task-list).

Done means every subtask below is closed. The creator approved shipping T01 as several pull
requests, each opened after the previous one is merged:

- [T01.1](../T01.1/task.md) — project layout, build, CI, binary decoder for the module
  structure, `inspect` CLI (the README's Phase 0 exit criteria).
- [T01.2](../T01.2/task.md) — instruction decoding and validation against the official type system.
- [T01.3](../T01.3/task.md) — internal IR, module and instance model, first interpreter loop.

Check: all subtask folders hold a `done.md`, and `./gradlew check` passes on `main`.
