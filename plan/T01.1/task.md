---
status: in progress
priority: P0
complexity: 3
readiness: 100%
agent: Claude Code / claude-fable-5-2
---

# T01.1. Skeleton: build, binary decoder, inspect CLI

First slice of [T01](../T01/task.md). It delivers the README's Phase 0 exit criteria: a
Kotlin/Native CLI that loads a module, rejects malformed binaries and prints its exports, with
the project layout and CI.

Done means:

- `./gradlew check` builds the `runtime` library and the `cli` executable and runs their tests
  on macOS arm64 and Linux x86_64.
- `decodeModule` turns a binary module into a `Module` and rejects malformed input with a typed
  error and a byte offset. Function bodies stay undecoded bytes until T01.2.
- `kwa inspect <file.wasm>` prints the exports of a module.
- CI runs the same checks on both hosts for every pull request.

Check: `./gradlew check` and `scripts/smoke.sh` pass locally and in CI.

## Execution plan

1. Gradle Kotlin Multiplatform build with two modules, `runtime` and `cli`, native targets
   `macosArm64` and `linuxX64`, warnings as errors. Reuse the wrapper version and Kotlin version
   the neighbouring Kotlin packages already use.
2. Tests first: LEB128 and name decoding, then one group of tests per section and per kind of
   malformed input, built from bytes by a small test-side encoder.
3. `runtime`: the module model (`kwa.module`) and the binary decoder (`kwa.binary`).
4. `cli`: `kwa inspect`, with file reading through POSIX and the logic testable without files.
5. `scripts/smoke.sh` runs the built executable on a fixture produced by `wasm-tools`.
6. GitHub Actions workflow for macOS arm64 and Linux x86_64.
7. Docs: `docs/usage.md`, `docs/decoder.md`, a decision record for the layout and the decoder
   scope, a status section in the README.

Verify with `./gradlew check`, `scripts/smoke.sh`, and a comparison of `kwa inspect` with
`wasm-tools print` on real modules found on the machine.
