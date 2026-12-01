;; Benchmark module for docs/execution.md#speed: a call-heavy and a loop-heavy export, no imports.
;; Rebuild bench.wasm with:
;;   wasm-tools parse testdata/bench.wat -o testdata/bench.wasm
(module
  ;; fib(n) = n < 2 ? n : fib(n - 1) + fib(n - 2)
  (func $fib (export "fib") (param i32) (result i32)
    local.get 0 i32.const 2 i32.lt_s
    if (result i32) local.get 0
    else local.get 0 i32.const 1 i32.sub call $fib local.get 0 i32.const 2 i32.sub call $fib i32.add end)
  ;; while (n != 0) { sum += n; n -= 1 }: 12 Wasm instructions per iteration.
  (func (export "loop") (param i32) (result i32) (local i32)
    block loop
      local.get 0 i32.eqz br_if 1
      local.get 1 local.get 0 i32.add local.set 1
      local.get 0 i32.const 1 i32.sub local.set 0
      br 0
    end end
    local.get 1))
