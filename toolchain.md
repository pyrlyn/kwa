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
| wasm-tools | mise | Rebuilds `testdata/*.wasm` from its `.wat` source; not needed to build or test | https://github.com/bytecodealliance/wasm-tools |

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
