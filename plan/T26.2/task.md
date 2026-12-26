---
status: in-progress
priority: high
complexity: medium
readiness: ready
agent: Codex
---

# T26.2. Retain owned WASI directory descriptors

Part of #16. A file-system backend may retain an independently owned open directory rather than resolve future descriptor-relative calls from a saved path. This is infrastructure only, not a Windows file-system provider.

## Plan and acceptance

- Route directory `path_open` and later relative operations through the retained backend scope when the backend supplies it. Keep POSIX and in-memory backends on their existing path-based behavior.
- Release owned descriptors once on `fd_close`, on replacement by `fd_renumber`, or on explicitly closing the WASI instance. Host-provided preopens and streams stay borrowed.
- Verify frame-independent nested opens and descriptor lifetimes with the fake provider via public WASI imports, alongside native runtime and CLI regression tests. Keep the Windows provider, path policy, listing and write operations for later work.
