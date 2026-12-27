---
status: in progress
priority: P1
complexity: 2
readiness: 100%
agent: Codex
---

# T26.1. Windows WASI host clocks and randomness

Part of [issue #16](https://github.com/pyrlyn/kwa/issues/16). Implement the existing WASI clock
and random interfaces on Windows x64 with Windows SDK APIs only; leave the POSIX backends,
filesystem sandbox, standard streams, CLI, and AOT unchanged.

1. Bind the minimum SDK calls through a Windows-only interop.
2. Expose the Windows clock and system random implementations to embedders.
3. Verify guest ABI calls, clock units, wait progression and random buffer bounds with Windows
   runtime tests. Cross-link the Windows test executable before requesting native CI evidence.
