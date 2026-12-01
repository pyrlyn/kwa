#!/usr/bin/env python3
"""Run the official WASI tests (WebAssembly/wasi-testsuite, preview 1) through `kwa run`.

Every `.wasm` of third_party/wasi-testsuite/tests/<language>/testsuite/wasm32-wasip1 is a WASI
command. Its `.json` next to it, if there is one, gives the arguments (`args`), the environment
(`env`), a directory to preopen as `/` (`root`, relative to the suite), the expected exit status
(`exit_code`, 0 by default) and the expected standard output (`stdout`). This is the legacy test
format the official runner reads, and the runner's command line for Wasmtime is the model here:

    kwa run --env K=V --dir <suite>/<root>::/ <test.wasm> -- <args>

As the official runner does, files and directories whose name ends with `.cleanup` are removed
from the root before and after each test.

With `--reference wasmtime`, every test also runs under that engine with the same command line
(`wasmtime run --env K=V --dir ... <test.wasm> <args>`), and the report shows where the outcomes of
the two differ.

usage: scripts/wasi.py <path-to-kwa> [--reference WASMTIME] [name ...]
"""

import argparse
import json
import pathlib
import shutil
import subprocess
import sys

EXIT_OK = 0
EXIT_FAILURE = 1

ROOT = pathlib.Path(__file__).resolve().parent.parent
TESTSUITE = ROOT / "third_party" / "wasi-testsuite" / "tests"
SKIP_FILE = ROOT / "testdata" / "wasi-skip.txt"
VERSION = "wasm32-wasip1"
LANGUAGES = ("assemblyscript", "c", "rust")

# One test must finish within this many seconds; the slowest takes a few under the interpreter.
TEST_TIMEOUT_SECONDS = 300
CLEANUP_SUFFIX = ".cleanup"
GUEST_ROOT = "/"


def load_skips():
    skips = {}
    for line in SKIP_FILE.read_text().splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        name, _, reason = line.partition(" ")
        skips[name] = reason.strip()
    return skips


def cleanup(root):
    if root is None:
        return
    for path in sorted(root.glob("**/*" + CLEANUP_SUFFIX), reverse=True):
        if path.is_dir() and not path.is_symlink():
            shutil.rmtree(path)
        elif path.exists() or path.is_symlink():
            path.unlink()


def command(engine, is_kwa, wasm, config, suite):
    argv = [engine, "run"]
    for key, value in config.get("env", {}).items():
        argv += ["--env", f"{key}={value}"]
    root = config.get("root")
    if root:
        argv += ["--dir", f"{suite / root}::{GUEST_ROOT}"]
    argv.append(str(wasm))
    if is_kwa:
        argv.append("--")
    argv += config.get("args", [])
    return argv


def run_one(engine, is_kwa, wasm, config, suite):
    """Returns None if the test passed, or why it failed."""
    root = suite / config["root"] if config.get("root") else None
    cleanup(root)
    try:
        result = subprocess.run(
            command(engine, is_kwa, wasm, config, suite),
            capture_output=True,
            timeout=TEST_TIMEOUT_SECONDS,
            check=False,
        )
    except subprocess.TimeoutExpired:
        return f"timed out after {TEST_TIMEOUT_SECONDS} s"
    finally:
        cleanup(root)
    expected_status = config.get("exit_code", EXIT_OK)
    problems = []
    if result.returncode != expected_status:
        problems.append(f"exit status {result.returncode}, expected {expected_status}")
    expected_out = config.get("stdout")
    if expected_out is not None and result.stdout.decode(errors="replace") != expected_out:
        problems.append(f"stdout {result.stdout[:200]!r}, expected {expected_out[:200]!r}")
    if not problems:
        return None
    err = result.stderr.decode(errors="replace").strip().splitlines()
    if err:
        problems.append("stderr: " + " | ".join(err[-3:]))
    return "; ".join(problems)


def tests(names):
    for language in LANGUAGES:
        suite = TESTSUITE / language / "testsuite" / VERSION
        for wasm in sorted(suite.glob("*.wasm")):
            name = f"{language}/{wasm.stem}"
            if names and name not in names and wasm.stem not in names:
                continue
            config_file = wasm.with_suffix(".json")
            config = json.loads(config_file.read_text()) if config_file.exists() else {}
            yield name, wasm, config, suite


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("kwa")
    parser.add_argument("--reference", help="also run every test under this wasmtime and compare")
    parser.add_argument("names", nargs="*", help="run only these tests (<language>/<name> or <name>)")
    options = parser.parse_args()
    if not TESTSUITE.is_dir():
        print(f"{TESTSUITE} is missing: run `git submodule update --init`", file=sys.stderr)
        return EXIT_FAILURE
    kwa = str(pathlib.Path(options.kwa).resolve())
    skips = load_skips()
    seen = set()
    passed = failed = skipped = 0
    unexpected = []
    differences = []
    for name, wasm, config, suite in tests(options.names):
        seen.add(name)
        if name in skips:
            skipped += 1
            print(f"SKIP {name}: {skips[name]}")
            continue
        failure = run_one(kwa, True, wasm, config, suite)
        if options.reference:
            reference = run_one(options.reference, False, wasm, config, suite)
            if (failure is None) != (reference is None):
                differences.append(f"{name}: kwa {'passes' if failure is None else 'fails'}, "
                                   f"reference {'passes' if reference is None else 'fails: ' + reference}")
        if failure is None:
            passed += 1
            print(f"ok   {name}")
        else:
            failed += 1
            unexpected.append(f"{name}: {failure}")
            print(f"FAIL {name}: {failure}")
    stale = sorted(set(skips) - seen) if not options.names else []
    for name in stale:
        unexpected.append(f"{name}: in {SKIP_FILE.name} but there is no such test")
    print()
    print(f"{passed} passed, {failed} failed, {skipped} skipped")
    if options.reference:
        print(f"differences from {options.reference}: {len(differences)}")
        for line in differences:
            print(f"  {line}")
    if unexpected:
        print(f"{len(unexpected)} problem(s):")
        for line in unexpected:
            print(f"  {line}")
        return EXIT_FAILURE
    return EXIT_OK


if __name__ == "__main__":
    sys.exit(main())
