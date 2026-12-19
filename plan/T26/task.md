---
status: in progress
priority: P1
complexity: 2
readiness: 100%
agent: Codex
---

# T26. Windows x64 runtime baseline

First slice of [issue #16](https://github.com/pyrlyn/kwa/issues/16), not the full Windows host.

1. Put the existing POSIX runtime implementations and their tests in a dedicated shared source set.
2. Add the native Windows target to the runtime library only; preserve the interpreter and common
   WASI implementation. Add a Windows test for an explicit unsupported AOT result.
3. Link the common runtime tests into a real Windows x64 executable and distinguish linking from
   execution. Keep the Linux and macOS configurations and Unix host behavior intact.
4. Leave the Windows host filesystem, system clocks and randomness, Windows CLI, and a native
   Windows test receipt as follow-ups.
