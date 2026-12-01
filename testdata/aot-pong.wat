;; Fixture for AotTest; see testdata/aot-ping.wat. Rebuild aot-pong.wasm with:
;;   wasm-tools parse testdata/aot-pong.wat -o testdata/aot-pong.wasm
(module
  (import "ping" "ping" (func $ping (param i32) (result i32)))
  (import "ping" "table" (table 1 funcref))
  (elem (i32.const 0) $pong)
  (func $pong (param i32) (result i32)
    local.get 0
    call $ping))
