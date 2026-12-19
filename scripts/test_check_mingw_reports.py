"""Exercise the report gate as GitHub Actions invokes it."""

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET

SCRIPT = Path(__file__).with_name("check_mingw_reports.py")
WINDOWS_SUITES = (
    "mingwX64Test.kwa.execution.InterpreterTest",
    "mingwX64Test.kwa.wasi.WasiCommandTest",
    "mingwX64Test.kwa.execution.aot.WindowsAotTest",
    "mingwX64Test.kwa.wasi.WindowsHostSystemTest",
)


class MingwReportsTest(unittest.TestCase):
    def run_gate(self, directory):
        return subprocess.run(
            [sys.executable, str(SCRIPT), str(directory)], capture_output=True, text=True
        )

    def write_suite(self, directory, classname, *, count=1, outcome=None):
        counters = {key: str(int(outcome == key)) for key in ("skipped", "failures", "errors")}
        suite = ET.Element("testsuite", name=classname, tests=str(count), **counters)
        for index in range(count):
            case = ET.SubElement(suite, "testcase", name=f"check{index}[mingwX64]", classname=classname)
            if outcome:
                ET.SubElement(case, {"skipped": "skipped", "failures": "failure", "errors": "error"}[outcome])
        ET.ElementTree(suite).write(directory / f"TEST-{classname}.xml", encoding="utf-8")

    def test_verified_native_suites_pass(self):
        with tempfile.TemporaryDirectory(prefix="kwa reports ") as temp:
            directory = Path(temp)
            for suite in WINDOWS_SUITES:
                self.write_suite(directory, suite)
            result = self.run_gate(directory)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn("4 tests", result.stdout)

    def test_no_or_empty_reports_fail(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            self.assertNotEqual(self.run_gate(directory).returncode, 0)
            self.write_suite(directory, WINDOWS_SUITES[0], count=0)
            self.assertNotEqual(self.run_gate(directory).returncode, 0)

    def test_skips_failures_and_errors_fail_even_with_valid_sentinels(self):
        for outcome in ("skipped", "failures", "errors"):
            with self.subTest(outcome=outcome), tempfile.TemporaryDirectory() as temp:
                directory = Path(temp)
                for suite in WINDOWS_SUITES:
                    self.write_suite(directory, suite)
                self.write_suite(directory, "mingwX64Test.kwa.OtherTest", outcome=outcome)
                self.assertNotEqual(self.run_gate(directory).returncode, 0)

    def test_incomplete_or_non_windows_results_fail(self):
        for classes in (WINDOWS_SUITES[:-1], [s.replace("mingwX64Test", "linuxX64Test") for s in WINDOWS_SUITES]):
            with self.subTest(classes=classes), tempfile.TemporaryDirectory() as temp:
                directory = Path(temp)
                for suite in classes:
                    self.write_suite(directory, suite)
                self.assertNotEqual(self.run_gate(directory).returncode, 0)

    def test_malformed_or_falsely_positive_xml_fails(self):
        for xml in ("<testsuite", '<testsuite tests="1" failures="0" errors="0" skipped="0"/>'):
            with self.subTest(xml=xml), tempfile.TemporaryDirectory() as temp:
                directory = Path(temp)
                (directory / "TEST-incomplete.xml").write_text(xml, encoding="utf-8")
                self.assertNotEqual(self.run_gate(directory).returncode, 0)


if __name__ == "__main__":
    unittest.main()
