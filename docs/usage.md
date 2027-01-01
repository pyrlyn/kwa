---
title: "Building and using KWA"
tags:
  - kwa
  - guide
---

# Building and using KWA

KWA is in Phase 3 of the [roadmap](../README.md#phased-roadmap): it decodes, validates and executes
WebAssembly 2.0 modules (without SIMD) with an interpreter, and can compile them ahead of time to
native code. How execution works is in [[execution]], ahead-of-time compilation in
[[aot]].

## Requirements

- The CLI and its host features build on Apple Silicon macOS and x86_64 Linux. The
  `:runtime` library also has a Windows x64 (MinGW) target for embedding the interpreter and
  the common WASI facilities, including the in-memory filesystem. The Windows CI job also
  requires a native runtime test run; the CLI is not built on Windows.
- [mise](https://mise.jdx.dev/), then `mise install` in the repository root, for the JDK
  (Temurin 21), Python 3, `wasm-tools` and wasmtime. Versions are in [`mise.toml`](../mise.toml).
- On macOS, the Xcode command line tools (the Kotlin/Native linker needs them).

Nothing else is needed to build and to run the unit tests. `mise run check` (or `./gradlew`)
downloads Gradle itself, the Kotlin Gradle plugin and, on the first native build, the
Kotlin/Native compiler into `~/.konan`.

The [[#Official core tests|official core tests]] additionally need the `third_party/spec`
and `third_party/exception-handling` submodules,
Python 3 and [`wasm-tools`](https://github.com/bytecodealliance/wasm-tools).

[[aot|Ahead-of-time compilation]] (`kwa compile`, the AOT unit tests and the AOT checks of the
smoke test) needs clang: on macOS the one of the Xcode command line tools, on Linux the
distribution's. Running an artifact needs no toolchain.

## Build

```sh
mise run build-macos   # macOS: unit tests and the release executable
mise run build-linux   # Linux
```

The same Gradle tasks can still be run directly (`./gradlew :cli:linkReleaseExecutableMacosArm64`
or `linkReleaseExecutableLinuxX64`).

For a Windows x64 embedder, build the runtime library with
`gradlew.bat :runtime:compileKotlinMingwX64`. On Windows, `gradlew.bat :runtime:mingwX64Test`
runs the common runtime tests and the Windows AOT and WASI host tests. On another supported host,
`./gradlew :runtime:linkDebugTestMingwX64` cross-links the Windows test executable but does not
run it. Windows 10 or later exposes `kwa.wasi.HostClock` and `HostRandom` to embedders.
The CLI, native AOT, WASI host filesystem and standard streams are not supported on Windows.
The remaining host support is tracked in [issue #16](https://github.com/pyrlyn/kwa/issues/16).

The executable is written to `cli/build/bin/<target>/releaseExecutable/kwa.kexe`, where `<target>`
is `macosArm64` or `linuxX64`. `.kexe` is the suffix Kotlin/Native gives every executable; the file
is an ordinary native binary and can be renamed or copied anywhere.

## Commands

```text
kwa inspect <file.wasm>       Decode a module and print its exports, one per line.
kwa validate <file.wasm>...   Decode and validate modules; print a line for each valid one.
kwa run [option...] <file.wasm> [-- argument...]
                              Run a WASI command: call _start with the arguments and
                              exit with the status the guest passes to proc_exit.
kwa run [option...] <file.wasm> <export> [number...]
                              Instantiate a module and call an exported function with
                              the given numbers; print each result on its own line.
kwa compile <file.wasm> [-o <file.cwasm>] [--emit-llvm <file.ll>]
                              Compile a module ahead of time to native code (needs clang)
                              and write the artifact; print which functions stay in the
                              interpreter.
kwa script [--aot] <file>     Run a test script written by scripts/spec.py.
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

Decodes each file and checks it against the [[validation|validation rules]]. A valid module gets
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

### `kwa run`

Decodes, validates and instantiates the module (its start function runs) with the
[[wasi|WASI preview 1]] imports. Without an export name, or with `--` after the file, it runs the
module as a WASI command:

```console
$ kwa run --dir ./data::/data --env GREETING=hello guest.wasm -- /data a b
$ kwa run testdata/wasi/hello.wasm; echo $?
hello, wasi
1
```

The WASI options (`--dir HOST[::GUEST]`, `--memdir [HOST::]GUEST`, `--env KEY=VALUE`), the exit
status of a command and what the guest can reach are in [[wasi#Running a program|wasi.md]].

With an export name, it calls that function with the arguments and prints each result on its own
line:

```console
$ kwa run testdata/run.wasm fac 20
2432902008176640000
$ kwa run testdata/run.wasm swap 1.5 2.5
2.5
1.5
$ kwa run testdata/run.wasm div 7 0
kwa: testdata/run.wasm: trap: integer divide by zero
```

- Arguments are parsed by the parameter types. Integers may be written signed or unsigned
  (`-1` and `4294967295` are the same `i32`); floats use Kotlin's notation (`1.5`, `1e10`, `NaN`,
  `Infinity`). Reference parameters cannot be passed.
- Results: integers are printed signed, floats in Kotlin's notation, references as `ref.null func`,
  `ref.func`, `ref.null extern`, `ref.extern`, `ref.null exn` or `ref.exn`. A printed float reads back
  as the same number.
- Only the WASI imports are provided, so a module that imports anything else fails with
  `cannot link: unknown import: <module>.<name>`. A module that exports `memory` can use WASI from
  the called function too.
- A trap ends the call with `kwa: <file>: trap: <reason>` and exit status 1. The reasons are those
  of the official tests: `unreachable`, `integer divide by zero`, `integer overflow`,
  `invalid conversion to integer`, `out of bounds memory access`, `out of bounds table access`,
  `undefined element`, `uninitialized element`, `indirect call type mismatch`,
  `call stack exhausted`, `null exception reference`; and, with the options below, `out of gas` and `resource limit exceeded`.
- An exception that the module does not catch ends the call with
  `kwa: <file>: uncaught exception: <values>` and exit status 1.
- A wrong number of arguments or one that does not parse is a usage error (exit status 2).

Options, before the file (the WASI ones are in [[wasi#Running a program|wasi.md]]):

- `--gas <n>`: the guest may execute about `n` Wasm instructions (start function included), then
  traps with `out of gas`. How gas is charged is in [[execution#Limits for guests|execution]].
- `--max-memory <bytes>`: caps each linear memory. A module whose memory starts larger fails with
  `trap: resource limit exceeded`; `memory.grow` past the cap returns -1. A cap below 65536 bytes
  gives a one-page memory with only that many bytes.
- `--max-table-elements <n>`: caps the elements of all tables together. A module whose tables start
  larger fails with `trap: resource limit exceeded`; `table.grow` past the cap returns -1.

```console
$ kwa run --gas 100000 testdata/bench.wasm loop 1000000
kwa: testdata/bench.wasm: trap: out of gas
$ kwa run --gas 100000000 testdata/bench.wasm fib 20
6765
```

Each of these takes a whole number of zero or more and may appear once; anything else is a usage
error.

- `--allow-precompiled`: the file is an artifact of [[#`kwa compile`|`kwa compile`]] rather than a
  module; its compiled functions run as native code ([[aot|AOT]]), WASI commands included.
  `--max-memory`, `--max-table-elements` and the WASI options apply; `--gas` cannot be combined with it (native code does
  not meter), which is a usage error. An artifact that is malformed, or was built by another engine
  version, for another target or from another module, is refused with
  `kwa: <file>: cannot load artifact: <reason>` and exit status 1.

```console
$ kwa compile testdata/run.wasm -o run.cwasm
run.cwasm: 3 of 4 functions compiled to native code
func 2: interpreter: more than one result
$ kwa run --allow-precompiled run.cwasm fac 20
2432902008176640000
```

### `kwa compile`

```text
kwa compile <file.wasm> [-o <file.cwasm>] [--emit-llvm <file.ll>]
```

Decodes and validates the module, compiles every supported function ahead of time to native code
with clang and writes the artifact, by default next to the input with the extension `.cwasm`. It
prints how many functions were compiled and, for each function that stays in the interpreter, its
index and the reason. `--emit-llvm` also writes the LLVM IR the native code was built from. The
compiler is `clang` on the `PATH` unless `KWA_CC` names another one. See [[aot|AOT]] for how it
works, what is compiled, and its limits.

### `kwa script`

The execution half of the [[#Official core tests|official core tests]]. `scripts/spec.py` writes one
text file per `.wast` script, one command per line, and `kwa script` runs them in one store so that
registered modules stay linked. It prints `<line> ok` or `<line> fail <reason>` for every command
and exits with 1 if any failed. With `--aot` (`scripts/spec.py --aot`) every module is
compiled ahead of time, saved and reloaded as an artifact before it is instantiated. The format is
described at the top of `cli/src/commonMain/kotlin/kwa/cli/Script.kt`; it is an internal interface between the two, not a
stable one. The host module `spectest` of the reference interpreter (`print*`, `global_*`,
`table`, `memory`) is built in.

### Exit status

| Status | Meaning |
| --- | --- |
| 0 | Success. |
| 1 | A file cannot be read or written, is not a well-formed binary module or, for `validate`, `run` and `compile`, is not a valid one; an artifact is refused; `compile` cannot run clang; `run` cannot link the module, finds no `_start` for a command, or the call traps or ends in an exception nobody catches; a `script` command fails. |
| 2 | Usage error: unknown command or option, wrong number of arguments, a missing `--dir` directory, `--gas` with `--allow-precompiled`. |
| other | A WASI command exits with the status it passes to `proc_exit`. |

Results go to standard output. Errors go to standard error, prefixed with `kwa:`.

## Tests

```sh
mise run check
```

runs every unit test for the host target (`macosArm64Test` on macOS, `linuxX64Test` on Linux) with
warnings treated as errors. Reports are written to `<module>/build/reports/tests/`.

The unit tests do not start the linked executable. That is the job of the smoke test, which runs
`kwa` on the fixtures, compares the output with `testdata/exports.inspect.txt` and checks the exit
status for bad input and wrong usage:

```sh
mise run smoke -- cli/build/bin/macosArm64/releaseExecutable/kwa.kexe
```

CI (`.github/workflows/ci.yml`) syntax-checks the Python runners (`mise run check-scripts`), then
runs the unit tests, the smoke test, the official core tests (interpreted and with `--aot`) and the
WASI tests on Linux x86_64, then — only if that job is green — the same suite on macOS arm64, in
parallel with SonarQube Cloud and Windows. The Windows job installs the same mise tools,
syntax-checks the Python runners and runs `:runtime:mingwX64Test` on its native host. It removes
old reports first, and rejects missing, empty, skipped or failing test results; it does not build or
run the CLI. A failed job stops the rest.

Every push to `main` starts this workflow. A pull request starts it once, when it is opened,
reopened or marked ready for review; drafts and later pushes start nothing. Comment `/ci` or
`run ci` on the pull request to run it for the last commit; this needs write access.

### WASI tests

```sh
git submodule update --init third_party/wasi-testsuite
mise run wasi -- cli/build/bin/macosArm64/releaseExecutable/kwa.kexe
mise run wasi-guests -- cli/build/bin/macosArm64/releaseExecutable/kwa.kexe
```

`scripts/wasi.py` runs the official wasi-testsuite (preview 1), `scripts/wasi-guests.sh` a small
Rust program; both can compare with Wasmtime. Both are described in [[wasi#Tests|wasi.md]].

### Generated modules

```sh
mise run fuzz -- cli/build/bin/macosArm64/releaseExecutable/kwa.kexe
scripts/fuzz.py <kwa> --seed 7 --count 5000 --seconds 1800 --save found   # a longer run of your own
```

`scripts/fuzz.py` looks for crashes and wrong results that the official tests do not reach. For each
module:

1. Two of three modules come from `wasm-tools smith`, which makes a valid module from random bytes,
   with six exported functions of fixed names and types. Every second one of them is built not to
   trap, as free ones mostly trap early. Generated loops and calls stop after a fixed amount of fuel.
   They cover the whole instruction set, but their results seldom depend on what they computed. So
   the third module holds random expressions over all numeric instructions, `select`, `if` and narrow
   loads and stores, where every instruction counts for the result.
2. `kwa run` and `wasmtime run --invoke` call each function with the same arguments, chosen from
   edge values, each in a new process. Integers and floats are compared by their bits, any NaN equals
   any other, and traps by their reason. How deep a guest may recurse is up to the engine, so
   `call stack exhausted` equals everything.
3. Up to three bytes of the module are changed. `kwa validate` and `wasm-tools validate` must then
   agree whether it is valid, apart from the size limits of wasm-tools.

A crash, a hang (30 seconds) or an unexpected message of `kwa` is a failure as well. The modules
depend only on the seed (default 0), so a run repeats exactly. CI runs 300 modules, at most two
minutes, on Linux after the WASI tests. `--save DIR` writes each failing module with the command that
shows the difference; [testdata/fuzz](../testdata/fuzz/README.md) says how to keep it as a regression
test.

Limits: the comparison sees only returned values and traps, not memory and globals; functions with
reference parameters, imports, SIMD and code compiled ahead of time are not covered.

### Official core tests

The test suite of the WebAssembly specification is a submodule in `third_party/spec`, pinned to the
`wg-2.0` tag of [WebAssembly/spec](https://github.com/WebAssembly/spec). That version has no exception
handling, so the tests of the
[proposal](https://github.com/WebAssembly/exception-handling) come from a second submodule,
`third_party/exception-handling`. Fetch both once:

```sh
git submodule update --init
```

`scripts/spec.py` converts every `.wast` script of `third_party/spec/test/core` with
`wasm-tools json-from-wast`, runs the binary modules through `kwa validate`, and runs the commands
that execute code through `kwa script`. The five scripts of the proposal (`imports`, `tag`, `throw`,
`throw_ref`, `try_table`) run in the same way and are listed under `proposals/exception-handling/`. It prints the execution results per script, then a summary:

```console
$ mise run spec -- cli/build/bin/macosArm64/releaseExecutable/kwa.kexe
execution, per script: passed failed script
   259      0 address.wast
    73      0 align.wast
   …
    50      0 unwind.wast
   155 executed: action
    18 executed: assert_exception
    15 executed: assert_exhaustion
 21520 executed: assert_return
  2364 executed: assert_trap
    34 executed: assert_uninstantiable
   160 executed: assert_unlinkable
  1188 executed: module
    27 executed: register
   599 not run: text format
  1494 passed: assert_invalid
   719 passed: assert_malformed
    34 passed: assert_uninstantiable
   160 passed: assert_unlinkable
  1188 passed: module
    95 scripts run
    58 scripts skipped
spec: ok
```

| Command in the script | What `kwa validate` must say |
| --- | --- |
| `module`, `assert_unlinkable`, `assert_uninstantiable` | `valid`: these fail, if at all, only when instantiated |
| `assert_invalid` | `invalid module` |
| `assert_malformed` with a binary module | `malformed module` |

Only the class of the answer is compared, not the wording of the message.

The execution pass runs, in script order: `module` (instantiate; it becomes the current module),
`register`, `action`, `assert_return` (results compared bit for bit; `nan:canonical` and
`nan:arithmetic` by NaN class), `assert_trap` and `assert_exhaustion` (the call must trap with the
expected message), `assert_exception` (the call must end in an exception nobody catches),
`assert_unlinkable` (a link error) and `assert_uninstantiable` (a trap during
instantiation). A message matches when it starts with the expected text, or when the expected text
starts with the trap's own reason (the tests sometimes add a detail, as in
`uninitialized element 2`).

The script exits with 1 and lists each mismatch as `FAIL <script>:<line>: …` when an answer
differs, when `kwa` gives no answer for a file or command (a crash), when a script takes longer
than 600 seconds, or when a script cannot be converted.

Not run, and counted in the summary: `assert_malformed` with a module in the text format (599
commands), because KWA has no text parser.

Options:

- `python3 scripts/spec.py <kwa> names.wast align.wast` runs only the named scripts (paths relative to
  `third_party/spec/test/core`; those of the proposal by the names in the output). The default full run is `mise run spec -- <kwa>`.
- `--wasm-tools PATH` names the `wasm-tools` executable when it is not on `PATH`.
- `--aot` runs every module as native code: `kwa script --aot` compiles it ahead of time, writes
  and reloads the artifact, and instantiates from it ([[aot#Tests|AOT]]). Slower, since clang runs
  once per module.
- `--keep DIR` keeps the converted modules in `DIR`, which must not exist, to rerun `kwa` on one of
  them by hand. Each `FAIL` line ends with the file's path inside that directory.

`testdata/spec-skip.txt` lists what is deliberately not run, one entry per line with a reason: a
directory (`simd/`), a script (`names.wast`) or one command of a script by its line
(`names.wast:12`). Upstream tests are never edited to make them pass. An entry that no longer
matches anything fails a full run, so the list cannot go stale. Today it holds one entry: `simd/`,
until task T11.

CI uses `wasm-tools` 1.263.0; another version may convert the scripts differently.

### Fixtures

`testdata/exports.wasm`, `testdata/invalid.wasm`, `testdata/run.wasm` and the two WASI guests
`testdata/wasi/hello.wasm` and `testdata/wasi/copy.wasm` are built from the `.wat` files next to
them and
committed, so the build and the unit tests need no WebAssembly tooling. After editing a `.wat`,
rebuild the binary with [`wasm-tools`](https://github.com/bytecodealliance/wasm-tools) and update
the expectations that depend on it (for `exports`: `testdata/exports.inspect.txt` and the snapshot
in `ModuleDecoderTest`):

```sh
wasm-tools parse testdata/wasi/hello.wat -o testdata/wasi/hello.wasm
wasm-tools parse testdata/wasi/copy.wat -o testdata/wasi/copy.wasm
wasm-tools parse testdata/exports.wat -o testdata/exports.wasm
wasm-tools parse testdata/invalid.wat -o testdata/invalid.wasm
wasm-tools parse testdata/run.wat -o testdata/run.wasm
```

`wasm-tools parse` does not validate, which is what lets it build the invalid fixture.

## Options

`kwa run` takes `--gas`, `--max-memory` and `--max-table-elements` (see
[[#`kwa run`|`kwa run`]]) and the WASI options `--dir`, `--memdir` and `--env` ([[wasi#Running a program|wasi.md]]); all are off unless given, and
a guest sees no host directory or variable that is not named. There are no environment variables or
build options.

## Limits

- Execution limits (memory and table sizes, call depth, gas, speed) are listed in
  [[execution#Limits|execution.md]].
- `run` provides only WASI preview 1; its own limits are in [[wasi#Limits|wasi.md]].
- `validate` stops at the first error of each file.
- The file is read into memory in one piece; a file larger than 1 GiB is refused.
- Only the features listed in [[decoder]] are decoded. A module that uses anything
  else, SIMD included, is reported as malformed.
- Windows CI executes the embeddable runtime's unit tests, including WASI clocks and randomness.
  The Windows CLI and native filesystem/stream backends are not available.
