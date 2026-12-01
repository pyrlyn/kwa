;; Fixture for the AOT tests (runtime/src/nativeTest/kotlin/kwa/execution/aot/AotTest.kt, which
;; embeds the binary as hex) and for scripts/smoke.sh. Every export runs once in the interpreter
;; and once as native code, and the results must agree. Rebuild aot.wasm with:
;;   wasm-tools parse testdata/aot.wat -o testdata/aot.wasm
(module
  (type $binary (func (param i32 i32) (result i32)))
  (import "host" "add" (func $host_add (type $binary)))
  (memory 1 3)
  (global $counter (mut i32) (i32.const 0))
  (global $scale f64 (f64.const 1.5))
  (table 6 funcref)
  (elem (i32.const 0) $add $sub $fib)
  (elem (i32.const 5) $countdown)
  (data (i32.const 16) "\01\02\03\04\05\06\07\08")

  (func $add (type $binary) local.get 0 local.get 1 i32.add)
  (func $sub (type $binary) local.get 0 local.get 1 i32.sub)

  (func $fib (export "fib") (param i32) (result i32)
    local.get 0
    i32.const 2
    i32.lt_s
    if (result i32)
      local.get 0
    else
      local.get 0
      i32.const 1
      i32.sub
      call $fib
      local.get 0
      i32.const 2
      i32.sub
      call $fib
      i32.add
    end)

  (func (export "fib64") (param i32) (result i64)
    (local $a i64) (local $b i64)
    i64.const 1
    local.set $b
    block
      loop
        local.get 0
        i32.eqz
        br_if 1
        local.get $a
        local.get $b
        i64.add
        local.get $b
        local.set $a
        local.set $b
        local.get 0
        i32.const 1
        i32.sub
        local.set 0
        br 0
      end
    end
    local.get $a)

  (func (export "count") (param i32) (result i32)
    (local i32)
    block
      loop
        local.get 0
        i32.eqz
        br_if 1
        local.get 1
        local.get 0
        i32.add
        local.set 1
        local.get 0
        i32.const 1
        i32.sub
        local.set 0
        br 0
      end
    end
    local.get 1)

  (func (export "div_s") (param i32 i32) (result i32) local.get 0 local.get 1 i32.div_s)
  (func (export "rem_s") (param i32 i32) (result i32) local.get 0 local.get 1 i32.rem_s)
  (func (export "div_u64") (param i64 i64) (result i64) local.get 0 local.get 1 i64.div_u)
  (func (export "bits") (param i32) (result i32)
    local.get 0 i32.clz
    local.get 0 i32.ctz i32.add
    local.get 0 i32.popcnt i32.add
    local.get 0 i32.const 5 i32.rotl i32.xor
    local.get 0 i32.const 33 i32.shr_u i32.add
    local.get 0 i32.extend8_s i32.add)
  (func (export "wide") (param i64) (result i64)
    local.get 0 i64.const 3 i64.mul
    local.get 0 i64.const 65 i64.shl i64.xor
    local.get 0 i64.const 7 i64.rotr i64.add
    local.get 0 i64.extend32_s i64.sub)
  (func (export "trunc") (param f64) (result i32) local.get 0 i32.trunc_f64_s)
  (func (export "trunc_u64") (param f32) (result i64) local.get 0 i64.trunc_f32_u)
  (func (export "trunc_sat") (param f64) (result i32) local.get 0 i32.trunc_sat_f64_u)
  (func (export "float") (param f32 f32) (result f32)
    local.get 0 local.get 1 f32.min
    local.get 0 local.get 1 f32.max f32.add
    local.get 0 f32.nearest f32.add
    local.get 1 f32.sqrt f32.add
    local.get 0 local.get 1 f32.copysign f32.mul)
  (func (export "double") (param f64 i64) (result f64)
    local.get 0 f64.floor
    local.get 1 f64.convert_i64_u f64.add
    global.get $scale f64.mul
    local.get 0 f64.neg f64.abs f64.sub
    local.get 0 f32.demote_f64 f64.promote_f32 f64.div)
  (func (export "compare") (param f64 f64) (result i32)
    local.get 0 local.get 1 f64.lt
    local.get 0 local.get 1 f64.ne i32.const 1 i32.shl i32.or
    local.get 0 local.get 1 f64.ge i32.const 2 i32.shl i32.or)

  (func (export "memory") (param i32) (result i64)
    local.get 0
    local.get 0
    i32.load8_u offset=16
    i32.const 100
    i32.add
    i32.store16 offset=32
    local.get 0
    i64.load offset=16
    local.get 0
    i32.load16_s offset=32
    i64.extend_i32_s
    i64.add)
  (func (export "grow") (param i32) (result i32)
    local.get 0
    memory.grow
    memory.size
    i32.const 16
    i32.shl
    i32.add)
  (func (export "bulk") (param i32) (result i32)
    i32.const 64
    local.get 0
    i32.const 8
    memory.fill
    i32.const 72
    i32.const 16
    i32.const 8
    memory.copy
    i32.const 64
    i32.load
    i32.const 76
    i32.load
    i32.add)
  (func (export "load") (param i32) (result i32) local.get 0 i32.load)

  (func (export "tick") (param i32) (result i32)
    global.get $counter
    local.get 0
    i32.add
    global.set $counter
    global.get $counter)

  (func (export "switch") (param i32) (result i32)
    block (result i32)
      block
        block
          block
            local.get 0
            br_table 0 1 2
          end
          i32.const 10
          br 2
        end
        i32.const 20
        br 1
      end
      i32.const 30
    end)

  (func (export "pair") (param i32) (result i32)
    local.get 0
    i32.const 1
    block (param i32 i32) (result i32 i32)
      i32.const 2
      i32.add
    end
    i32.mul
    local.get 0
    if (param i32) (result i32)
      i32.const 1
      i32.add
    end)

  (func (export "select") (param i32 i64 i64) (result i64)
    local.get 1 local.get 2 local.get 0 select)

  (func (export "indirect") (param i32 i32 i32) (result i32)
    local.get 1
    local.get 2
    local.get 0
    call_indirect (type $binary))

  (func (export "host") (param i32 i32) (result i32)
    local.get 0 local.get 1 call $host_add
    i32.const 1 i32.add)

  ;; Uses a table instruction, so it stays in the interpreter; compiled code calls it.
  (func $table_size (export "table_size") (result i32) table.size 0)
  (func (export "calls_fallback") (param i32) (result i32)
    call $table_size local.get 0 i32.add)

  (func (export "unreachable") unreachable)
  (func $deep (export "deep") (param i32) (result i32)
    local.get 0 i32.const 1 i32.add call $deep)

  ;; Stays in the interpreter as well, and calls compiled code from there.
  (func (export "fallback_calls") (param i32) (result i32)
    table.size 0 local.get 0 call $fib i32.add)

  ;; Recursion through call_indirect (element 5 is this function): deeper than the limit on host
  ;; functions re-entering the engine, which native calls must not count against.
  (func $countdown (export "countdown") (param i32) (result i32)
    local.get 0
    i32.eqz
    if (result i32)
      i32.const 0
    else
      local.get 0
      i32.const 1
      i32.sub
      i32.const 5
      call_indirect (param i32) (result i32)
      i32.const 1
      i32.add
    end)

  ;; Operations LLVM would fold to their operand, passing a signalling NaN through unchanged;
  ;; Wasm wants a quiet NaN back.
  (func (export "sub_zero") (param f32) (result f32) local.get 0 f32.const 0 f32.sub)
  (func (export "mul_one") (param f64) (result f64) local.get 0 f64.const 1 f64.mul)
  (func (export "div_neg_one") (param f64) (result f64) local.get 0 f64.const -1 f64.div)
  (func (export "promote_demote") (param f32) (result f32) local.get 0 f64.promote_f32 f32.demote_f64))
