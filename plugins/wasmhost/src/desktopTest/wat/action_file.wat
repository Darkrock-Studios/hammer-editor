;; An "action" that reads the file picked under the key "book" through action.file, and outputs a page
;; whose state is [reply] for a reply without a body, or [reply, body] for one with, so tests whose
;; file holds JSON can see both.
(module
  (import "extism:host/env" "alloc" (func $alloc (param i64) (result i64)))
  (import "extism:host/env" "store_u8" (func $store_u8 (param i64 i32)))
  (import "extism:host/env" "load_u8" (func $load_u8 (param i64) (result i32)))
  (import "extism:host/env" "length" (func $length (param i64) (result i64)))
  (import "extism:host/env" "output_set" (func $output_set (param i64 i64)))
  (import "extism:host/user" "hammer_dispatch" (func $dispatch (param i64) (result i64)))
  (memory 1)
  ;; 50 bytes.
  (data (i32.const 0) "{\22operation\22:\22action.file\22,\22input\22:{\22key\22:\22book\22}}")
  ;; 18 bytes.
  (data (i32.const 128) "{\22page\22:{\22state\22:[")
  (data (i32.const 160) "]}}")
  (data (i32.const 170) ",")

  ;; Copies $len bytes of this module's memory at $from to the block at $to.
  (func $from_memory (param $to i64) (param $from i32) (param $len i64)
    (local $i i64)
    (block $done
      (loop $next
        (br_if $done (i64.ge_u (local.get $i) (local.get $len)))
        (call $store_u8 (i64.add (local.get $to) (local.get $i))
          (i32.load8_u (i32.add (local.get $from) (i32.wrap_i64 (local.get $i)))))
        (local.set $i (i64.add (local.get $i) (i64.const 1)))
        (br $next))))

  ;; Copies $len bytes from $from to $to, both in Extism memory.
  (func $between (param $to i64) (param $from i64) (param $len i64)
    (local $i i64)
    (block $done
      (loop $next
        (br_if $done (i64.ge_u (local.get $i) (local.get $len)))
        (call $store_u8 (i64.add (local.get $to) (local.get $i)) (call $load_u8 (i64.add (local.get $from) (local.get $i))))
        (local.set $i (i64.add (local.get $i) (i64.const 1)))
        (br $next))))

  (func (export "action") (result i32)
    (local $request i64) (local $reply i64) (local $n i64) (local $z i64) (local $body i64)
    (local $out i64) (local $size i64) (local $at i64)
    (local.set $request (call $alloc (i64.const 50)))
    (call $from_memory (local.get $request) (i32.const 0) (i64.const 50))
    (local.set $reply (call $dispatch (local.get $request)))
    (local.set $n (call $length (local.get $reply)))
    ;; $z: the end of the reply's JSON, at its first 0 byte or its end.
    (block $found
      (loop $scan
        (br_if $found (i64.ge_u (local.get $z) (local.get $n)))
        (br_if $found (i32.eqz (call $load_u8 (i64.add (local.get $reply) (local.get $z)))))
        (local.set $z (i64.add (local.get $z) (i64.const 1)))
        (br $scan)))
    ;; -1 for no body.
    (local.set $body (i64.const -1))
    (if (i64.lt_u (local.get $z) (local.get $n))
      (then (local.set $body (i64.sub (i64.sub (local.get $n) (local.get $z)) (i64.const 1)))))
    (local.set $size (i64.add (i64.const 21) (local.get $z)))
    (if (i64.ge_s (local.get $body) (i64.const 0))
      (then (local.set $size (i64.add (local.get $size) (i64.add (local.get $body) (i64.const 1))))))
    (local.set $out (call $alloc (local.get $size)))
    (call $from_memory (local.get $out) (i32.const 128) (i64.const 18))
    (call $between (i64.add (local.get $out) (i64.const 18)) (local.get $reply) (local.get $z))
    (local.set $at (i64.add (i64.const 18) (local.get $z)))
    (if (i64.ge_s (local.get $body) (i64.const 0))
      (then
        (call $from_memory (i64.add (local.get $out) (local.get $at)) (i32.const 170) (i64.const 1))
        (call $between (i64.add (i64.add (local.get $out) (local.get $at)) (i64.const 1))
          (i64.add (i64.add (local.get $reply) (local.get $z)) (i64.const 1)) (local.get $body))
        (local.set $at (i64.add (local.get $at) (i64.add (local.get $body) (i64.const 1))))))
    (call $from_memory (i64.add (local.get $out) (local.get $at)) (i32.const 160) (i64.const 3))
    (call $output_set (local.get $out) (local.get $size))
    (i32.const 0)))
