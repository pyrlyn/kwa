#!/usr/bin/env python3
"""Run the official WebAssembly core tests through `kwa validate` and `kwa script`.

Each `.wast` script of third_party/spec/test/core is converted with `wasm-tools json-from-wast`
into its modules and a list of commands. The scripts of the exception-handling proposal
(third_party/exception-handling) run too, as `proposals/exception-handling/<name>.wast`. The runner
checks them in two passes.

Decoding and validation, through `kwa validate`:

    module, assert_unlinkable, assert_uninstantiable   the module must be valid
    assert_invalid                                     the decoder accepts it, the validator rejects it
    assert_malformed (binary)                          the decoder rejects it

Execution, through `kwa script`: the commands of one script are written, in order, to a text file
(the format is described in cli/src/commonMain/kotlin/kwa/cli/Script.kt) and run in one process:

    module, register, action
    assert_return, assert_trap, assert_exhaustion, assert_exception
    assert_unlinkable, assert_uninstantiable

Text-format `assert_malformed` modules need a text parser, which kwa does not have; they are counted
and reported, not run. The pass and fail counts of the execution pass are printed per script.

With `--aot` every module of the execution pass is compiled ahead of time (`kwa script --aot`), so
the same commands check the native code of docs/aot.md; it needs clang, like `kwa compile`.

usage: scripts/spec.py <path-to-kwa> [--wasm-tools PATH] [--keep DIR] [--aot] [name.wast ...]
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

# Proposals newer than third_party/spec: where their tests are, and which scripts are about the
# proposal. The rest of a proposal's repository is a copy of the core tests.
PROPOSALS = {
    "proposals/exception-handling": (
        ROOT / "third_party" / "exception-handling" / "test" / "core",
        ("imports.wast", "tag.wast", "throw.wast", "throw_ref.wast", "try_table.wast"),
    ),
}

SKIP_FILE = ROOT / "testdata" / "spec-skip.txt"

# Files per `kwa validate` call: few enough to stay far below the command-line length limit.
BATCH_SIZE = 200

VALID = "valid"
INVALID = "invalid"
MALFORMED = "malformed"
NO_VERDICT = "no verdict"

# The commands `kwa script` runs, in the order of the script.
EXECUTED = (
    "module",
    "register",
    "action",
    "assert_return",
    "assert_trap",
    "assert_exhaustion",
    "assert_exception",
    "assert_unlinkable",
    "assert_uninstantiable",
)

# One script must finish within this many seconds; the slowest official one takes a few.
SCRIPT_TIMEOUT_SECONDS = 600

NONE = "-"
SCRIPT_FILE = "commands.kwa"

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


def script_path(name):
    """The file of the script `name`: a core test, or one of a proposal by its directory."""
    directory, _, script = name.rpartition("/")
    return PROPOSALS[directory][0] / script if directory in PROPOSALS else SPEC_TESTS / name


def all_scripts():
    core = [str(path.relative_to(SPEC_TESTS)) for path in SPEC_TESTS.rglob("*.wast")]
    return sorted(core + [f"{directory}/{script}" for directory, (_, scripts) in PROPOSALS.items() for script in scripts])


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


def hexed(text):
    """A name, path or message as `kwa script` takes it: hex-encoded UTF-8, `-` when absent."""
    return text.encode().hex() if text else NONE


def value(item):
    """`<type>:<bits>`; an expected reference without a value matches any non-null one.

    A vector is `v128:<lane type>:<bits>,<bits>,...`, lane 0 first."""
    if item["type"] == "v128":
        return f"v128:{item['lane_type']}:{','.join(item['value'])}"
    return f"{item['type']}:{item.get('value', '*')}"


def action_fields(action):
    fields = [action["type"], hexed(action.get("module")), hexed(action["field"])]
    if action["type"] == "invoke":
        fields += [value(argument) for argument in action.get("args", [])]
    return fields


def script_line(command, script_dir):
    """The `kwa script` line for one command, or None when it is not executed."""
    kind = command["type"]
    line = str(command["line"])

    def module_path():
        return hexed(str(script_dir / command.get("binary_filename", command["filename"])))

    if kind == "module":
        return ["module", line, hexed(command.get("name")), module_path()]
    if kind == "register":
        return ["register", line, hexed(command["as"]), hexed(command.get("name"))]
    if kind == "action":
        return ["action", line, *action_fields(command["action"])]
    if kind == "assert_return":
        return ["assert_return", line, *action_fields(command["action"]), "=", *map(value, command["expected"])]
    if kind == "assert_exception":
        return ["assert_exception", line, *action_fields(command["action"])]
    if kind in ("assert_trap", "assert_exhaustion"):
        if "action" not in command:  # a module whose instantiation traps
            return ["assert_uninstantiable", line, module_path(), hexed(command["text"])]
        return [kind, line, *action_fields(command["action"]), "=", hexed(command["text"])]
    if kind in ("assert_unlinkable", "assert_uninstantiable"):
        return [kind, line, module_path(), hexed(command["text"])]
    return None


def is_text_module(command):
    return "filename" in command and "binary_filename" not in command and command.get("module_type") == "text"


def execute(kwa, work, script_dir, lines, aot):
    """Run one script's commands; return {line: None if it passed, else the reason}."""
    script = work / script_dir / SCRIPT_FILE
    script.write_text("".join(" ".join(fields) + "\n" for fields in lines))
    expected = [fields[1] for fields in lines]
    try:
        result = subprocess.run(
            [kwa, "script", *(["--aot"] if aot else []), str(script)],
            cwd=work,
            capture_output=True,
            text=True,
            errors="replace",
            timeout=SCRIPT_TIMEOUT_SECONDS,
        )
    except subprocess.TimeoutExpired:
        return {line: f"no result: timed out after {SCRIPT_TIMEOUT_SECONDS} s" for line in expected}
    outcome = {}
    for output in result.stdout.splitlines():
        line, _, rest = output.partition(" ")
        status, _, reason = rest.partition(" ")
        outcome[line] = None if status == "ok" else (reason or status)
    # A command without a line means the process died on it or before it.
    died = f"no result: kwa exited with {result.returncode}: {result.stderr.strip()[-200:]}"
    return {line: outcome.get(line, died) for line in expected}


