# T26.1. Done

Pull request: https://github.com/pyrlyn/kwa/pull/23 (together with the baseline of [T26](../T26/task.md))

## What was done

- Windows x64 clocks (UTC, the performance counter, CPU clocks and waits) and system randomness for
  WASI preview 1, through a Windows-only interop with the Windows SDK and CNG.
- An embedder turns them on explicitly; no host capability is granted by default.

## How it was checked

- [CI run at d9fa90d](https://github.com/pyrlyn/kwa/actions/runs/50539105076) on Linux, macOS and
  Windows: the Windows x64 job ran 286 native tests without failures or skips, three of them in
  `WindowsHostSystemTest`.

## Left open

- The Windows host file system, standard streams and CLI
  ([issue #16](https://github.com/pyrlyn/kwa/issues/16)).
