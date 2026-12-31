# T10.2. Done

Pull request: https://github.com/pyrlyn/kwa/pull/47

## What was done

- Tags in every place a module can have them: section, imports, exports, `Store.tag`, `TagInstance`.
- `try_table` with its four kinds of clauses, `throw`, `throw_ref` and `exnref`, from the decoder to
  the interpreter; `return_call` and `return_call_indirect`, which the official tests need.
- `GuestException` for host functions and for callers of `invoke`; `kwa run` reports an uncaught one.
- `scripts/spec.py` runs the five scripts of the proposal from `third_party/exception-handling`, with
  the new command `assert_exception`.
- [Decision 0008](../../docs/decisions/0008-exception-handling.md): no legacy encoding.

## How it was checked

In a build of the common sources for the JVM, because the Kotlin/Native toolchain could not be
downloaded there:

- 325 runtime unit tests pass. Of 45 CLI tests 40 pass; the other 5 need ahead-of-time compilation,
  which that build lacks.
- `scripts/spec.py`: 0 failures, 240 commands of the proposal's scripts among them.
- 700 generated programs, 4 calls each, give the same results, traps and uncaught exceptions as
  wasmtime 52.

## Left open

- The native builds, `scripts/smoke.sh`, `spec.py --aot` and the new test in `AotTest.kt` have to run
  on Linux and macOS.
- The speed of the interpreter's loop has to be measured again.
- Exceptions and tail calls in native code; a translation of the legacy encoding, if a guest needs it.
