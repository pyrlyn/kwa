---
status: in progress
priority: P1
complexity: 2
readiness: 100%
agent: Codex
---

# T16.1. Cooperative cross-thread interruption

Addresses [issue #15](https://github.com/pyrlyn/kwa/issues/15), the cross-thread part of
[T16](../../README.md#implementation-task-list). An embedder may request interruption from a
watchdog thread without instruction metering. The owning thread receives a distinct trap and can
reuse the store afterward.

1. Add a native test with a bounded rendezvous between the guest owner and a watchdog.
2. Keep normal store ownership single-threaded; make only interruption requests atomic and opt-in.
3. Compile a checkpoint in at function entries and loop headers, as gas is, only when interruption is on; reject precompiled code rather than implying it is interruptible.
4. Verify the focused tests and standard checks. Document cooperative boundaries and caller ownership.
