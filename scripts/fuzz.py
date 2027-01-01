#!/usr/bin/env python3
"""Compare KWA with Wasmtime on generated modules.

Two of three modules come from `wasm-tools smith`, which turns random bytes into a valid module whose
exports have fixed names and types (SHAPE). The third one computes random expressions. Every call goes to a fresh process of each engine, and both must return the same values or
trap for the same reason. Each module is also damaged in a few bytes; then `kwa validate` and
`wasm-tools validate` must agree whether it is valid. A crash, a hang or any other message of kwa is a
failure too.

The run depends only on the seed, so a failure repeats. Failing modules are written to the directory
of --save with the command that shows the difference. Put such a module into testdata/fuzz, and every
later run checks it first.

usage: scripts/fuzz.py <path-to-kwa> [--seed N] [--count N] [--seconds N] [--save DIR]
"""

import argparse
import collections
import math
import pathlib
import random
import re
import struct
import subprocess
import sys
import tempfile
import time

EXIT_OK = 0
EXIT_FAILURE = 1

ROOT = pathlib.Path(__file__).resolve().parent.parent
CORPUS = ROOT / "testdata" / "fuzz"

# The functions every module exports, by name: parameter and result types. Both lists are numeric,
# because the command lines of the engines take and print only numbers.
SHAPE = {
    "ints": (("i32", "i32"), ("i32",)),
    "longs": (("i64", "i32"), ("i64",)),
    "floats": (("f32", "f32"), ("f32",)),
    "doubles": (("f64", "i64"), ("f64",)),
    "mixed": (("i32", "i64", "f32", "f64"), ("f64", "f32", "i64", "i32")),
    "none": ((), ("i32",)),
}

# What the generator may use: WebAssembly 2.0 without SIMD, no imports, small memories and tables.
# NaNs are canonical, as the specification lets engines choose their bits.
GENERATOR_OPTIONS = {
    "max-imports": 0,
    "max-memories": 1,
    "max-memory32-bytes": 1 << 20,
    "memory-max-size-required": "true",
    "max-tables": 3,
    "max-table-elements": 1000,
    "table-max-size-required": "true",
    "canonicalize-nans": "true",
    "generate-custom-sections": "false",
    "simd-enabled": "false",
    "relaxed-simd-enabled": "false",
    "gc-enabled": "false",
    "exceptions-enabled": "false",
    "tail-call-enabled": "false",
    "threads-enabled": "false",
    "shared-everything-threads-enabled": "false",
    "memory64-enabled": "false",
    "custom-page-sizes-enabled": "false",
    "wide-arithmetic-enabled": "false",
    "extended-const-enabled": "false",
    "compact-imports-enabled": "false",
}
VALIDATED_FEATURES = "wasm2,-simd"

# Loop iterations and calls before a generated module stops itself with `unreachable`.
GUEST_FUEL = 1000
MIN_INPUT_BYTES = 200
MAX_INPUT_BYTES = 12000
MAX_DAMAGED_BYTES = 3
CALL_TIMEOUT_SECONDS = 30
DEFAULT_COUNT = 300
DEFAULT_SECONDS = 120

EDGES = {
    "i32": (0, 1, -1, 2, 31, 32, 65535, 65536, 2**31 - 1, -(2**31)),
    "i64": (0, 1, -1, 63, 64, 2**32, 2**63 - 1, -(2**63)),
    "f32": (0.0, -0.0, 1.0, -1.5, 2147483648.0, 1e-45, math.inf, -math.inf, math.nan),
    "f64": (0.0, -0.0, 1.0, -1.5, 9223372036854775808.0, 5e-324, math.inf, -math.inf, math.nan),
}

VALUES = "values"
TRAP = "trap"
REFUSED = "refused"
BROKEN = "broken"
Outcome = collections.namedtuple("Outcome", "kind detail")

# Wasmtime has one reason for an index past a table, "undefined element: out of bounds table access",
# whether the instruction is call_indirect or table.get; KWA tells them apart, as the official tests do.
UNDEFINED_ELEMENT = "undefined element"
TABLE_BOUNDS = "out of bounds table access"

