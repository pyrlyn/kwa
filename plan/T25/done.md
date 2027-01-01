# T25. Done

Pull request: https://github.com/pyrlyn/kwa/pull/19

## What was done

- `HostFileSystem.createDirectory` calls `internal expect fun hostMakeDirectory`; the `mode_t`
  conversion lives in the `macosMain` and `linuxMain` actuals. Behaviour is unchanged.
- `docs/wasi.md` states the rule for C types whose width differs between platforms.

## How it was checked

- macOS arm64: `./gradlew :runtime:compileNativeMainKotlinMetadata` failed before the change and
  passes with it; `./gradlew check`, the release link and `scripts/smoke.sh` pass.
- `scripts/spec.py`: 25 241 commands, no failures. `scripts/wasi.py`: 72 passed, no differences from
  Wasmtime 50.0.1.
- Linux x86_64 was compiled locally and run only in CI.

## Left open

- Nothing in this task. `check` compiles the shared metadata, so CI reports a return of the error.
