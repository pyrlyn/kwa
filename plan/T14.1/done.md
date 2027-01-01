# T14.1. Done

Pull request: https://github.com/pyrlyn/kwa/pull/50

## What was done

- `scripts/fuzz.py` compares KWA with Wasmtime on generated modules, and `kwa validate` with
  `wasm-tools validate` on damaged ones. `mise run fuzz` and CI run 300 modules with a fixed seed.
- The first run with the native executable found a wrong result: `kwa run` printed 2^64 as
  `1.844674407370955E19`, which is the double below it, because Kotlin/Native writes some doubles with
  a digit too few. `kwa run` now prints a decimal that reads back as the same number.
- `testdata/fuzz` keeps modules that once failed. Every run checks them first.

## How it was checked

- KWA as a JVM build of its common sources, against Wasmtime 52.0.0: 300 modules of the CI run and
  1319 modules of another seed without a difference.
- Mistakes put into `i64.sub`, `i32.shr_s` and `f64.min` on purpose make the CI run fail.
- The native executable was left to CI.

## Left open

- Memory and globals are not compared. Imports, reference parameters, SIMD and code compiled ahead of
  time are not covered.
