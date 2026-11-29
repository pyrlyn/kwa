# Ideas

Not approved by the creator. Nothing here moves into `roadmap.md` or `plan/` without the
creator's word.

## Ship T01 as several pull requests

T01 is estimated at six weeks and covers the decoder, the validator, the internal IR, the
module and instance model and a first interpreter loop. One pull request of that size is hard to
review and stays unmerged for a long time. The README's Phase 0 exit criteria already describe a
smaller first slice: a Kotlin/Native CLI that loads a module, rejects malformed binaries and
prints its exports, with the project layout and CI. Proposed split, each slice its own subtask
and pull request, each opened after the previous one is merged:

1. `T01.1` — project layout, build, CI, binary decoder for the module structure, `inspect` CLI.
2. `T01.2` — validation against the official type system.
3. `T01.3` — internal IR, module and instance model, first interpreter loop.

## Add Chasm to the "existing runtimes" research

The README compares KWA with Wasmtime, Wasmer, WAMR, wasm3 and WasmEdge. It does not mention
[Chasm](https://github.com/CharlieTap/chasm), the closest existing project: a WebAssembly
runtime built on Kotlin Multiplatform that already runs on Kotlin/Native targets. Facts below
were read from the Chasm README and release notes on 2026-11-30:

- It describes itself as "a WebAssembly runtime built on Kotlin Multiplatform", with JVM,
  Android, iOS, Linux, macOS and Windows targets
  (<https://github.com/CharlieTap/chasm>).
- It is an interpreter; release 2.4.0 added experimental JIT (Android) and AOT (JVM and Android)
  modes (<https://github.com/CharlieTap/chasm/releases>).
- Its README lists tail calls, typed function references, WasmGC, multiple memories and
  exception handling as supported, and says it supports every instruction except memory64 and
  vector (SIMD) instructions.
- WASI preview 1 comes from an external host library; preview 2 and later are not supported.
- Latest release seen: 2.5.0.

The research should answer what KWA does that Chasm does not (for example SIMD, threads, a
native AOT path, WASI built in, the Kotlin/Native GC bridge), and whether Chasm is useful as a
second differential-test oracle next to Wasmtime.

## Engine-neutral host interface

Embedders that already call a Wasm engine through a small engine-neutral Kotlin interface
(values, memory, host functions, instance, runtime) could switch to KWA without code changes if
KWA ships an adapter for that interface. Worth deciding when the embedding API is designed
(Phase 3), not before.
