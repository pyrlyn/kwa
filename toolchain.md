# Toolchain

Programs and packages this project actually uses. The intended setup is described in the
README's [toolchain section](README.md#toolchain-setup); a tool gets a row here in the pull
request that starts using it.

## Programs

| Program | How to install | Why here | Source |
| --- | --- | --- | --- |
| JDK 21 (Temurin) | mise | Runs Gradle | https://github.com/adoptium/temurin-build |
| Gradle 9.7.1 | The committed wrapper (`./gradlew`); the version is pinned in `gradle/wrapper/gradle-wrapper.properties` | Build and test runner | https://github.com/gradle/gradle |
| Kotlin/Native compiler 2.4.21 | Downloaded by the Kotlin Gradle plugin into `~/.konan` on the first native build | Compiles `runtime` and `cli` to native code | https://github.com/JetBrains/kotlin |
| wasm-tools 1.263.0 | mise; in CI the `wasm-tools/setup` action | Converts the official `.wast` tests for `scripts/spec.py` and rebuilds `testdata/*.wasm` from its `.wat` source; not needed to build or to run the unit tests | https://github.com/bytecodealliance/wasm-tools |
| clang (Apple clang 21 locally; the runner image's in CI) | The Xcode command line tools on macOS; the distribution's package on Linux, preinstalled on the CI runners | Builds the native library of an AOT artifact from LLVM IR (`kwa compile`, the AOT tests, `spec.py --aot`); not needed to build KWA or to run an artifact. `KWA_CC` selects another one | https://github.com/llvm/llvm-project |
| Python 3 | mise; preinstalled on the CI runners | Runs `scripts/spec.py`; standard library only | https://github.com/python/cpython |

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
| `actions/setup-java` v6.3.0 | CI | https://github.com/actions/setup-java | Installs the JDK and caches Gradle downloads |
| `actions/cache` v6.1.0 | CI | https://github.com/actions/cache | Caches the Kotlin/Native compiler in `~/.konan` |
| `bytecodealliance/actions/wasm-tools/setup` v1.1.3 | CI | https://github.com/bytecodealliance/actions | Installs the pinned `wasm-tools` |

### Git submodules

| Package | Where | Source | Why here |
| --- | --- | --- | --- |
| `WebAssembly/spec` at tag `wg-2.0` | local (`third_party/spec`) | https://github.com/WebAssembly/spec | The official core tests, run by `scripts/spec.py` |
