#!/usr/bin/env python3
"""Run the official WebAssembly core tests through `kwa validate`.

Each `.wast` script of third_party/spec/test/core is converted with `wasm-tools json-from-wast`
into its modules and a list of commands. This runner checks the commands that are about decoding
and validation:

    module, assert_unlinkable, assert_uninstantiable   the module must be valid
    assert_invalid                                     the decoder accepts it, the validator rejects it
    assert_malformed (binary)                          the decoder rejects it

Text-format `assert_malformed` modules need a text parser, which kwa does not have, and the
commands that execute code (assert_return, assert_trap, ...) need an interpreter; both are counted
and reported, not run.

usage: scripts/spec.py <path-to-kwa> [--wasm-tools PATH] [--keep DIR] [name.wast ...]
"""

import argparse
import collections
import json
import pathlib
import shutil
import subprocess
import sys
import tempfile

EXIT_OK = 0
EXIT_FAILURE = 1

ROOT = pathlib.Path(__file__).resolve().parent.parent
SPEC_TESTS = ROOT / "third_party" / "spec" / "test" / "core"
SKIP_FILE = ROOT / "testdata" / "spec-skip.txt"

# Files per `kwa validate` call: few enough to stay far below the command-line length limit.
BATCH_SIZE = 200

VALID = "valid"
INVALID = "invalid"
MALFORMED = "malformed"
NO_VERDICT = "no verdict"

# What each checked command expects of its module.
EXPECTED = {
    "module": VALID,
    "assert_unlinkable": VALID,
    "assert_uninstantiable": VALID,
    "assert_invalid": INVALID,
    "assert_malformed": MALFORMED,
}

VALID_SUFFIX = ": valid"
ERROR_PREFIX = "kwa: "
ERROR_MARKERS = {": malformed module: ": MALFORMED, ": invalid module: ": INVALID}


class Skips:
    """Entries of the skip file: `<target> <reason>`, where the target is a directory (`simd/`),
    a script (`names.wast`) or one command of a script (`names.wast:12`, by its line)."""

    def __init__(self, path):
        self.reasons = {}
        self.used = set()
        for number, line in enumerate(path.read_text().splitlines(), start=1):
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            target, _, reason = line.partition(" ")
            if not reason.strip():
                sys.exit(f"{path}:{number}: a skip entry needs a reason")
            self.reasons[target] = reason.strip()

    def script(self, name):
        """The entry that skips the whole script `name`, or None."""
        for target in self.reasons:
            if target == name or (target.endswith("/") and name.startswith(target)):
                self.used.add(target)
                return target
        return None

    def command(self, name, line):
        target = f"{name}:{line}"
        if target in self.reasons:
            self.used.add(target)
            return target
        return None

    def unused(self):
        return sorted(set(self.reasons) - self.used)


Case = collections.namedtuple("Case", "script line command expected path text")


def convert(wasm_tools, script, out_dir):
    """Convert one .wast script; return its commands."""
    out_dir.mkdir(parents=True)
    json_path = out_dir / "commands.json"
    result = subprocess.run(
        [wasm_tools, "json-from-wast", str(script), "-o", str(json_path), "--wasm-dir", str(out_dir)],
        capture_output=True,
        text=True,
    )
    if result.returncode != 0:
        raise RuntimeError(result.stderr.strip() or f"wasm-tools exited with {result.returncode}")
    return json.loads(json_path.read_text())["commands"]


def verdicts(kwa, work, paths):
    """Run `kwa validate` over `paths` (relative to `work`) and return a verdict for each."""
    found = {}
    for start in range(0, len(paths), BATCH_SIZE):
        batch = paths[start:start + BATCH_SIZE]
        result = subprocess.run([kwa, "validate", *batch], cwd=work, capture_output=True, text=True, errors="replace")
        for line in result.stdout.splitlines():
            if line.endswith(VALID_SUFFIX):
                found[line[: -len(VALID_SUFFIX)]] = VALID
        for line in result.stderr.splitlines():
            if not line.startswith(ERROR_PREFIX):
                continue
            for marker, verdict in ERROR_MARKERS.items():
                path, separator, _ = line[len(ERROR_PREFIX):].partition(marker)
                if separator:
                    found[path] = verdict
    # A file without a line means the process died on it or before it.
    return {path: found.get(path, NO_VERDICT) for path in paths}


def main():
    parser = argparse.ArgumentParser(description="Run the WebAssembly core tests through `kwa validate`.")
    parser.add_argument("kwa", help="path to the kwa executable")
    parser.add_argument("--wasm-tools", default="wasm-tools", help="the wasm-tools executable (default: from PATH)")
    parser.add_argument("--keep", metavar="DIR", help="keep the converted modules in DIR (it must not exist)")
    parser.add_argument("scripts", nargs="*", help="scripts to run, relative to test/core (default: all)")
    args = parser.parse_args()

    kwa = pathlib.Path(args.kwa).resolve()
    if not kwa.is_file():
        sys.exit(f"{kwa}: no such executable")
    if not SPEC_TESTS.is_dir():
        sys.exit(f"{SPEC_TESTS} is missing; run: git submodule update --init")
    if shutil.which(args.wasm_tools) is None:
        sys.exit(f"{args.wasm_tools}: not found; install wasm-tools or name it with --wasm-tools")

    skips = Skips(SKIP_FILE)
    names = args.scripts or sorted(str(path.relative_to(SPEC_TESTS)) for path in SPEC_TESTS.rglob("*.wast"))

    with tempfile.TemporaryDirectory() as temporary:
        work = pathlib.Path(args.keep).resolve() if args.keep else pathlib.Path(temporary)
        cases, counts, problems = [], collections.Counter(), []
        for name in names:
            if skips.script(name):
                counts["scripts skipped"] += 1
                continue
            script_dir = pathlib.Path(name).with_suffix("")
            try:
                commands = convert(args.wasm_tools, SPEC_TESTS / name, work / script_dir)
            except (RuntimeError, OSError) as failure:
                problems.append(f"{name}: cannot convert: {failure}")
                continue
            counts["scripts run"] += 1
            for command in commands:
                kind = command["type"]
                if kind not in EXPECTED:
                    counts["not run: needs execution"] += 1
                elif skips.command(name, command["line"]):
                    counts["commands skipped"] += 1
                elif "binary_filename" not in command and command.get("module_type") != "binary":
                    counts["not run: text format"] += 1
                else:
                    filename = command.get("binary_filename", command["filename"])
                    path = str(script_dir / filename)
                    cases.append(Case(name, command["line"], kind, EXPECTED[kind], path, command.get("text", "")))

        actual = verdicts(str(kwa), work, [case.path for case in cases])
        for case in cases:
            verdict = actual[case.path]
            if verdict == case.expected:
                counts[f"passed: {case.command}"] += 1
            else:
                counts["failed"] += 1
                reason = f' ("{case.text}")' if case.text else ""
                problems.append(
                    f"{case.script}:{case.line}: {case.command}{reason}: expected {case.expected}, got {verdict}"
                    f" [{case.path}]"
                )

    # Only a full run can tell that a skip entry no longer matches anything.
    if not args.scripts:
        problems += [f"{SKIP_FILE.name}: `{target}` matches nothing; remove it" for target in skips.unused()]

    for problem in problems:
        print(f"FAIL {problem}", file=sys.stderr)
    for label in sorted(counts):
        print(f"{counts[label]:6} {label}")
    if problems:
        print(f"spec: {len(problems)} problem(s)", file=sys.stderr)
        return EXIT_FAILURE
    print("spec: ok")
    return EXIT_OK


if __name__ == "__main__":
    sys.exit(main())