def main():
    parser = argparse.ArgumentParser(description="Run the WebAssembly core tests through `kwa validate`.")
    parser.add_argument("kwa", help="path to the kwa executable")
    parser.add_argument("--wasm-tools", default="wasm-tools", help="the wasm-tools executable (default: from PATH)")
    parser.add_argument("--keep", metavar="DIR", help="keep the converted modules in DIR (it must not exist)")
    parser.add_argument("--aot", action="store_true", help="compile every executed module ahead of time")
    parser.add_argument("scripts", nargs="*", help="scripts to run, by the names in the output (default: all)")
    args = parser.parse_args()

    kwa = pathlib.Path(args.kwa).resolve()
    if not kwa.is_file():
        sys.exit(f"{kwa}: no such executable")
    for tests in (SPEC_TESTS, *(directory for directory, _ in PROPOSALS.values())):
        if not tests.is_dir():
            sys.exit(f"{tests} is missing; run: git submodule update --init")
    if shutil.which(args.wasm_tools) is None:
        sys.exit(f"{args.wasm_tools}: not found; install wasm-tools or name it with --wasm-tools")

    skips = Skips(SKIP_FILE)
    names = args.scripts or all_scripts()

    with tempfile.TemporaryDirectory() as temporary:
        work = pathlib.Path(args.keep).resolve() if args.keep else pathlib.Path(temporary)
        cases, counts, problems = [], collections.Counter(), []
        per_script = {}
        for name in names:
            if skips.script(name):
                counts["scripts skipped"] += 1
                continue
            script_dir = pathlib.Path(name).with_suffix("")
            try:
                commands = convert(args.wasm_tools, script_path(name), work / script_dir)
            except (RuntimeError, OSError) as failure:
                problems.append(f"{name}: cannot convert: {failure}")
                continue
            counts["scripts run"] += 1
            executed = []
            for command in commands:
                kind = command["type"]
                skipped = skips.command(name, command["line"])
                if kind in EXECUTED and not skipped and not is_text_module(command):
                    fields = script_line(command, work / script_dir)
                    executed.append((kind, fields))
                if kind not in EXPECTED:
                    if kind not in EXECUTED:
                        counts[f"not run: {kind}"] += 1
                    elif skipped:
                        counts["commands skipped"] += 1
                elif skipped:
                    counts["commands skipped"] += 1
                elif "binary_filename" not in command and command.get("module_type") != "binary":
                    counts["not run: text format"] += 1
                else:
                    filename = command.get("binary_filename", command["filename"])
                    path = str(script_dir / filename)
                    cases.append(Case(name, command["line"], kind, EXPECTED[kind], path, command.get("text", "")))

            if executed:
                outcome = execute(str(kwa), work, script_dir, [fields for _, fields in executed], args.aot)
                passed = failed = 0
                for kind, fields in executed:
                    reason = outcome[fields[1]]
                    if reason is None:
                        passed += 1
                        counts[f"executed: {kind}"] += 1
                    else:
                        failed += 1
                        counts["failed"] += 1
                        problems.append(f"{name}:{fields[1]}: {kind}: {reason}")
                per_script[name] = (passed, failed)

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
    if per_script:
        print("execution, per script: passed failed script")
        for name in sorted(per_script):
            passed, failed = per_script[name]
            print(f"{passed:6} {failed:6} {name}")
    for label in sorted(counts):
        print(f"{counts[label]:6} {label}")
    if problems:
        print(f"spec: {len(problems)} problem(s)", file=sys.stderr)
        return EXIT_FAILURE
    print("spec: ok")
    return EXIT_OK


if __name__ == "__main__":
    sys.exit(main())
