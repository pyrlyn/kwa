# Building and using KWA

KWA is at Phase 0 of the [roadmap](../README.md#phased-roadmap): it decodes a WebAssembly module and
prints its exports. It does not validate or execute anything yet.

## Requirements

- macOS on Apple Silicon or Linux on x86_64. Other hosts are not built.
- A JDK, version 17 or newer, to run Gradle. CI uses Temurin 21.
- On macOS, the Xcode command line tools (the Kotlin/Native linker needs them).

Nothing else is installed by hand. `./gradlew` downloads Gradle itself, the Kotlin Gradle plugin and,
on the first native build, the Kotlin/Native compiler into `~/.konan`.

## Build

```sh
./gradlew :cli:linkReleaseExecutableMacosArm64   # macOS
./gradlew :cli:linkReleaseExecutableLinuxX64     # Linux
```

The executable is written to `cli/build/bin/<target>/releaseExecutable/kwa.kexe`, where `<target>`
is `macosArm64` or `linuxX64`. `.kexe` is the suffix Kotlin/Native gives every executable; the file
is an ordinary native binary and can be renamed or copied anywhere.

## Commands

```text
kwa inspect <file.wasm>   Decode a module and print its exports, one per line.
kwa help                  Print the usage text (also --help and -h).
```

### `kwa inspect`

Reads the whole file, decodes it as a WebAssembly binary module and prints one line per export, in
the order of the export section:

```console
$ kwa inspect testdata/exports.wasm
memory "memory" min=1 max=2
table "table" funcref min=1
global "counter" (mut i32)
global "answer" i64
func "add" (param i32 i32) (result i32)
func "swap" (param i32 i64) (result i64 i32)
func "_start"
```

| Export | Line |
| --- | --- |
| Function | `func "<name>"`, then `(param …)` and `(result …)` when the type has any |
| Table | `table "<name>" <element type> min=<n>`, then `max=<n>` when the table is bounded |
| Memory | `memory "<name>" min=<n>`, then `max=<n>` when bounded; sizes are in 64 KiB pages |
| Global | `global "<name>" <type>`, or `(mut <type>)` for a mutable global |

Names are printed in double quotes. A quote or backslash inside a name is escaped with a backslash,
and a control character is printed as `\u{<hex code>}`, so a name from an untrusted file cannot send
escape sequences to the terminal.

An export whose index points at nothing is printed as `<kind> "<name>" <unresolved index N>`. That
module is invalid, but indices are checked by validation, which does not exist yet.

### Exit status

| Status | Meaning |
| --- | --- |
| 0 | Success. |
| 1 | The file cannot be read, or it is not a well-formed binary module. |
| 2 | Usage error: unknown command or wrong number of arguments. |

Results go to standard output. Errors go to standard error, prefixed with `kwa:`. A malformed module
is reported with the reason and the byte offset in the file:

```console
$ kwa inspect testdata/exports.wat
kwa: testdata/exports.wat: malformed module: magic header not detected (at byte 0)
```

## Tests

```sh
./gradlew check
```

runs every unit test for the host target (`macosArm64Test` on macOS, `linuxX64Test` on Linux) with
warnings treated as errors. Reports are written to `<module>/build/reports/tests/`.

The unit tests do not start the linked executable. That is the job of the smoke test, which runs
`kwa` on the fixture, compares the output with `testdata/exports.inspect.txt` and checks the exit
status for bad input and wrong usage:

```sh
scripts/smoke.sh cli/build/bin/macosArm64/releaseExecutable/kwa.kexe
```

CI (`.github/workflows/ci.yml`) runs both on macOS arm64 and Linux x86_64 for every pull request
and every push to `main`.

### Fixtures

`testdata/exports.wasm` is built from `testdata/exports.wat` and committed, so the build and the
tests need no WebAssembly tooling. After editing the `.wat`, rebuild the binary with
[`wasm-tools`](https://github.com/bytecodealliance/wasm-tools) and update the expectations that
depend on it (`testdata/exports.inspect.txt` and the byte snapshot in `ModuleDecoderTest`):

```sh
wasm-tools parse testdata/exports.wat -o testdata/exports.wasm
```

## Options

There are no flags, environment variables or build options yet: nothing can be switched on or off.

## Limits

- `inspect` is the only command. There is no `run`, and a module is not validated.
- The file is read into memory in one piece; a file larger than 1 GiB is refused.
- Only the features listed in [decoder.md](decoder.md) are decoded. A module that uses anything
  else is reported as malformed.
- Windows is not built.
