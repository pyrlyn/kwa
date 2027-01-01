# T26.2. Done

Pull request: https://github.com/pyrlyn/kwa/pull/25

## What was done

- A file-system backend can hand out an owned directory scope through `path_open`; later relative
  calls go through it.
- `fd_renumber` moves the ownership; `fd_close` and `Wasi.close` release it once. Preopens and streams
  of the host stay borrowed. The POSIX and in-memory backends keep their path-based behaviour.

## How it was checked

- macOS arm64: 356 native tests, four of them in `RetainedDirectoryTest`, the release link, the
  smoke test and the core tests (90 scripts passed).
- Linux: 69 common WASI tests on a JVM; the native build was left to CI.

## Left open

- The Windows file system that uses it ([issue #16](https://github.com/pyrlyn/kwa/issues/16)).
- Opening POSIX host paths relative to a directory descriptor
  ([issue #44](https://github.com/pyrlyn/kwa/issues/44)).
