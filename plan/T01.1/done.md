# T01.1. Done

Pull request: https://github.com/pyrlyn/kwa/pull/3

## What was done

- Gradle build with the Kotlin Multiplatform plugin for `macosArm64` and `linuxX64`; modules
  `runtime` (library) and `cli` (the `kwa` executable).
- Module model in `kwa.module` and a decoder for the module structure of the WebAssembly 2.0 binary
  format in `kwa.binary`. Function bodies are kept as bytes; malformed input is reported as a
  `ModuleDecodeException` with a `DecodeError` kind and a byte offset.
- `kwa inspect <file.wasm>` prints the exports of a module.
- CI on macOS arm64 and Linux x86_64.
- Docs: `docs/usage.md`, `docs/decoder.md`, `docs/decisions/0001-project-layout-and-decoder-scope.md`,
  and a Status section in the README.

## How it was checked

- `./gradlew check`: 52 unit tests pass on macOS arm64.
- `scripts/smoke.sh` passes against the linked release executable.
- Mutation check by hand: 29 mutants of the decoder's malformed-input checks, all caught by the
  tests.
- Comparison with `wasm-tools` 1.263.0 on 196 local `.wasm` files: no module of the supported
  feature set was rejected, and the export names of every accepted module match.

## Left open

- `roadmap.md` and `toolchain.md` are added by another pull request; the T01 entry and the toolchain
  rows are updated once it is merged.
- Linux x86_64 was built and tested only in CI.
