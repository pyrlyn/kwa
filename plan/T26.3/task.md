---
status: in-progress
priority: P1
complexity: 1
readiness: 100%
agent: Claude
---

# T26.3. Windows file names in the WASI sandbox

Part of [issue #16](https://github.com/pyrlyn/kwa/issues/16). The sandbox resolves guest paths in
common code and splits them at `/` only. Before a Windows file system can exist, every component
needs a check for what Windows alone treats specially. The check is common code, so every platform
tests it.

1. Write `checkWindowsName`: refuse separators, drives, streams, wildcards, control characters,
   dots and spaces at the end, device names and names that are too long.
2. Cover it with common tests, including a guest path that the resolver accepts as one component.
3. Leave its caller to the Windows file system: that one needs the Windows SDK and a Windows host,
   calls the check for every component of each path and of each `rename` and `link` target, opens
   relative to a directory handle and does not follow reparse points.