# Trap reasons as the official tests word them; both engines print these words.
TRAPS = (
    "unreachable",
    "integer divide by zero",
    "integer overflow",
    "invalid conversion to integer",
    "out of bounds memory access",
    TABLE_BOUNDS,
    UNDEFINED_ELEMENT,
    "uninitialized element",
    "indirect call type mismatch",
    "call stack exhausted",
)
EXHAUSTED = Outcome(TRAP, "call stack exhausted")
KWA_TRAP = re.compile(r"^kwa: .*?: trap: (.*)$", re.MULTILINE)
WASMTIME_TRAP = re.compile(r"wasm trap: (.*)$", re.MULTILINE)
KWA_REFUSAL = re.compile(r"^kwa: .*?: ((?:malformed|invalid) module.*|cannot link.*)$", re.MULTILINE)

# wasm-tools has limits that the specification leaves to the implementation.
IMPLEMENTATION_LIMIT = re.compile(r"too many|too large|exceed|count is out of bounds|out of bounds: |limit")


def reason(message):
    """The trap reason in a message, or the message itself when it is not a known one."""
    known = next((trap for trap in TRAPS if trap in message), message)
    return TABLE_BOUNDS if known == UNDEFINED_ELEMENT else known


def bits(kind, text):
    """A printed number as its bits; every NaN is the same."""
    if kind in ("i32", "i64"):
        return int(text) % (1 << int(kind[1:]))
    number = float(text)
    if math.isnan(number):
        return "nan"
    return struct.pack("<f" if kind == "f32" else "<d", number)


def returned(text, results):
    """The values an engine printed, one per line."""
    lines = text.split()
    if len(lines) != len(results):
        return Outcome(BROKEN, f"printed {len(lines)} values, not {len(results)}: {text[:200]!r}")
    try:
        return Outcome(VALUES, tuple(bits(kind, line) for kind, line in zip(results, lines)))
    except ValueError as failure:
        return Outcome(BROKEN, f"printed something else: {failure}")


def kwa_outcome(status, out, err, results):
    """What `kwa run` did; anything but values, a trap or a refusal is a defect."""
    if status == 0:
        return returned(out, results)
    trap = KWA_TRAP.search(err)
    if status == EXIT_FAILURE and trap:
        return Outcome(TRAP, reason(trap[1]))
    refusal = KWA_REFUSAL.search(err)
    if status == EXIT_FAILURE and refusal:
        return Outcome(REFUSED, refusal[1])
    return Outcome(BROKEN, f"exit status {status}: {err.strip()[-300:]}")


def wasmtime_outcome(status, out, err, results):
    """What `wasmtime run --invoke` did."""
    if status == 0:
        return returned(out, results)
    trap = WASMTIME_TRAP.search(err)
    return Outcome(TRAP, reason(trap[1])) if trap else Outcome(REFUSED, err.strip()[-300:])


def same(kwa, wasmtime):
    """Whether the outcomes agree. How deep a guest may recurse is up to the engine."""
    if BROKEN in (kwa.kind, wasmtime.kind):
        return False
    return kwa == wasmtime or EXHAUSTED in (kwa, wasmtime)


def argument(kind, value):
    """A number as both command lines read it."""
    if isinstance(value, float) and math.isnan(value):
        return "NaN"
    if isinstance(value, float) and math.isinf(value):
        return "Infinity" if value > 0 else "-Infinity"
    return repr(struct.unpack("<f", struct.pack("<f", value))[0]) if kind == "f32" else repr(value)


class Engines:
    """The programs under comparison."""

    def __init__(self, options):
        self.kwa = str(pathlib.Path(options.kwa).resolve())
        self.wasmtime = options.wasmtime
        self.wasm_tools = options.wasm_tools

    def call_kwa(self, module, name, arguments):
        return [self.kwa, "run", str(module), name, *arguments]

    def call_wasmtime(self, module, name, arguments):
        return [self.wasmtime, "run", "--invoke", name, str(module), *arguments]


def execute(command, data=None):
    """Exit status, standard output and standard error; a hang counts as a status of its own."""
    try:
        done = subprocess.run(command, input=data, capture_output=True, timeout=CALL_TIMEOUT_SECONDS, check=False)
    except subprocess.TimeoutExpired:
        return "timeout", "", f"no result after {CALL_TIMEOUT_SECONDS} s"
    return done.returncode, done.stdout.decode(errors="replace"), done.stderr.decode(errors="replace")


