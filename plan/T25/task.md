---
status: in review
priority: P1
complexity: 1
readiness: 100%
agent: Grok Bot
---

# T25. Shared native metadata compiles (issue #18)

Not in the README's task list; it takes the next free id. Fixes https://github.com/pyrlyn/kwa/issues/18.

At main 0e1977c, `./gradlew :runtime:compileNativeMainKotlinMetadata` fails because
`HostFileSystem.kt` in `nativeMain` converts the directory mode to `mode_t`, which is 16 bits on
macOS and 32 bits on Linux. `./gradlew check` fails with it, and so does any consumer that depends on
KWA from a shared native source set (pyrlyn/cox works around it by depending on KWA only from
`macosArm64Main` and `linuxX64Main`).

Done means:

- `mkdir` goes through an `internal expect fun hostMakeDirectory` with actuals in `macosMain` and
  `linuxMain`, next to the existing `hostStat` helpers.
- `./gradlew :runtime:compileNativeMainKotlinMetadata` and `./gradlew check` pass on macOS arm64; the
  Linux x86_64 compilation still compiles.
- `docs/wasi.md` explains the rule for C types whose width differs between platforms.

## Execution plan

1. Reproduce the failure on main.
2. Move the conversion into the platform source sets.
3. Run the metadata compilation, `check`, the release link, the smoke checks, the official core
   tests and the WASI test suite.
