;; Its start function recurses 100,000 calls deep: past compiled code's stack, within the interpreter's.
;; "run" returns 0.
(module
  (func $down (param $n i32)
    (if (local.get $n) (then (call $down (i32.sub (local.get $n) (i32.const 1))))))
  (func $start (call $down (i32.const 100000)))
  (start $start)
  (func (export "run") (result i32) (i32.const 0)))
