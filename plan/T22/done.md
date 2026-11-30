# T22. Done

Pull request: see the branch `t22-runtime-research`.

## What was done

- `docs/RESEARCH.md`: the four runtimes on both axes, the recommendation (Wasmtime for servers,
  wasm3 for phones and embedded devices), KWA against both, the work KWA needs and the designs to
  borrow, and the sources.
- Local measurements on an M3 Max with Wasmtime 50.0.1 (Cranelift, `.cwasm`, Pulley) and the KWA
  interpreter of pull request #5. Wasmer, wasm3 and WasmEdge were not installed and were skipped.

## How it was checked

- Every guest returned the same checksum on every engine.
- `./gradlew check`, `scripts/smoke.sh` and `scripts/spec.py`: the pull request changes no code;
  the results are in its description.

## Left open

- Measure Wasmer, wasm3 and WasmEdge on the same guests once they may be installed, ideally with the
  benchmark framework of its own task.
- A task for a register-based, faster interpreter, if the creator approves it (see "What KWA needs").
