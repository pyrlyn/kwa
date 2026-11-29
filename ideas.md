# Ideas

Not approved by the creator. Nothing here moves into `roadmap.md` or `plan/` without the
creator's word.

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
