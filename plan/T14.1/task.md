---
status: in review
priority: P2
complexity: 3
readiness: 100%
agent: Claude Code
---

# T14.1. Generated modules compared with Wasmtime

The fuzzing part of [T14](../../README.md#t14--test-suite-and-ci), [issue
#43](https://github.com/pyrlyn/kwa/issues/43): find crashes and wrong results that the official tests
do not reach.

1. Generate valid modules with `wasm-tools smith`, which `mise.toml` already pins; no new dependency.
   Add modules of random expressions, whose results depend on every instruction.
2. Call their exports in KWA and in Wasmtime, one process per call; compare values and traps.
3. Damage the modules and compare the verdict of both validators.
4. Run a fixed number of modules in CI; keep failing modules in `testdata/fuzz`.
