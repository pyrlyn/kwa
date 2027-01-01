package ci

import (
	"github.com/pyrlyn/ci/pipeline"
	shared "github.com/pyrlyn/ci/steps"
)

// KWA: build, unit tests, the CLI smoke test, the official core tests and the WASI tests.
// Linux x86_64 is the gate. When it is green, macOS arm64 (the full suite), Windows x86_64 and
// SonarQube Cloud (sonar.yml) run in parallel. Windows checks the pinned tools and the Python
// runners and runs the MinGW runtime tests; it does not build the kwa CLI.
//
// Order: the syntax check of the Python test runners, then Linux, then the rest. A failed job stops
// the rest.
// A pull request starts CI once, when it is opened or marked ready for review; drafts and later
// pushes start nothing. Comment `/ci` or `run ci` on the pull request to run it for the last commit
// (ci-command.yml). GitHub does not count such a run on the pull request, so `manual-result` copies
// its result to the commit.
workflows: ci: {
	name: "ci"
	on: {
		pull_request: types: pipeline.#PullRequestTypes
		push: branches:      ["main"]
		workflow_dispatch: null
	}
	// A pull request and the manual runs on its branch share a group, so a new run replaces the old one.
	concurrency: pipeline.#Concurrency & {#push: "ref"}
	permissions: contents: "read"
	jobs: {
		workflows: pipeline.#Generated & {#stopRun: true}
		scripts: {
			name:              "scripts"
			if:                pipeline.#NotDraft
			"runs-on":         "ubuntu-24.04"
			"timeout-minutes": 10
			steps: [{
				uses: shared.#Actions.checkout.ref
				with: "persist-credentials": false
			}, {
				uses: shared.#Actions.mise.ref
				with: version: "2026.12.15"
			}, {
				name: "Syntax-check the Python test runners"
				run:  "mise run check-scripts"
			}]
		}
		linuxX64: {
			name:              "linuxX64"
			needs:             ["workflows", "scripts"]
			"runs-on":         "ubuntu-26.04"
			"timeout-minutes": 45
			steps: [{
				uses: shared.#Actions.checkout.ref
				with: {
					// third_party/spec and third_party/wasi-testsuite: the official tests, pinned by the
					// submodule commits.
					submodules: true
				}
			}, {
				// Installs the versions in mise.toml (JDK, Python, wasm-tools, wasmtime) and puts them on PATH.
				uses: shared.#Actions.mise.ref
				with: version: "2026.12.15"
			}, {
				uses: shared.#Actions.cache.ref
				with: {
					path: "~/.gradle/caches"
					key:  "gradle-${{ runner.os }}-${{ runner.arch }}-${{ hashFiles('**/*.gradle.kts', 'gradle/wrapper/gradle-wrapper.properties') }}"
				}
			}, {
				// The Kotlin/Native compiler and its LLVM toolchain are downloaded here on first use; they
				// change only with the Kotlin version, which is pinned in build.gradle.kts.
				uses: shared.#Actions.cache.ref
				with: {
					path: "~/.konan"
					key:  "konan-${{ runner.os }}-${{ runner.arch }}-${{ hashFiles('build.gradle.kts') }}"
				}
			}, {
				// Ahead-of-time compilation (docs/aot.md) builds native code with the clang that the runner
				// image provides (the distribution's on Linux, Xcode's on macOS); the AOT tests need it.
				// clang is not a mise tool, because a version-manager shim changes compile time and the
				// AOT contract is the platform compiler (docs/aot.md, KWA_CC).
				name: "Show the C compiler"
				run:  "mise exec -- clang --version"
			}, {
				name: "Build and test"
				run:  "mise run build-linux"
			}, {
				name: "Smoke test the executable"
				run:  "mise run smoke -- cli/build/bin/linuxX64/releaseExecutable/kwa.kexe"
			}, {
				name: "Official core tests"
				run:  "mise run spec -- cli/build/bin/linuxX64/releaseExecutable/kwa.kexe"
			}, {
				name: "Official core tests, compiled ahead of time"
				run:  "mise run spec-aot -- cli/build/bin/linuxX64/releaseExecutable/kwa.kexe"
			}, {
				name: "WASI tests"
				run:  "mise run wasi -- cli/build/bin/linuxX64/releaseExecutable/kwa.kexe"
			}, {
				name: "WASI guest against wasmtime"
				run:  "mise run wasi-guests -- cli/build/bin/linuxX64/releaseExecutable/kwa.kexe"
			}, {
				// At most two minutes, and always the same modules, so that a pull request fails only for
				// its own change.
				name: "Generated modules against wasmtime"
				run:  "mise run fuzz -- cli/build/bin/linuxX64/releaseExecutable/kwa.kexe"
			}]
		}
		macosArm64: {
			name:              "macosArm64"
			needs:             "linuxX64"
			"runs-on":         "macos-26"
			"timeout-minutes": 45
			permissions: {
				contents: "read"
				actions:  "write" // stop the run when this job fails
			}
			steps: [{
				uses: shared.#Actions.checkout.ref
				with: {
					// third_party/spec and third_party/wasi-testsuite: the official tests, pinned by the
					// submodule commits.
					submodules: true
				}
			}, {
				uses: shared.#Actions.mise.ref
				with: version: "2026.12.15"
			}, {
				uses: shared.#Actions.cache.ref
				with: {
					path: "~/.gradle/caches"
					key:  "gradle-${{ runner.os }}-${{ runner.arch }}-${{ hashFiles('**/*.gradle.kts', 'gradle/wrapper/gradle-wrapper.properties') }}"
				}
			}, {
				uses: shared.#Actions.cache.ref
				with: {
					path: "~/.konan"
					key:  "konan-${{ runner.os }}-${{ runner.arch }}-${{ hashFiles('build.gradle.kts') }}"
				}
			}, {
				name: "Show the C compiler"
				run:  "mise exec -- clang --version"
			}, {
				name: "Build and test"
				run:  "mise run build-macos"
			}, {
				name: "Smoke test the executable"
				run:  "mise run smoke -- cli/build/bin/macosArm64/releaseExecutable/kwa.kexe"
			}, {
				name: "Official core tests"
				run:  "mise run spec -- cli/build/bin/macosArm64/releaseExecutable/kwa.kexe"
			}, {
				name: "Official core tests, compiled ahead of time"
				run:  "mise run spec-aot -- cli/build/bin/macosArm64/releaseExecutable/kwa.kexe"
			}, {
				name: "WASI tests"
				run:  "mise run wasi -- cli/build/bin/macosArm64/releaseExecutable/kwa.kexe"
			}, {
				name: "WASI guest against wasmtime"
				run:  "mise run wasi-guests -- cli/build/bin/macosArm64/releaseExecutable/kwa.kexe"
			}, {
				if:   "failure()"
				uses: pipeline.#Uses.stopRun
			}]
		}
		windowsX64: {
			name:              "windowsX64"
			needs:             "linuxX64"
			"runs-on":         "windows-2025"
			"timeout-minutes": 15
			permissions: {
				contents: "read"
				actions:  "write" // stop the run when this job fails
			}
			steps: [{
				uses: shared.#Actions.checkout.ref
			}, {
				uses: shared.#Actions.mise.ref
				with: version: "2026.12.15"
			}, {
				name:  "Show the pinned tools"
				shell: "bash"
				run: """
					mise exec -- java -version
					mise exec -- python3 --version
					mise exec -- wasm-tools --version
					mise exec -- wasmtime --version

					"""
			}, {
				name:  "Syntax-check the Python test runners"
				shell: "bash"
				run:   "mise run check-scripts"
			}, {
				name:  "Run native Windows runtime tests"
				shell: "pwsh"
				run: """
					$results = 'runtime/build/test-results/mingwX64Test'
					if (Test-Path -LiteralPath $results) {
					  Remove-Item -LiteralPath $results -Recurse -Force -ErrorAction Stop
					}
					mise exec -- cmd.exe /d /c gradlew.bat :runtime:mingwX64Test --console=plain --rerun-tasks --no-build-cache

					"""
			}, {
				name:  "Verify native Windows runtime test results"
				shell: "pwsh"
				run: """
					mise exec -- python3 -m unittest discover -s scripts -p test_check_mingw_reports.py
					if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
					mise exec -- python3 scripts/check_mingw_reports.py runtime/build/test-results/mingwX64Test

					"""
			}, {
				if:   "failure()"
				uses: pipeline.#Uses.stopRun
			}]
		}
		sonar: {
			needs: "linuxX64"
			permissions: contents: "read"
			uses: "./.github/workflows/sonar.yml"
			secrets: SONAR_TOKEN: "${{ secrets.SONAR_TOKEN }}"
		}
		"manual-result": pipeline.#ManualResult & {needs: ["workflows", "scripts", "linuxX64", "macosArm64", "windowsX64", "sonar"]}
	}
}
