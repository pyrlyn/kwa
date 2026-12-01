;; A WASI command that reads in.txt from the directory at descriptor 3, writes it to standard output
;; and to a new copy.txt beside it. A failing call ends the program with its errno as the status.
;; Built with: wasm-tools parse testdata/wasi/copy.wat -o testdata/wasi/copy.wasm
(module
  (import "wasi_snapshot_preview1" "path_open"
    (func $path_open (param i32 i32 i32 i32 i32 i64 i64 i32 i32) (result i32)))
  (import "wasi_snapshot_preview1" "fd_read" (func $fd_read (param i32 i32 i32 i32) (result i32)))
  (import "wasi_snapshot_preview1" "fd_write" (func $fd_write (param i32 i32 i32 i32) (result i32)))
  (import "wasi_snapshot_preview1" "proc_exit" (func $proc_exit (param i32)))
  (memory (export "memory") 1)
  (data (i32.const 0) "in.txt")
  (data (i32.const 8) "copy.txt")
  (data (i32.const 16) "\40\00\00\00\00\01\00\00")
  (func $check (param i32)
    (if (local.get 0) (then (call $proc_exit (local.get 0)))))
  (func (export "_start")
    (local $fd i32)
    (call $check (call $path_open (i32.const 3) (i32.const 0) (i32.const 0) (i32.const 6)
      (i32.const 0) (i64.const 2) (i64.const 0) (i32.const 0) (i32.const 28)))
    (local.set $fd (i32.load (i32.const 28)))
    (call $check (call $fd_read (local.get $fd) (i32.const 16) (i32.const 1) (i32.const 24)))
    (i32.store (i32.const 32) (i32.const 64))
    (i32.store (i32.const 36) (i32.load (i32.const 24)))
    (call $check (call $fd_write (i32.const 1) (i32.const 32) (i32.const 1) (i32.const 40)))
    (call $check (call $path_open (i32.const 3) (i32.const 0) (i32.const 8) (i32.const 8)
      (i32.const 1) (i64.const 64) (i64.const 0) (i32.const 0) (i32.const 28)))
    (call $check (call $fd_write (i32.load (i32.const 28)) (i32.const 32) (i32.const 1) (i32.const 40)))))
