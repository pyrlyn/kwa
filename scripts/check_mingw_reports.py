"""Fail CI unless Gradle recorded a real, successful MinGW runtime test run."""

import argparse
from pathlib import Path
from xml.etree import ElementTree as ET

TARGET_PREFIX = "mingwX64Test."
REQUIRED_SUITES = {
    "kwa.execution.InterpreterTest",
    "kwa.execution.aot.WindowsAotTest",
    "kwa.wasi.WasiCommandTest",
    "kwa.wasi.WindowsHostSystemTest",
}


def verify(directory: Path) -> int:
    reports = sorted(directory.glob("TEST-*.xml"))
    if not reports:
        raise ValueError(f"no Gradle test XML in {directory}; mingwX64Test may have been skipped")

    total = 0
    suites = set()
    for report in reports:
        try:
            suite = ET.parse(report).getroot()
            if suite.tag != "testsuite":
                raise ValueError("expected a Gradle testsuite")
            tests = suite.findall("testcase")
            if int(suite.attrib["tests"]) != len(tests) or not tests:
                raise ValueError("empty or incomplete testcase list")
            if any(int(suite.attrib[key]) != 0 for key in ("failures", "errors", "skipped")):
                raise ValueError("failures, errors or skipped tests were reported")
            for test in tests:
                if any(test.find(tag) is not None for tag in ("failure", "error", "skipped")):
                    raise ValueError("a testcase failed, errored or was skipped")
                name = test.attrib["classname"]
                if not name.startswith(TARGET_PREFIX):
                    raise ValueError(f"not a MinGW runtime testcase: {name}")
                suites.add(name.removeprefix(TARGET_PREFIX))
            total += len(tests)
        except (ET.ParseError, KeyError, ValueError) as failure:
            raise ValueError(f"{report.name}: {failure}") from failure

    missing = REQUIRED_SUITES - suites
    if missing:
        raise ValueError("missing native runtime test suites: " + ", ".join(sorted(missing)))
    return total


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    try:
        total = verify(args.directory)
    except (OSError, ValueError) as failure:
        parser.exit(1, f"MinGW test evidence missing or invalid: {failure}\n")
    print(f"MinGW native runtime: {total} tests passed (no failures, errors or skips).")


if __name__ == "__main__":
    main()
