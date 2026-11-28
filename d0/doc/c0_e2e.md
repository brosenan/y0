* [End-to-End-C0-Compiler-Tests](#end-to-end-c0-compiler-tests)
  * [1. Arithmetic & Numeric Types](#1.-arithmetic-&-numeric-types)
  * [2. Local Variables & Implicit Typing](#2.-local-variables-&-implicit typing)
  * [3. Type Aliases (Single & Chained)](#3.-type-aliases-(single-& chained))
  * [4. Structs & Field Access](#4.-structs-&-field-access)
  * [5. Tagged Unions & Case Expressions](#5.-tagged-unions-&-case expressions)
  * [6. Multi-Function-Composition,-Higher-Arity & Shadowing](#6.-multi-function-composition,-higher-arity & shadowing)
  * [7. Recursive C0 Functions (Automatic Cycle Extraction)](#7.-recursive-c0-functions-(automatic cycle extraction))
  * [8. Custom Root Entry Point & CLI Compile Mode](#8.-custom-root-entry-point & cli compile mode)
```clojure
(ns d0.c0-e2e-test
  (:require [midje.sweet :refer [fact =>]]
            [d0.compiler :as compiler]
            [d0.d0-spec-analyzer :refer [analyze-d0 analyze-c0]]
            [d0.main :as main]))

```
# End-to-End C0 Compiler Tests
This test suite compiles and executes realistic multi-function $C_0$ programs
using `examples/c0.d0` and verifies their exact runtime Clojure results.

```clojure
(def ^:private c0-d0-ps
  (delay
   (let [res (analyze-d0 (slurp "examples/c0.d0"))]
     (when (:err res)
       (throw (ex-info "Failed to analyze examples/c0.d0" res)))
     (:ok res))))

(defn run-c0
  ([c0-code] (run-c0 c0-code "test"))
  ([c0-code root-name]
   (let [c0-res (analyze-c0 c0-code root-name)]
     (if (:err c0-res)
       c0-res
       (let [[c0-ps root-tree] (:ok c0-res)
             comp-res (compiler/compile root-tree c0-ps @c0-d0-ps root-name)]
         (if (:err comp-res)
           comp-res
           (let [orig-ns *ns*
                 temp-ns-sym (gensym "c0.e2e.")
                 forms (cons `(ns ~temp-ns-sym (:refer-clojure :exclude [~'test])) (:ok comp-res))
                 fn-sym (symbol root-name)
                 err-writer (java.io.StringWriter.)]
             (try
               (binding [*ns* orig-ns
                         *warn-on-reflection* true
                         *err* err-writer]
                 (doseq [form forms]
                   (eval form))
                 (let [warnings (str err-writer)]
                   (if (seq warnings)
                     {:err ["Unexpected compiler warning:" warnings]}
                     {:ok ((ns-resolve (the-ns temp-ns-sym) fn-sym))})))
               (catch Throwable e
                 {:err [(.getMessage e)]})
               (finally
                 (remove-ns temp-ns-sym)
                 (in-ns (ns-name orig-ns)))))))))))

```
## 1. Arithmetic & Numeric Types

```clojure
(fact "integer arithmetic, precedence, modulo, and unary minus"
      (run-c0 "int64 test() {
                 return (10 + 2 * 5) - (17 % 5) + -3;
               }") => {:ok 15})

(fact "floating-point arithmetic and mixed numeric types"
      (run-c0 "float64 test() {
                 float64 a = 7.5;
                 float64 b = 2.5;
                 return (a + b) * (a - b) / 4.0;
               }") => {:ok 12.5})

(fact "various integer widths and numeric widening"
      (run-c0 "int64 test() {
                 int8 a = 10;
                 int16 b = a + 20;
                 int32 c = b * 3;
                 int64 d = c - 15;
                 return d;
               }") => {:ok 75})

```
## 2. Local Variables & Implicit Typing

```clojure
(fact "explicit vardef and implicit var bindings"
      (run-c0 "int64 test() {
                 int64 x = 6;
                 var y = x * 7;
                 var z = y + x;
                 return z;
               }") => {:ok 48})

```
## 3. Type Aliases (Single & Chained)

```clojure
(fact "type aliases and chained type aliases"
      (run-c0 "type Meters = int64;
               type Distance = Meters;
               Distance add_dist(Distance a, Distance b) {
                 return a + b;
               }
               int64 test() {
                 Distance d1 = 120;
                 Distance d2 = 30;
                 return add_dist(d1, d2);
               }") => {:ok 150})

```
## 4. Structs & Field Access

```clojure
(fact "struct construction with positional initializer list and field access"
      (run-c0 "type Point = struct { int64 x; int64 y; };
               int64 manhattan(Point p) {
                 return p.x + p.y;
               }
               int64 test() {
                 Point p = { 13, 29 };
                 return manhattan(p);
               }") => {:ok 42})

(fact "typed initializer lists and returning structs from functions"
      (run-c0 "type Vec2 = struct { int64 x; int64 y; };
               Vec2 add_vec(Vec2 a, Vec2 b) {
                 return { a.x + b.x, a.y + b.y };
               }
               int64 dot(Vec2 a, Vec2 b) {
                 return a.x * b.x + a.y * b.y;
               }
               int64 test() {
                 var u = Vec2{ 2, 3 };
                 var v = Vec2{ 4, 5 };
                 var sum = add_vec(u, v);
                 return dot(sum, u);
               }") => {:ok 36})

(fact "nested structs and chained field access"
      (run-c0 "type Point = struct { int64 x; int64 y; };
               type Rect = struct { Point origin; Point size; };
               int64 area(Rect r) {
                 return r.size.x * r.size.y;
               }
               int64 right_edge(Rect r) {
                 return r.origin.x + r.size.x;
               }
               int64 test() {
                 Rect r = { { 10, 20 }, { 5, 8 } };
                 return area(r) + right_edge(r);
               }") => {:ok 55})

```
## 5. Tagged Unions & Case Expressions

```clojure
(fact "tagged union options and exhaustive case expression"
      (run-c0 "type Shape = struct {
                 union kind {
                   int64 square;
                   int64 circle;
                 }
               };
               int64 score(Shape s) {
                 return case (v = s.kind) {
                   square: v * v,
                   circle: v * 3
                 };
               }
               int64 test() {
                 Shape sq = { square = 5 };
                 Shape ci = { circle = 10 };
                 return score(sq) + score(ci);
               }") => {:ok 55})

(fact "case expression with default branch"
      (run-c0 "type Msg = struct {
                 union body {
                   int64 ok;
                   int64 warn;
                   int64 err;
                 }
               };
               int64 code(Msg m) {
                 return case (v = m.body) {
                   ok: v,
                   default: -1
                 };
               }
               int64 test() {
                 Msg a = { ok = 200 };
                 Msg b = { err = 500 };
                 return code(a) + code(b);
               }") => {:ok 199})

(fact "struct combining regular fields and a tagged union carrying a struct"
      (run-c0 "type Pair = struct { int64 a; int64 b; };
               type Entry = struct {
                 int64 weight;
                 union data {
                   int64 single;
                   Pair pair;
                 }
               };
               int64 eval_entry(Entry e) {
                 int64 inner = case (d = e.data) {
                   single: d,
                   pair: d.a + d.b
                 };
                 return e.weight * inner;
               }
               int64 test() {
                 Entry e1 = { 3, single = 10 };
                 Entry e2 = { 4, pair = { 5, 6 } };
                 return eval_entry(e1) + eval_entry(e2);
               }") => {:ok 74})

```
## 6. Multi-Function Composition, Higher Arity & Shadowing

```clojure
(fact "multi-argument functions with nested calls and shadowing parameter names"
      (run-c0 "int64 f(int64 x, int64 y, int64 z) {
                 return x * 100 + y * 10 + z;
               }
               int64 g(int64 z, int64 x) {
                 return f(x, z, x + z);
               }
               int64 test() {
                 int64 x = 2;
                 int64 z = 3;
                 return g(z, x) + f(1, x, z);
               }") => {:ok 358})

(fact "expression statements and local type aliases inside function bodies"
      (run-c0 "int64 helper(int64 n) { return n + 1; }
               int64 test() {
                 type Num = int64;
                 helper(10);
                 Num result = helper(41);
                 return result;
               }") => {:ok 42})

```
## 7. Recursive C0 Functions (Automatic Cycle Extraction)

```clojure
(fact "recursive C0 function using tagged union case compiles and executes"
      (run-c0 "type Step = struct {
                 union kind {
                   int64 done;
                   int64 more;
                 }
               };
               int64 compute(Step s, int64 acc) {
                 return case (v = s.kind) {
                   done: acc + v,
                   more: compute(s, acc + v)
                 };
               }
               int64 test() {
                 Step end = { done = 7 };
                 return compute(end, 35);
               }") => {:ok 42})

```
## 8. Custom Root Entry Point & CLI Compile Mode

```clojure
(fact "main entry point compiles and executes via both run-c0 and d0.main/compile-files"
      (run-c0 "int64 main() { return 100 + 23; }" "main") => {:ok 123}

      (let [tmp-file (java.io.File/createTempFile "c0-cli-test" ".c0")]
        (try
          (spit tmp-file "type Pt = struct { int64 x; int64 y; };
                          int64 main() { Pt p = { 17, 25 }; return p.x + p.y; }")
          (let [res (main/compile-files {:d0-file "examples/c0.d0"
                                         :src-lang "c0"
                                         :src-file (.getAbsolutePath tmp-file)
                                         :root "main"
                                         :ns-name "c0.cli.verify"})]
            (contains? res :ok) => true
            (second (:ok res)) => '(set! clojure.core/*warn-on-reflection* true)
            (let [orig-ns *ns*
                  err-writer (java.io.StringWriter.)]
              (try
                (binding [*ns* orig-ns
                          *warn-on-reflection* false
                          *err* err-writer]
                  (doseq [form (:ok res)]
                    (eval form))
                  (str err-writer) => ""
                  ((ns-resolve (the-ns 'c0.cli.verify) 'main))) => 42
                (finally
                  (remove-ns 'c0.cli.verify)
                  (in-ns (ns-name orig-ns))))))
          (finally
            (.delete tmp-file)))))
```

