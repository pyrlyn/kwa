# Toolchain

Programs and packages this project actually uses. The intended setup is described in the
README's [toolchain section](README.md#toolchain-setup); a tool gets a row here in the pull
request that starts using it. Versions of the installable tools are pinned in [`mise.toml`](mise.toml).
`mise install` in the repository root installs them; `mise run` runs the build and test tasks.

## Programs

| Program | How to install | Why here | Source |
| --- | --- | --- | --- |
| JDK 21 (Temurin 21.0.13.1+2) | mise | Runs Gradle | https://github.com/adoptium/temurin-build |
| Gradle 9.7.1 | The committed wrapper (`./gradlew`); the version is pinned in `gradle/wrapper/gradle-wrapper.properties` | Build and test runner | https://github.com/gradle/gradle |
| Kotlin/Native compiler 2.4.21 | Downloaded by the Kotlin Gradle plugin into `~/.konan` on the first native build | Compiles `runtime` and `cli` to native code | https://github.com/JetBrains/kotlin |
| Python 3.14.4 | mise | Runs `scripts/spec.py` and `scripts/wasi.py`; standard library only | https://github.com/python/cpython |
| wasm-tools 1.263.0 | mise | Converts the official `.wast` tests for `scripts/spec.py` and rebuilds `testdata/*.wasm` from its `.wat` source; not needed to build or to run the unit tests | https://github.com/bytecodealliance/wasm-tools |
| wasmtime 50.0.1 | mise | The reference engine of the WASI differential checks; not needed to build or to run the unit tests | https://github.com/bytecodealliance/wasmtime |
| clang (Apple clang 21 locally; the runner image's in CI) | The Xcode command line tools on macOS; the distribution's package on Linux, preinstalled on the CI runners | Builds the native library of an AOT artifact from LLVM IR (`kwa compile`, the AOT tests, `spec.py --aot`); not needed to build KWA or to run an artifact. `KWA_CC` selects another one. Not installed by mise: a version-manager shim changes compile time, and the AOT contract is the platform compiler | https://github.com/llvm/llvm-project |

## Packages

### Gradle

| Package | Where | Source | Why here |
| --- | --- | --- | --- |
| `org.jetbrains.kotlin.multiplatform` 2.4.21 (plugin) | local | https://github.com/JetBrains/kotlin | Kotlin/Native targets and the build and test tasks |
| `kotlin-test` (version follows the plugin) | local | https://github.com/JetBrains/kotlin/tree/master/libraries/kotlin.test | Unit tests |

### GitHub Actions

| Package | Where | Source | Why here |
| --- | --- | --- | --- |
| `actions/checkout` v7.0.1 | CI | https://github.com/actions/checkout | Checks the repository out |
| `jdx/mise-action` v5.4.0 | CI | https://github.com/jdx/mise-action | Installs mise and the tools in `mise.toml` |
| `actions/cache` v6.1.0 | CI | https://github.com/actions/cache | Caches Gradle downloads and the Kotlin/Native compiler in `~/.konan` |

### Git submodules

| Package | Where | Source | Why here |
| --- | --- | --- | --- |
| `WebAssembly/spec` at tag `wg-2.0` | local (`third_party/spec`) | https://github.com/WebAssembly/spec | The official core tests, run by `scripts/spec.py` |
| `WebAssembly/exception-handling` at commit `af287a73` | local (`third_party/exception-handling`) | https://github.com/WebAssembly/exception-handling | The official tests of the exception-handling proposal, run by `scripts/spec.py` |
| `WebAssembly/wasi-testsuite` at branch `prod/testsuite-base` | local (`third_party/wasi-testsuite`) | https://github.com/WebAssembly/wasi-testsuite | The official WASI preview 1 tests, run by `scripts/wasi.py` |
