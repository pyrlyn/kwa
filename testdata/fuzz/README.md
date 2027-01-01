# Modules that once failed the fuzzer

`scripts/fuzz.py` checks every `.wasm` file here before it generates new ones. When it reports a
difference, run it again with `--save DIR`, fix the defect, and copy the module from `DIR` to this
folder under a name that says what was wrong (`shr-u-by-32.wasm`). Keep the suffix `-damaged` of a
module that only tests the validator: such a file is not executed.

The folder holds no module yet: no run has found a difference.
