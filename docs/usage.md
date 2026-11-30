# Building and using KWA

KWA is between Phase 0 and Phase 1 of the [roadmap](../README.md#phased-roadmap): it decodes and
validates a WebAssembly module and prints its exports. It does not execute anything yet.

## Requirements

- macOS on Apple Silicon or Linux on x86_64. Other hosts are not built.
- A JDK, version 17 or newer, to run Gradle. CI uses Temurin 21.
- On macOS, the Xcode command line tools (the Kotlin/Native linker needs them).

Nothing else is needed to build and to run the unit tests. `./gradlew` downloads Gradle itself, the
Kotlin Gradle plugin and, on the first native build, the Kotlin/Native compiler into `~/.konan`.

The [official core tests](#official-core-tests) additionally need the `third_party/spec` submodule,
Python 3 and [`wasm-tools`](https://github.com/bytecodealliance/wasm-tools).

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
kwa inspect <file.wasm>       Decode a module and print its exports, one per line.
kwa validate <file.wasm>...   Decode and validate modules; print a line for each valid one.
kwa help                      Print the usage text (also --help and -h).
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

`inspect` decodes and does not validate, so it can show what is inside an invalid module. An export
whose index points at nothing is printed as `<kind> "<name>" <unresolved index N>`.

### `kwa validate`

Decodes each file and checks it against the [validation rules](validation.md). A valid module gets
one line on standard output; any other file gets one line on standard error:

```console
$ kwa validate testdata/exports.wasm testdata/invalid.wasm testdata/exports.wat
testdata/exports.wasm: valid
kwa: testdata/invalid.wasm: invalid module: function 0, instruction 0: type mismatch: expected i32, but the operand is missing
kwa: testdata/exports.wat: malformed module: magic header not detected (at byte 0)
```

Every file is checked, whatever happens to the others. The exit status is 0 only if all of them are
valid.

- `malformed module` comes from the decoder: the file is not a module. The message ends with the
  byte offset.
- `invalid module` comes from the validator: the file is a module that breaks a typing rule. The
  message starts with the place (a function and an instruction number, a global, a segment, …).

### Exit status

| Status | Meaning |
| --- | --- |
| 0 | Success. |
| 1 | A file cannot be read, is not a well-formed binary module or, for `validate`, is not a valid one. |
| 2 | Usage error: unknown command or wrong number of arguments. |

Results go to standard output. Errors go to standard error, prefixed with `kwa:`.

## Tests

```sh
./gradlew check
```

runs every unit test for the host target (`macosArm64Test` on macOS, `linuxX64Test` on Linux) with
warnings treated as errors. Reports are written to `<module>/build/reports/tests/`.

The unit tests do not start the linked executable. That is the job of the smoke test, which runs
`kwa` on the fixtures, compares the output with `testdata/exports.inspect.txt` and checks the exit
status for bad input and wrong usage:

```sh
scripts/smoke.sh cli/build/bin/macosArm64/releaseExecutable/kwa.kexe
```

CI (`.github/workflows/ci.yml`) runs the unit tests, the smoke test and the official core tests on
macOS arm64 and Linux x86_64 for every pull request and every push to `main`.

### Official core tests

The test suite of the WebAssembly specification is a submodule in `third_party/spec`, pinned to the
`wg-2.0` tag of [WebAssembly/spec](https://github.com/WebAssembly/spec). Fetch it once:

```sh
git submodule update --init
```

`scripts/spec.py` converts every `.wast` script of `third_party/spec/test/core` with
`wasm-tools json-from-wast` and runs the binary modules through `kwa validate`:

```console
$ scripts/spec.py cli/build/bin/macosArm64/releaseExecutable/kwa.kexe
 23998 not run: needs execution
   581 not run: text format
  1477 passed: assert_invalid
   719 passed: assert_malformed
    34 passed: assert_uninstantiable
    83 passed: assert_unlinkable
  1126 passed: module
    90 scripts run
    58 scripts skipped
spec: ok
```

| Command in the script | What `kwa validate` must say |
| --- | --- |
| `module`, `assert_unlinkable`, `assert_uninstantiable` | `valid`: these fail, if at all, only when instantiated |
| `assert_invalid` | `invalid module` |
| `assert_malformed` with a binary module | `malformed module` |

Only the class of the answer is compared, not the wording of the message. The script exits with 1
and lists each mismatch as `FAIL <script>:<line>: …` when an answer differs, when `kwa` gives no
answer for a file (a crash), or when a script cannot be converted.

Not run, and counted in the summary: `assert_malformed` with a module in the text format, because
KWA has no text parser, and the commands that execute code (`assert_return`, `assert_trap`, …),
because there is no interpreter yet.

Options:

- `scripts/spec.py <kwa> names.wast align.wast` runs only the named scripts (paths relative to
  `third_party/spec/test/core`).
- `--wasm-tools PATH` names the `wasm-tools` executable when it is not on `PATH`.
- `--keep DIR` keeps the converted modules in `DIR`, which must not exist, to rerun `kwa` on one of
  them by hand. Each `FAIL` line ends with the file's path inside that directory.

`testdata/spec-skip.txt` lists what is deliberately not run, one entry per line with a reason: a
directory (`simd/`), a script (`names.wast`) or one command of a script by its line
(`names.wast:12`). Upstream tests are never edited to make them pass. An entry that no longer
matches anything fails a full run, so the list cannot go stale. Today it holds one entry: `simd/`,
until task T11.

CI uses `wasm-tools` 1.263.0; another version may convert the scripts differently.

### Fixtures

`testdata/exports.wasm` and `testdata/invalid.wasm` are built from the `.wat` files next to them and
committed, so the build and the unit tests need no WebAssembly tooling. After editing a `.wat`,
rebuild the binary with [`wasm-tools`](https://github.com/bytecodealliance/wasm-tools) and update
the expectations that depend on it (for `exports`: `testdata/exports.inspect.txt` and the snapshot
in `ModuleDecoderTest`):

```sh
wasm-tools parse testdata/exports.wat -o testdata/exports.wasm
wasm-tools parse testdata/invalid.wat -o testdata/invalid.wasm
```

`wasm-tools parse` does not validate, which is what lets it build the invalid fixture.

## Options

There are no flags, environment variables or build options yet: nothing can be switched on or off.

## Limits

- There is no `run`: nothing is executed yet.
- `validate` stops at the first error of each file.
- The file is read into memory in one piece; a file larger than 1 GiB is refused.
- Only the features listed in [decoder.md](decoder.md) are decoded. A module that uses anything
  else, SIMD included, is reported as malformed.
- Windows is not built.
