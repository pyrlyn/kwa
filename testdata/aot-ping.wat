;; Fixture for AotTest, with testdata/aot-pong.wat: recursion that alternates between the native
;; code of two instances. "ping" calls element 0 of its table, which the pong instance fills with a
;; function that calls "ping" again. Rebuild aot-ping.wasm with:
;;   wasm-tools parse testdata/aot-ping.wat -o testdata/aot-ping.wasm
(module
  (table (export "table") 1 funcref)
  (func (export "ping") (param i32) (result i32)
    local.get 0
    i32.eqz
    if (result i32)
      i32.const 0
    else
      local.get 0
      i32.const 1
      i32.sub
      i32.const 0
      call_indirect (param i32) (result i32)
      i32.const 1
      i32.add
    end))
