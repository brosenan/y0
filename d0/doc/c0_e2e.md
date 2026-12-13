* [End-to-End-C0-Compiler-Tests](#end-to-end-c0-compiler-tests)
  * [1. Arithmetic & Numeric Types](#1.-arithmetic-&-numeric-types)
  * [2. Local Variables & Implicit Typing](#2.-local-variables-&-implicit typing)
  * [3. Type Aliases (Single & Chained)](#3.-type-aliases-(single-& chained))
  * [4. Structs & Field Access](#4.-structs-&-field-access)
  * [5. Tagged Unions & Case Expressions](#5.-tagged-unions-&-case expressions)
  * [6. Multi-Function-Composition,-Higher-Arity & Shadowing](#6.-multi-function-composition,-higher-arity & shadowing)
  * [7. Recursive C0 Functions (Automatic Cycle Extraction)](#7.-recursive-c0-functions-(automatic cycle extraction))
  * [8. Custom Root Entry Point & CLI Compile Mode](#8.-custom-root-entry-point & cli compile mode)
  * [9. Booleans, `if` / `else if` / `else`, and `while` Blocks](#9.-booleans,-`if`-/-`else if` / `else`, and `while` blocks)
  * [8. Strings, Java Types, and Static Java Functions](#8.-strings,-java-types,-and static java functions)
  * [Lambdas and Function Types](#lambdas-and-function-types)
  * [Integer Division, Unsigned Ops, and Explicit Numeric Conversions](#integer-division,-unsigned-ops,-and explicit numeric conversions)
  * [Arrays, Slices, Range Expressions, and Element Mutation](#arrays,-slices,-range-expressions,-and element mutation)
  * [Pointers, Addresses, Dereferencing, and Pointer-to-Struct-Member-Access](#pointers,-addresses,-dereferencing,-and-pointer-to-struct-member-access)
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
  ([c0-code root-name] (run-c0 c0-code root-name nil))
  ([c0-code root-name cli-args]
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
                     (let [f (ns-resolve (the-ns temp-ns-sym) fn-sym)]
                       {:ok (if (= root-name "main")
                              (f (into-array String (or cli-args [])))
                              (f))}))))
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
      (run-c0 "int64 main([]string args) { return 100 + 23; }" "main") => {:ok 123}
      (run-c0 "uint64 main([]string args) { return len(args); }" "main" ["a" "b" "c"]) => {:ok 3}

      (let [tmp-file (java.io.File/createTempFile "c0-cli-test" ".c0")]
        (try
          (spit tmp-file "type Pt = struct { int64 x; int64 y; };
                          int64 main([]string args) { Pt p = { 17, 25 }; return p.x + p.y; }")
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
                  ((ns-resolve (the-ns 'c0.cli.verify) 'main) (into-array String []))) => 42
                (finally
                  (remove-ns 'c0.cli.verify)
                  (in-ns (ns-name orig-ns))))))
          (finally
            (.delete tmp-file)))))

```
## 9. Booleans, `if` / `else if` / `else`, and `while` Blocks

```clojure
(fact "if, if-else, and else-if chains with comparison and logical operators"
      (run-c0 "int64 classify(int64 x) {
                 if (x < 0) {
                   return -1;
                 } else if (x == 0) {
                   return 0;
                 } else if (x > 0 && x <= 10) {
                   return 1;
                 } else {
                   return 2;
                 }
               }
               int64 test() {
                 return classify(-5) * 1000
                      + classify(0)  * 100
                      + classify(7)  * 10
                      + classify(42);
               }") => {:ok -988})

(fact "recursive factorial using if block compiles via automatic cycle extraction"
      (run-c0 "int64 fact(int64 n) {
                 if (n <= 1) {
                   return 1;
                 }
                 return n * fact(n - 1);
               }
               int64 test() {
                 return fact(6);
               }") => {:ok 720})

(fact "while loop with mutable local variables computes iterative sum and GCD"
      (run-c0 "int64 sum_to(int64 n) {
                 int64 acc = 0;
                 int64 i = 1;
                 while (i <= n) {
                   acc = acc + i;
                   i = i + 1;
                 }
                 return acc;
               }
               int64 test() {
                 return sum_to(10);
               }") => {:ok 55}

      (run-c0 "int64 gcd(int64 a, int64 b) {
                 int64 x = a;
                 int64 y = b;
                 while (y != 0) {
                   var r = x % y;
                   x = y;
                   y = r;
                 }
                 return x;
               }
               int64 test() {
                 return gcd(48, 18);
               }") => {:ok 6})

(fact "while loop with early return inside nested if and nested while loops"
      (run-c0 "int64 first_over_limit(int64 limit) {
                 int64 acc = 0;
                 int64 i = 1;
                 while (i <= 100) {
                   acc = acc + i;
                   if (acc > limit) {
                     return i;
                   }
                   i = i + 1;
                 }
                 return -1;
               }
               int64 test() {
                 return first_over_limit(20);
               }") => {:ok 6}

      (run-c0 "int64 mult_table_sum(int64 n, int64 m) {
                 int64 total = 0;
                 int64 i = 1;
                 while (i <= n) {
                   int64 j = 1;
                   while (j <= m) {
                     total = total + i * j;
                     j = j + 1;
                   }
                   i = i + 1;
                 }
                 return total;
               }
               int64 test() {
                 return mult_table_sum(3, 4);
               }") => {:ok 60})

(fact "mutable float64, bool, and struct variables work inside if and while blocks"
      (run-c0 "type Pt = struct { int64 x; int64 y; };
               int64 test() {
                 Pt p = { 1, 2 };
                 bool done = false;
                 while (!done) {
                   p = { p.x + 10, p.y + 20 };
                   if (p.x >= 21) {
                     done = true;
                   }
                 }
                 return p.x + p.y;
               }") => {:ok 63}

      (run-c0 "int64 collatz_steps(int64 start) {
                 int64 n = start;
                 int64 steps = 0;
                 while (n != 1) {
                   if (n % 2 == 0) {
                     n = n / 2;
                   } else {
                     n = 3 * n + 1;
                   }
                   steps = steps + 1;
                 }
                 return steps;
               }
               int64 test() {
                 return collatz_steps(27);
               }") => {:ok 111})

(fact "while loops and tail-recursive functions use recur and run in O(1) stack"
      (run-c0 "int64 sum_large(int64 n) {
                 int64 acc = 0;
                 int64 i = 1;
                 while (i <= n) {
                   acc = acc + i;
                   i = i + 1;
                 }
                 return acc;
               }
               int64 test() {
                 return sum_large(100000);
               }") => {:ok 5000050000}

      (run-c0 "int64 sum_tail(int64 n, int64 acc) {
                 if (n <= 0) {
                   return acc;
                 }
                 return sum_tail(n - 1, acc + n);
               }
               int64 test() {
                 return sum_tail(100000, 0);
               }") => {:ok 5000050000})

(fact "direct typed argument passing handles swapped args, multi-call recursion, untyped struct args, and emits zero tuples"
      (run-c0 "int64 sub_pair(int64 a, int64 b) {
                 return a - b;
               }
               int64 swapped(int64 a, int64 b) {
                 return sub_pair(b, a);
               }
               int64 test() {
                 return swapped(3, 10);
               }") => {:ok 7}

      (run-c0 "int64 fact(int64 n) {
                 if (n <= 1) {
                   return 1;
                 }
                 return n * fact(n - 1);
               }
               int64 test() {
                 return fact(3) + fact(5);
               }") => {:ok 126}

      (run-c0 "int64 f(int64 a, int64 b) {
                 if (a <= 0) {
                   return b;
                 }
                 return f(a - 1, b + 1);
               }
               int64 test() {
                 int64 x = 7;
                 return f(2, f(3, x));
               }") => {:ok 12}

      (run-c0 "type Pair = struct { int64 a; int64 b; };
               int64 dot(Pair p) {
                 return p.a * p.a + p.b * p.b;
               }
               int64 test() {
                 return dot({ 3, 4 });
               }") => {:ok 25}

      ;; Verify compiled recursive `fact` emits NO Tuple defrecords (zero boxing)
      (let [d0-ps @c0-d0-ps
            [c0-ps tree] (:ok (analyze-c0 "int64 fact(int64 n) {
                                             if (n <= 1) { return 1; }
                                             return n * fact(n - 1);
                                           }
                                           int64 test() { return fact(5); }"))
            forms (:ok (compiler/compile tree c0-ps d0-ps "test"))
            defrecords (filter #(and (seq? %) (= (first %) 'clojure.core/defrecord)) forms)]
        (empty? defrecords) => true))

(fact "concrete types eliminate Object boxing in struct initializers, cases, assignments, and void calls"
      ;; Struct initializer with heterogeneous primitive fields emits typed Tuple fields (no Object)
      (let [d0-ps @c0-d0-ps
            code "type Mixed = struct { int64 a; float64 b; bool c; };
                  int64 test() {
                    Mixed m = { 7, 2.5, true };
                    if (m.c) { return m.a; }
                    return 0;
                  }"
            [c0-ps tree] (:ok (analyze-c0 code))
            forms (:ok (compiler/compile tree c0-ps d0-ps "test"))
            tuple-defs (filter #(and (seq? %)
                                     (= (first %) 'clojure.core/defrecord)
                                     (.startsWith (name (second %)) "Tuple"))
                               forms)
            field-tags (for [td tuple-defs
                             f (nth td 2)]
                         (:tag (meta f)))]
        (run-c0 code) => {:ok 7}
        (every? #(#{'long 'double 'boolean} %) field-tags) => true)

      ;; Case expression returning a struct or float64 without a default branch
      (run-c0 "type Pair = struct { int64 a; int64 b; };
               type Box = struct { union u { int64 i; float64 f; } };
               Pair extract(Box b) {
                 return case (v = b.u) {
                   i: { v, v + 1 },
                   f: { 0, 0 }
                 };
               }
               int64 test() {
                 Box b = { i = 10 };
                 Pair p = extract(b);
                 return p.a * 10 + p.b;
               }") => {:ok 111}

      (run-c0 "type Box = struct { union u { int64 i; float64 f; } };
               float64 to_f(Box b) {
                 return case (v = b.u) {
                   i: 1.5,
                   f: v + 0.5
                 };
               }
               float64 test() {
                 Box b = { f = 3.25 };
                 return to_f(b);
               }") => {:ok 3.75}

      ;; Parenthesized lvalue assignment and void function call statement
      (run-c0 "void noop() {}
               int64 test() {
                 int64 x = 5;
                 noop();
                 (x) = x + 37;
                 return x;
               }") => {:ok 42})

```
## 8. Strings, Java Types, and Static Java Functions

```clojure
(fact "string literals, escapes, equality, and null work cleanly"
      (run-c0 "string test() {
                 string a = \"hello\";
                 string b = \"hello\";
                 string n = null;
                 if (a == b && n == null) {
                   return \"ok\\n!\";
                 }
                 return \"bad\";
               }") => {:ok "ok\n!"})

(fact "java_func invokes static Java methods (including overloaded primitives, void, and strings) without reflection"
      (run-c0 "java_func int64 parse_long(string) = java.lang.Long.parseLong;
               java_func int64 max_l(int64 a, int64 b) = java.lang.Math.max;
               java_func int32 abs32(int32) = java.lang.Math.abs;
               java_func float64 abs_f(float64) = java.lang.Math.abs;
               java_func string bool_str(bool) = java.lang.String.valueOf;
               java_func void run_gc() = java.lang.System.gc;

               int64 test() {
                 run_gc();
                 int64 n = parse_long(\"40\");
                 int16 small = -2;
                 int32 a = abs32(small);
                 if (bool_str(true) == \"true\" && abs_f(-1.5) == 1.5) {
                   return max_l(n + a, 10);
                 }
                 return 0;
               }") => {:ok 42})

(fact "java_type declares Java reference types usable in variables, parameters, and return types"
      (run-c0 "java_type InputStream = java.io.InputStream;
               java_func InputStream empty_stream() = java.io.InputStream.nullInputStream;

               bool is_empty_null(InputStream is) {
                 return is == null;
               }
               int64 test() {
                 InputStream s = empty_stream();
                 InputStream n = null;
                 if (!is_empty_null(s) && is_empty_null(n)) {
                   return 1;
                 }
                 return 0;
               }") => {:ok 1})

(fact "union tags are compiled as primitive long integers counted via trait consts (0, 1, 2)"
      (let [d0-ps @c0-d0-ps
            code "type Choice = struct {
                    union kind {
                      int64 first;
                      int64 second;
                      int64 third;
                    }
                  };
                  int64 eval_choice(Choice c) {
                    return case (v = c.kind) {
                      third: v * 100,
                      first: v,
                      second: v * 10
                    };
                  }
                  int64 test() {
                    Choice a = { first = 1 };
                    Choice b = { second = 2 };
                    Choice c = { third = 3 };
                    return eval_choice(a) + eval_choice(b) + eval_choice(c);
                  }"
            [c0-ps tree] (:ok (analyze-c0 code))
            forms (:ok (compiler/compile tree c0-ps d0-ps "test"))
            tag-rec (first (filter #(and (seq? %)
                                         (= (first %) 'clojure.core/defrecord)
                                         (= (second %) 'Struct_tag_val))
                                   forms))
            tag-field (first (nth tag-rec 2))
            printed (pr-str forms)]
        (run-c0 code) => {:ok 321}
        (:tag (meta tag-field)) => 'long
        (.contains printed "\"first\"") => false
        (.contains printed "\"second\"") => false
        (.contains printed "\"third\"") => false))

```
## Lambdas and Function Types

```clojure
(fact "basic typed and type-inferred lambdas with 0, 1, and 2 parameters execute cleanly without reflection"
      (run-c0 "int64 test() {
                 () -> int64 zero = lambda() { return 7; };
                 (int64) -> int64 dbl = lambda(int64 x) { return x * 2; };
                 var add = lambda(int64 a, int64 b) {
                   int64 s = a + b;
                   return s;
                 };
                 var scale = lambda(float64 x, float64 k) { return x * k; };
                 if (scale(2.5, 4.0) == 10.0) {
                   return add(dbl(zero()), 28);
                 }
                 return 0;
               }") => {:ok 42})

(fact "closures capture immutable and mutable outer variables, including mutation from a void lambda"
      (run-c0 "int64 test() {
                 int64 acc = 10;
                 var factor = 3;
                 var bump = lambda(int64 delta) {
                   acc = acc + delta * factor;
                 };
                 bump(4);
                 bump(6);
                 var read = lambda() { return acc + 2; };
                 return read();
               }") => {:ok 42})

(fact "higher-order functions take and return lambdas (currying, type aliases, immediately-invoked lambdas)"
      (run-c0 "type IntOp = (int64) -> int64;

               int64 apply_twice(IntOp f, int64 x) {
                 return f(f(x));
               }

               (int64) -> int64 make_adder(int64 k) {
                 return lambda(int64 x) {
                   return x + k;
                 };
               }

               int64 test() {
                 IntOp inc = lambda(int64 n) { return n + 1; };
                 var curried = make_adder(10)(20);
                 var direct = lambda(int64 x, int64 y) { return x + y; }(5, 5);
                 return apply_twice(inc, curried + direct);
               }") => {:ok 42})

(fact "lambdas work in struct fields, tagged unions, null checks, and with internal if/else and while loops"
      (run-c0 "type Point = struct { int64 x; int64 y; };
               type OpBox = struct {
                 (Point, int64) -> int64 compute;
                 union maybe_fn {
                   (int64) -> int64 func;
                   int64 fallback;
                 }
               };

               int64 test() {
                 var sum_to = lambda(int64 n) {
                   int64 total = 0;
                   int64 i = 1;
                   while (i <= n) {
                     total = total + i;
                     i = i + 1;
                   }
                   return total;
                 };
                 OpBox box = {
                   lambda(Point p, int64 bonus) {
                     if (p.x > p.y) {
                       return p.x + bonus;
                     } else {
                       return p.y + bonus;
                     }
                   },
                   func = sum_to
                 };
                 (int64) -> int64 empty = null;
                 Point pt = { 12, 20 };
                 int64 from_union = case (v = box.maybe_fn) {
                   func: v(5),
                   fallback: v
                 };
                 if (empty == null) {
                   return box.compute(pt, 7) + from_union;
                 }
                 return 0;
               }") => {:ok 42})

(fact "C0 lambda definitions compile to definterface + reify with unboxed primitives and zero Tuple allocation"
      (let [d0-ps @c0-d0-ps
            code "(int64, int64) -> int64 test() {
                    return lambda(int64 a, int64 b) {
                      return a + b;
                    };
                  }"
            [c0-ps tree] (:ok (analyze-c0 code))
            forms (:ok (compiler/compile tree c0-ps d0-ps "test"))
            printed (pr-str forms)]
        (boolean (some #(and (seq? %) (= (first %) 'clojure.core/definterface)) forms)) => true
        (.contains printed "clojure.core/reify") => true
        (.contains printed "Tuple_") => false))

```
## Integer Division, Unsigned Ops, and Explicit Numeric Conversions

```clojure
(fact "integer division truncates toward zero, float division preserves fractions, and uint64 uses unsigned ops"
      (run-c0 "int64 test() {
                 int64 q1 = 7 / 2;
                 int64 q2 = -7 / 2;
                 float64 f = 7.0 / 2.0;
                 uint64 big = uint64{-2};
                 uint64 half = big / 2;
                 uint64 rem_u = uint64{-1} % 2;
                 if (f == 3.5 && big > 1 && half > 0 && rem_u == 1) {
                   return q1 * 10 - q2 * 4;
                 }
                 return 0;
               }") => {:ok 42})

(fact "explicit numeric conversions (typed and untyped initializer lists) cast across widths and float/int"
      (run-c0 "type MyInt32 = int32;
               int64 test() {
                 int32 a = int32{3.9};
                 int32 b = {10.7};
                 MyInt32 c = {20.2};
                 int8 wrapped = int8{300};
                 uint8 masked = uint8{-1};
                 float64 d = float64{a};
                 if (d == 3.0 && wrapped == 44 && masked == 255) {
                   return a + b + c + 9;
                 }
                 return 0;
               }") => {:ok 42})

```
## Arrays, Slices, Range Expressions, and Element Mutation

```clojure
(fact "fixed-size array initializers, element access/mutation, len(), and array-to-slice assignment work for primitives and structs"
      (run-c0 "type Pair = struct { int64 a; int64 b; };
               int64 test() {
                 [4]int64 nums = {1, 2, 3, 4};
                 nums[2] = 30;
                 []int64 s = nums;
                 [2]string words = {\"hi\", \"ok\"};
                 [2]Pair ps = { Pair{3, 4}, Pair{1, 2} };
                 [3]int32 smalls = {1, 2, 3};
                 smalls[0] = 5;
                 if (words[1] == \"ok\" && len(s) == 4 && len(smalls) == 3) {
                   return s[0] + s[2] + ps[0].a + ps[0].b + smalls[0] - 1;
                 }
                 return 0;
               }") => {:ok 42})

(fact "range expressions (a[b:e]) and pointer-pair slice initializers ({&a[b], &a[e]}) slice arrays and slices"
      (run-c0 "int64 test() {
                 [5]int64 arr = {10, 20, 30, 40, 50};
                 []int64 r1 = arr[1:4];
                 []int64 r2 = r1[1:3];
                 []int64 pslice = {&arr[1], &arr[3]};
                 []int64 tail = {&arr[4], &arr[5]};
                 [3]string ss = {\"x\", \"y\", \"z\"};
                 []string sub_s = ss[1:3];
                 if (len(r1) == 3 && len(r2) == 2 && len(pslice) == 2
                     && len(tail) == 1 && sub_s[0] == \"y\" && sub_s[1] == \"z\") {
                   return r2[0] + pslice[0] + tail[0] - 58;
                 }
                 return 0;
               }") => {:ok 42})

(fact "dynamic array allocation (new [expr]) allocates typed slices at runtime for primitives, strings, structs, and aliases"
      (run-c0 "type Point = struct { int64 x; int64 y; };
               type IntSlice = []int64;

               []int64 make_squares(uint64 n) {
                 []int64 res = new [n];
                 uint64 i = 0;
                 while (i < n) {
                   res[i] = int64{i} * int64{i};
                   i = i + 1;
                 }
                 return res;
               }

               int64 sum_slice(IntSlice s) {
                 int64 total = 0;
                 uint64 i = 0;
                 while (i < len(s)) {
                   total = total + s[i];
                   i = i + 1;
                 }
                 return total;
               }

               int64 test() {
                 IntSlice sq = make_squares(5);
                 []string ss = new [2];
                 ss[0] = \"a\";
                 ss[1] = \"b\";
                 []Point pts = new [1];
                 pts[0] = Point{ 5, 7 };
                 if (len(sq) == 5 && len(ss) == 2 && ss[1] == \"b\" && sum_slice(new [3]) == 0) {
                   return sum_slice(sq) + pts[0].x + pts[0].y;
                 }
                 return 0;
               }") => {:ok 42})

```
## Pointers, Addresses, Dereferencing, and Pointer-to-Struct Member Access

```clojure
(fact "pointers support &var live aliasing, *p read/write, null checks, &arr[i], type aliases, and p.field access"
      (run-c0 "type Point = struct { int64 x; int64 y; };
               type PointPtr = *Point;
               type ShortA = int16;
               type ShortB = int16;

               void bump(*int32 p, int32 delta) {
                 *p = *p + delta;
               }

               int64 test() {
                 int32 a = 10;
                 *int32 pa = &a;
                 bump(pa, 5);
                 a = a + 5;
                 ShortA sa = 7;
                 *ShortB pb = &sa;
                 *pb = 12;

                 [3]int64 arr = {1, 2, 3};
                 *int64 pe = &arr[1];
                 *pe = 10;

                 Point pt = { 3, 7 };
                 PointPtr ppt = &pt;
                 *PointPtr pppt = &ppt;

                 *int64 none = null;
                 if (none == null && *pa == 20 && sa == 12 && arr[1] == 10
                     && ppt.x == 3 && pppt.y == 7) {
                   return *pa + sa + arr[1];
                 }
                 return 0;
               }") => {:ok 42})

(fact "nested while loops both compile to O(1)-stack recur (including early return from inner loop)"
      ;; 10,000 outer iterations with an inner while loop: must not StackOverflow
      (run-c0 "int64 test() {
                 int64 outer = 0;
                 int64 total = 0;
                 while (outer < 10000) {
                   int64 inner = 0;
                   while (inner < 3) {
                     total = total + 1;
                     inner = inner + 1;
                   }
                   outer = outer + 1;
                 }
                 return total;
               }") => {:ok 30000}

      ;; Early return from inside a nested while loop propagates out cleanly
      (run-c0 "int64 find_pair(int64 target) {
                 int64 i = 1;
                 while (i < 10000) {
                   int64 j = 1;
                   while (j < 20) {
                     if (i * j == target && i > j) {
                       return i + j;
                     }
                     j = j + 1;
                   }
                   i = i + 1;
                 }
                 return -1;
               }
               int64 test() {
                 return find_pair(35) + find_pair(999999) + 31;
               }") => {:ok 42})
```