def shape_text():
    """A module in text form with the exports of SHAPE; the generator copies names and types."""
    functions = []
    for name, (parameters, results) in SHAPE.items():
        types = "".join(f" (param {kind})" for kind in parameters) + "".join(f" (result {kind})" for kind in results)
        functions.append(f'  (func (export "{name}"){types} unreachable)')
    return "(module\n" + "\n".join(functions) + ")\n"


# The numeric instructions by result type: name and operand types. copysign and reinterpret are missing,
# because they show the sign and the bits of a NaN; `Expressions` uses them on parameters only.
INTEGER_BINARY = ("add sub mul and or xor shl shr_s shr_u rotl rotr div_s div_u rem_s rem_u").split()
INTEGER_UNARY = ("clz", "ctz", "popcnt", "extend8_s", "extend16_s")
INTEGER_COMPARE = ("eq ne lt_s lt_u gt_s gt_u le_s le_u ge_s ge_u").split()
FLOAT_BINARY = ("add", "sub", "mul", "div", "min", "max")
FLOAT_UNARY = ("abs", "neg", "sqrt", "ceil", "floor", "trunc", "nearest")
FLOAT_COMPARE = ("eq", "ne", "lt", "gt", "le", "ge")
INTEGERS = ("i32", "i64")
FLOATS = ("f32", "f64")
REINTERPRETED = {"i32": "f32", "i64": "f64", "f32": "i32", "f64": "i64"}
NARROW_ACCESS = {
    "i32": (("store8", "load8_s"), ("store8", "load8_u"), ("store16", "load16_s"), ("store16", "load16_u")),
    "i64": (("store8", "load8_s"), ("store16", "load16_u"), ("store32", "load32_s"), ("store32", "load32_u")),
}


def numeric_instructions():
    found = {kind: [] for kind in (*INTEGERS, *FLOATS)}
    for kind in INTEGERS:
        found[kind] += [(f"{kind}.{name}", (kind, kind)) for name in INTEGER_BINARY]
        found[kind] += [(f"{kind}.{name}", (kind,)) for name in INTEGER_UNARY]
        found["i32"] += [(f"{kind}.{name}", (kind, kind)) for name in INTEGER_COMPARE]
        found["i32"].append((f"{kind}.eqz", (kind,)))
    for kind in FLOATS:
        found[kind] += [(f"{kind}.{name}", (kind, kind)) for name in FLOAT_BINARY]
        found[kind] += [(f"{kind}.{name}", (kind,)) for name in FLOAT_UNARY]
        found["i32"] += [(f"{kind}.{name}", (kind, kind)) for name in FLOAT_COMPARE]
        for integer in INTEGERS:
            for sign in "su":
                found[kind].append((f"{kind}.convert_{integer}_{sign}", (integer,)))
                found[integer].append((f"{integer}.trunc_{kind}_{sign}", (kind,)))
                found[integer].append((f"{integer}.trunc_sat_{kind}_{sign}", (kind,)))
    found["i32"].append(("i32.wrap_i64", ("i64",)))
    found["i64"] += [("i64.extend_i32_s", ("i32",)), ("i64.extend_i32_u", ("i32",)), ("i64.extend32_s", ("i64",))]
    found["f32"].append(("f32.demote_f64", ("f64",)))
    found["f64"].append(("f64.promote_f32", ("f32",)))
    return found


NUMERIC = numeric_instructions()
MIN_DEPTH = 2
MAX_DEPTH = 5


