;; Fixture for `kwa run` in scripts/smoke.sh: a module without imports. Rebuild run.wasm with:
;;   wasm-tools parse testdata/run.wat -o testdata/run.wasm
(module
  (memory 1)
  (data (i32.const 0) "kwa")
  (func $fac (export "fac") (param i64) (result i64)
    local.get 0
    i64.eqz
    if (result i64)
      i64.const 1
    else
      local.get 0
      local.get 0
      i64.const 1
      i64.sub
      call $fac
      i64.mul
    end)
  (func (export "div") (param i32 i32) (result i32)
    local.get 0
    local.get 1
    i32.div_s)
  (func (export "swap") (param f64 f32) (result f32 f64)
    local.get 1
    local.get 0)
  (func (export "byte") (param i32) (result i32)
    local.get 0
    i32.load8_u))
