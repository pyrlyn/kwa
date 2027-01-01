# T10.1. Done

Pull request: https://github.com/pyrlyn/kwa/pull/24

## What was done

- The decoder reads the tag section in its canonical position, after the memory section and before
  the globals, and requires the reserved attribute to be zero.
- The validator checks that the type index of a tag exists and names a function type without results.
- `docs/decoder.md` and `docs/validation.md` describe both.

## How it was checked

- Linux x86_64: 358 native tests, six of them new and failing without the change.
- The built CLI agreed with `wasm-tools` 1.263.0 on one valid and seven invalid modules.
- `scripts/spec.py`: 25 241 commands in 90 scripts, no failures. `scripts/wasi.py`: 72 of 72, no
  differences from Wasmtime 50.0.1.
- macOS arm64 was compiled, not run.

## Left open

- Tag imports and exports, `throw`, `try_table`, `throw_ref`, exception references and their
  execution ([issue #13](https://github.com/pyrlyn/kwa/issues/13)).
