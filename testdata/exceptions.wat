;; Fixture for exceptions in scripts/smoke.sh and AotTest: `check` and `guard` stay in the
;; interpreter when the module is compiled ahead of time, `double` and `outer` become native code.
;; Rebuild exceptions.wasm with:
;;   wasm-tools parse testdata/exceptions.wat -o testdata/exceptions.wasm
(module
  (tag $negative (export "negative") (param i32))
  ;; Throws a negative number, returns any other.
  (func $check (param i32) (result i32)
    local.get 0
    i32.const 0
    i32.lt_s
    if
      local.get 0
      throw $negative
    end
    local.get 0)
  ;; Doubles a number that $check lets pass.
  (func $double (export "double") (param i32) (result i32)
    local.get 0
    call $check
    i32.const 2
    i32.mul)
  ;; The same, but a number that does not pass comes back as it is.
  (func $guard (export "guard") (param i32) (result i32)
    try_table (result i32) (catch $negative 0)
      local.get 0
      call $double
    end)
  (func (export "outer") (param i32) (result i32)
    local.get 0
    call $guard
    i32.const 1
    i32.add))
