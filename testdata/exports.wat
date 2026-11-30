;; Fixture for scripts/smoke.sh and the CLI tests: one export of every kind, an import, and
;; element and data segments. Rebuild exports.wasm with:
;;   wasm-tools parse testdata/exports.wat -o testdata/exports.wasm
(module
  (import "env" "log" (func $log (param i32)))
  (memory (export "memory") 1 2)
  (table (export "table") 1 funcref)
  (global (export "counter") (mut i32) (i32.const 0))
  (global (export "answer") i64 (i64.const 42))
  (func (export "add") (param i32 i32) (result i32)
    local.get 0
    local.get 1
    i32.add)
  (func (export "swap") (param i32 i64) (result i64 i32)
    local.get 1
    local.get 0)
  (func (export "_start")
    i32.const 7
    call $log)
  (elem (i32.const 0) func 1)
  (data (i32.const 8) "kwa"))
