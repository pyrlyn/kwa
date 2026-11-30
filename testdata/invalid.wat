;; Fixture for scripts/smoke.sh: a well-formed module that is not valid, because the function
;; promises an i32 and leaves nothing on the stack. Rebuild invalid.wasm with:
;;   wasm-tools parse testdata/invalid.wat -o testdata/invalid.wasm
(module
  (func (result i32)))
