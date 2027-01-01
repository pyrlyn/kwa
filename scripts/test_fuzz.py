"""Check how fuzz.py reads what the engines print, without running an engine."""

import argparse
import contextlib
import io
import math
import os
import pathlib
import random
import stat
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).parent))
import fuzz  # noqa: E402

WASMTIME_TRAP = "Error: failed to run\n\nCaused by:\n    0: failed to invoke `f`\n    2: wasm trap: {}\n"
CRASH = 139


class OutcomeTest(unittest.TestCase):
    def test_values_compare_by_bits(self):
        kwa = fuzz.kwa_outcome(0, "-1\n-0.0\nNaN\n1.0E10\n", "", ("i32", "f32", "f64", "f64"))
        wasmtime = fuzz.wasmtime_outcome(0, "4294967295\n-0\nNaN\n10000000000\n", "", ("i32", "f32", "f64", "f64"))
        self.assertEqual(kwa, wasmtime)
        self.assertTrue(fuzz.same(kwa, wasmtime))
        positive = fuzz.wasmtime_outcome(0, "-1 0 NaN 1e10", "", ("i32", "f32", "f64", "f64"))
        self.assertFalse(fuzz.same(kwa, positive), "0.0 and -0.0 have different bits")

    def test_infinities_read_alike(self):
        self.assertEqual(fuzz.returned("Infinity -Infinity", ("f32", "f64")), fuzz.returned("inf -inf", ("f32", "f64")))

    def test_traps_compare_by_reason(self):
        for kwa_text, wasmtime_text in (
            ("integer overflow", "integer overflow"),
            ("out of bounds table access", "undefined element: out of bounds table access"),
            ("undefined element", "undefined element: out of bounds table access"),
            ("uninitialized element 2", "uninitialized element"),
            ("unreachable", "wasm `unreachable` instruction executed"),
        ):
            kwa = fuzz.kwa_outcome(1, "", f"kwa: a.wasm: trap: {kwa_text}\n", ())
            wasmtime = fuzz.wasmtime_outcome(CRASH, "", WASMTIME_TRAP.format(wasmtime_text), ())
            self.assertEqual(kwa.kind, fuzz.TRAP)
            self.assertTrue(fuzz.same(kwa, wasmtime), kwa_text)
        other = fuzz.wasmtime_outcome(CRASH, "", WASMTIME_TRAP.format("integer divide by zero"), ())
        self.assertFalse(fuzz.same(kwa, other))

    def test_the_depth_of_recursion_is_up_to_the_engine(self):
        deep = fuzz.kwa_outcome(1, "", "kwa: a.wasm: trap: call stack exhausted: too deep\n", ())
        self.assertTrue(fuzz.same(deep, fuzz.Outcome(fuzz.VALUES, ())))

    def test_a_crash_is_never_the_same(self):
        for status in (CRASH, 1, "timeout"):
            crash = fuzz.kwa_outcome(status, "", "Uncaught Kotlin exception: kotlin.IndexOutOfBounds", ())
            self.assertEqual(crash.kind, fuzz.BROKEN)
            self.assertFalse(fuzz.same(crash, crash))
        self.assertEqual(fuzz.kwa_outcome(0, "1\n2\n", "", ("i32",)).kind, fuzz.BROKEN)

    def test_arguments_keep_their_value(self):
        for kind, values in fuzz.EDGES.items():
            for value in values:
                text = fuzz.argument(kind, value)
                expected = fuzz.bits(kind, "nan" if value != value else repr(value))
                self.assertEqual(fuzz.bits(kind, text), expected, f"{kind} {value}")
        self.assertEqual(fuzz.argument("f32", -math.inf), "-Infinity")


class ExpressionsTest(unittest.TestCase):
    def test_modules_repeat_and_use_every_numeric_instruction(self):
        text = "".join(fuzz.Expressions(random.Random(seed)).module() for seed in range(200))
        again = "".join(fuzz.Expressions(random.Random(seed)).module() for seed in range(200))
        self.assertEqual(text, again)
        missing = [name for names in fuzz.NUMERIC.values() for name, _ in names if f"({name} " not in text]
        self.assertEqual([], missing)


@unittest.skipIf(os.name == "nt", "the stand-ins are scripts with a #! line")
class RunTest(unittest.TestCase):
    """A whole run against small stand-ins for the three programs."""

    def run_with(self, kwa):
        with tempfile.TemporaryDirectory() as temporary:
            work = pathlib.Path(temporary)

            def program(name, body):
                path = work / name
                path.write_text(f"#!{sys.executable}\nimport sys\n{body}\n")
                path.chmod(path.stat().st_mode | stat.S_IXUSR)
                return str(path)

            tools = program("wasm-tools", "if '-o' in sys.argv: open(sys.argv[sys.argv.index('-o') + 1], 'wb').write(b'abcd')")
            wasmtime = program("wasmtime", "sys.exit('wasm trap: wasm `unreachable` instruction executed')")
            options = argparse.Namespace(kwa=program("kwa", kwa), wasmtime=wasmtime, wasm_tools=tools, save=str(work / "save"))
            with contextlib.redirect_stderr(io.StringIO()):
                fuzzer = fuzz.Fuzzer(options, work)
                fuzzer.one(seed=7, index=0)
            return fuzzer, sorted(path.name for path in (work / "save").glob("*"))

    def test_agreement_saves_nothing(self):
        fuzzer, saved = self.run_with("if sys.argv[1] == 'run': sys.exit('kwa: a.wasm: trap: unreachable')")
        self.assertEqual(([], []), (fuzzer.failures, saved))
        self.assertEqual(len(fuzz.SHAPE), fuzzer.counts["calls"])

    def test_a_difference_is_reported_and_saved(self):
        fuzzer, saved = self.run_with("if sys.argv[1] == 'run': sys.exit('kwa: a.wasm: trap: integer overflow')")
        self.assertEqual(len(fuzz.SHAPE), len(fuzzer.failures))
        self.assertEqual(["fuzz-7-0.txt", "fuzz-7-0.wasm"], saved)

    def test_a_crash_of_the_validator_is_reported(self):
        fuzzer, saved = self.run_with(
            "sys.exit('kwa: a.wasm: trap: unreachable' if sys.argv[1] == 'run' else 'Uncaught Kotlin exception')")
        self.assertEqual(1, len(fuzzer.failures))
        self.assertEqual(["fuzz-7-0-damaged.txt", "fuzz-7-0-damaged.wasm"], saved)


if __name__ == "__main__":
    unittest.main()