class Expressions:
    """A module in text form whose functions compute one expression each.

    The result of a smith module rarely depends on what its instructions computed. Here it depends on
    every one of them, so a wrong instruction shows in the returned value.
    """

    def __init__(self, rng):
        self.rng = rng

    def module(self):
        functions = []
        for name, (parameters, results) in SHAPE.items():
            types = "".join(f" (param {kind})" for kind in parameters) + "".join(f" (result {kind})" for kind in results)
            body = "\n    ".join(self.tree(kind, parameters, self.rng.randint(MIN_DEPTH, MAX_DEPTH)) for kind in results)
            functions.append(f'  (func (export "{name}"){types}\n    {body})')
        return "(module\n  (memory 1 1)\n" + "\n".join(functions) + ")\n"

    def leaf(self, kind, parameters):
        known = [index for index, parameter in enumerate(parameters) if parameter == kind]
        if known and self.rng.random() < 0.7:
            return f"(local.get {self.rng.choice(known)})"
        value = self.rng.choice(EDGES[kind])
        text = {math.inf: "inf", -math.inf: "-inf"}.get(value, "nan" if value != value else repr(value))
        return f"({kind}.const {text})"

    def tree(self, kind, parameters, depth):
        if depth == 0:
            return self.leaf(kind, parameters)

        def inner(inner_kind):
            return self.tree(inner_kind, parameters, depth - 1)

        form = self.rng.randrange(12)
        if form == 0:
            return f"(select {inner(kind)} {inner(kind)} {inner('i32')})"
        if form == 1:
            return f"(if (result {kind}) {inner('i32')} (then {inner(kind)}) (else {inner(kind)}))"
        if form == 2:
            store, load = self.rng.choice((("store", "load"), *NARROW_ACCESS.get(kind, ())))
            address = f"offset={self.rng.randrange(64)} (i32.const {self.rng.randrange(64)})"
            return f"(block (result {kind}) ({kind}.{store} {address} {inner(kind)}) ({kind}.{load} {address}))"
        if form == 3:
            source = REINTERPRETED[kind]
            return f"({kind}.reinterpret_{source} {self.leaf(source, parameters)})"
        if form == 4 and kind in FLOATS:
            return f"({kind}.copysign {inner(kind)} {self.leaf(kind, parameters)})"
        name, operands = self.rng.choice(NUMERIC[kind])
        return f"({name} {' '.join(inner(operand) for operand in operands)})"


class Fuzzer:
    def __init__(self, options, work):
        self.engines = Engines(options)
        self.save = pathlib.Path(options.save) if options.save else None
        self.work = work
        self.counts = collections.Counter()
        self.failures = []
        self.shape = work / "shape.wasm"
        self.tool("parse", "-o", str(self.shape), data=shape_text().encode())

    def tool(self, *arguments, data=None):
        status, out, err = execute([self.engines.wasm_tools, *arguments], data)
        if status != 0:
            sys.exit(f"wasm-tools {arguments[0]}: {err.strip()}")
        return out

    def generate(self, seed_bytes, path, traps):
        options = [f"--{name}={value}" for name, value in GENERATOR_OPTIONS.items()]
        command = ["smith", "--exports", str(self.shape), "--ensure-termination", "--fuel", str(GUEST_FUEL)]
        command.append(f"--disallow-traps={'false' if traps else 'true'}")
        self.tool(*command, *options, "-o", str(path), data=seed_bytes)

    def fail(self, module, what, command):
        text = f"{module.name}: {what}"
        self.failures.append(text)
        print(f"FAIL {text}", file=sys.stderr)
        if self.save:
            self.save.mkdir(parents=True, exist_ok=True)
            (self.save / module.name).write_bytes(module.read_bytes())
            note = " ".join(["kwa", *command[1:]]).replace(str(module), module.name)
            (self.save / f"{module.stem}.txt").write_text(f"{what}\n{note}\n")

    def compare(self, module, name, rng):
        parameters, results = SHAPE[name]
        arguments = [argument(kind, rng.choice(EDGES[kind])) for kind in parameters]
        command = self.engines.call_kwa(module, name, arguments)
        kwa = kwa_outcome(*execute(command), results)
        wasmtime = wasmtime_outcome(*execute(self.engines.call_wasmtime(module, name, arguments)), results)
        self.counts["calls"] += 1
        self.counts[f"calls: {wasmtime.kind}"] += 1
        if wasmtime.kind == TRAP:
            self.counts[f"traps: {wasmtime.detail}"] += 1
        if not same(kwa, wasmtime):
            self.fail(module, f"{name}({', '.join(arguments)}): kwa {kwa.kind} {kwa.detail}, "
                              f"wasmtime {wasmtime.kind} {wasmtime.detail}", command)

    def compare_validation(self, module):
        """Both validators must give the same verdict on a damaged module."""
        command = [self.engines.kwa, "validate", str(module)]
        status, _, err = execute(command)
        expected, _, why = execute([self.engines.wasm_tools, "validate", "--features", VALIDATED_FEATURES, str(module)])
        self.counts["damaged modules"] += 1
        self.counts["damaged modules: still valid"] += expected == 0
        if status not in (0, EXIT_FAILURE) or (status == EXIT_FAILURE and not KWA_REFUSAL.search(err)):
            self.fail(module, f"validate: kwa stopped with {status}: {err.strip()[-300:]}", command)
        elif (status == 0) != (expected == 0) and not IMPLEMENTATION_LIMIT.search(why):
            verdict = "valid" if status == 0 else err.strip()
            self.fail(module, f"validate: kwa says {verdict}; wasm-tools says {why.strip() or 'valid'}", command)

    def check(self, module, rng):
        for name in SHAPE:
            self.compare(module, name, rng)

    def one(self, seed, index):
        rng = random.Random(f"{seed}:{index}")
        module = self.work / f"fuzz-{seed}-{index}.wasm"
        # Most free modules trap early, so the second kind is built to go on, and the third one to compute.
        kind = index % 3
        if kind == 2:
            self.tool("parse", "-o", str(module), data=Expressions(rng).module().encode())
        else:
            self.generate(rng.randbytes(rng.randint(MIN_INPUT_BYTES, MAX_INPUT_BYTES)), module, traps=kind == 0)
        self.check(module, rng)
        damaged = bytearray(module.read_bytes())
        for _ in range(rng.randint(1, MAX_DAMAGED_BYTES)):
            damaged[rng.randrange(len(damaged))] = rng.randrange(256)
        copy = self.work / f"fuzz-{seed}-{index}-damaged.wasm"
        copy.write_bytes(damaged)
        self.compare_validation(copy)
        module.unlink()
        copy.unlink()
        self.counts["modules"] += 1


