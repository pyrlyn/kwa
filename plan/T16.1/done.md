# T16.1. Done

Pull request: https://github.com/pyrlyn/kwa/pull/22

## What was done

- `StoreLimits(interruptible = true)` and `Store.interrupt()`: a watchdog thread can stop the running
  guest call without gas. The guest traps with `TrapKind.Interrupted`, and the store stays usable.
- The compiler puts an `interrupt` checkpoint at each function entry and loop header, only for an
  interruptible store; a check also follows each host call. Other stores get unchanged code.
- Code compiled ahead of time is refused for an interruptible store.
- `docs/execution.md` has the section "Host deadlines".

## How it was checked

- The merged version: the common sources and tests plus `InterruptTest` on a JVM with small shims,
  298 tests, no failures. The interruption tests fail without the loop checkpoint and without the
  check after a host call.
- An earlier version, which checked before every instruction, on Linux x86_64: 350 native tests, the
  smoke test and the core tests (25 241 commands), no failures.
- The native build of the merged version was left to CI.

## Left open

- A cap on tables, and metering or interruption of native code
  ([issue #42](https://github.com/pyrlyn/kwa/issues/42)).
- A blocking host function and a single bulk operation are not interrupted.
