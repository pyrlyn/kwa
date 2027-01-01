# T14.1. Done

Pull request: https://github.com/pyrlyn/kwa/pull/50

## What was done

- `scripts/fuzz.py` compares KWA with Wasmtime on generated modules, and `kwa validate` with
  `wasm-tools validate` on damaged ones. `mise run fuzz` and CI run 300 modules with a fixed seed.
- `testdata/fuzz` keeps modules that once failed. Every run checks them first.

## How it was checked

- KWA as a JVM build of its common sources, against Wasmtime 52.0.0: 300 modules of the CI run and
  1319 modules of another seed without a difference.
- Mistakes put into `i64.sub`, `i32.shr_s` and `f64.min` on purpose make the CI run fail.
- The native executable was left to CI.

## Left open

- Memory and globals are not compared. Imports, reference parameters, SIMD and code compiled ahead of
  time are not covered.