def parse_arguments():
    parser = argparse.ArgumentParser(description="Compare KWA with Wasmtime on generated modules.")
    parser.add_argument("kwa", help="path to the kwa executable")
    parser.add_argument("--wasmtime", default="wasmtime", help="the reference engine (default: from PATH)")
    parser.add_argument("--wasm-tools", default="wasm-tools", help="the generator (default: from PATH)")
    parser.add_argument("--seed", type=int, default=0, help="which modules to generate (default: 0)")
    parser.add_argument("--count", type=int, default=DEFAULT_COUNT, help=f"modules (default: {DEFAULT_COUNT})")
    parser.add_argument("--seconds", type=int, default=DEFAULT_SECONDS,
                        help=f"start no further module after this time (default: {DEFAULT_SECONDS})")
    parser.add_argument("--save", metavar="DIR", help="write failing modules to DIR")
    return parser.parse_args()


def main():
    options = parse_arguments()
    with tempfile.TemporaryDirectory() as temporary:
        fuzzer = Fuzzer(options, pathlib.Path(temporary))
        for module in sorted(CORPUS.glob("*.wasm")):
            fuzzer.compare_validation(module)
            if module.stem.endswith("-damaged"):
                continue
            fuzzer.check(module, random.Random(module.name))
            fuzzer.counts["corpus modules"] += 1
        deadline = time.monotonic() + options.seconds
        for index in range(options.count):
            if time.monotonic() > deadline:
                print(f"fuzz: stopped after {options.seconds} s with {index} of {options.count} modules")
                break
            fuzzer.one(options.seed, index)
    for label in sorted(fuzzer.counts):
        print(f"{fuzzer.counts[label]:6} {label}")
    if fuzzer.failures:
        print(f"fuzz: {len(fuzzer.failures)} difference(s) with seed {options.seed}", file=sys.stderr)
        return EXIT_FAILURE
    if not fuzzer.counts["modules"]:
        print("fuzz: no module was generated", file=sys.stderr)
        return EXIT_FAILURE
    print("fuzz: ok")
    return EXIT_OK


if __name__ == "__main__":
    sys.exit(main())
