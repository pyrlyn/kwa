# T16.2. Done

Pull request: https://github.com/pyrlyn/kwa/pull/49

## What was done

- `StoreLimits(maxTableElements)` caps the elements of all tables of a store together; `kwa run`
  has `--max-table-elements`.
- `docs/execution.md`, `docs/aot.md` and
  [decision 0009](../../docs/decisions/0009-table-cap.md) say which limits hold in native code, and
  why a store with gas or interruption refuses it.

## How it was checked

- The common sources and tests on a JVM build outside the repository: runtime 299 of 299 passed.
  CLI 38 of 43 passed; the other 5 compile native code, which that build cannot do.
- Without the check in `table.grow` 3 of the new tests fail; without the counting 4 fail.
- The Kotlin/Native build and the official tests were left to CI.

## Left open

- Metered or interruptible native code: checks at every loop header of the generated code.
