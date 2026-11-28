# Scoped `with` Expressions and `match-def`

This specification tests compiling $C_0$ local variables (`vardef`,
`implicit_vardef`) and non-recursive $C_0$ functions (`func_def`, `arg_defs`,
`return_stmt`, `func_call`) using `with` for scoped variable/parameter bindings
and `match-def` for dispatching on AST node definitions.

## Compiling $C_0$ Functions, Variables, and Calls

The following `D0` definition compiles $C_0$ arithmetic, local variables,
variable shadowing across functions, and function calls with parameters.

```wisp
(ns c0-scoping)

(deftrait c0-expr []
  (declmethod eval [] Int64))

(deftrait c0-stmt []
  (declmethod exec-stmt [Int64] Int64))

(deftrait c0-stmts []
  (declmethod exec-stmts [] Int64))

(deftrait arg-stream []
  (declmethod next-arg [] Int64)
  (declmethod with-rest [Int64] Int64))

(deftrait args-vec []
  (declmethod head-eval [] Int64)
  (declmethod push-tail [Int64] Int64))

(deftrait param-list []
  (declmethod bind-and-run [Int64] Int64))

(deftrait arg-def []
  (declmethod with-param [Int64 Int64] Int64))

(deftrait function [params ret]
  (declmethod invoke-fn [] Int64))

(impl [x] (c0-expr) [:expr x]
  (defmethod eval [] (eval x)))

(impl [n] (c0-expr) [:int n]
  (defmethod eval [] (literal n)))

(impl [a b] (c0-expr) [:add a b]
  (defmethod eval [] (+ (eval a) (eval b))))

(impl [a b] (c0-expr) [:sub a b]
  (defmethod eval [] (- (eval a) (eval b))))

(impl [a b] (c0-expr) [:mult a b]
  (defmethod eval [] (* (eval a) (eval b))))

(impl [a] (c0-expr) [:minus a]
  (defmethod eval [] (- (eval a))))

(impl [f args] (c0-expr) [:func_call f & args]
  (defmethod eval []
    (with (impl [any] (arg-stream) any
            (defmethod next-arg [] (head-eval args))
            (defmethod with-rest [b] (push-tail args b)))
      (invoke-fn f))))

(impl [a as] (args-vec) [a & as]
  (defmethod head-eval [] (eval a))
  (defmethod push-tail [body]
    (with (impl [any] (arg-stream) any
            (defmethod next-arg [] (head-eval as))
            (defmethod with-rest [b] (push-tail as b)))
      body)))

(impl [] (args-vec) []
  (defmethod head-eval [] 0)
  (defmethod push-tail [body] body))

(impl [ps] (param-list) [:arg_defs & ps]
  (defmethod bind-and-run [body]
    (bind-and-run ps body)))

(impl [p ps] (param-list) [p & ps]
  (defmethod bind-and-run [body]
    (let [arg (next-arg p)]
      (with-rest p
        (bind-and-run ps
          (with-param p arg body))))))

(impl [] (param-list) []
  (defmethod bind-and-run [body] body))

(impl [t v] (arg-def) [:arg_def t v]
  (defmethod with-param [val body]
    (with (impl [] (c0-expr) v
            (defmethod eval [] val))
      body)))

(impl [f params ret] (function params ret) f
  (match-def [rt fn pdefs stmts] [:func_def rt fn pdefs & stmts]
    (defmethod invoke-fn []
      (bind-and-run pdefs (exec-stmts stmts))))
  :no-default-defs)

(impl [s ss] (c0-stmts) [s & ss]
  (defmethod exec-stmts []
    (exec-stmt s (exec-stmts ss))))

(impl [] (c0-stmts) []
  (defmethod exec-stmts [] 0))

(impl [x] (c0-stmt) [:return_stmt x]
  (defmethod exec-stmt [cont]
    (eval x)))

(impl [t v x] (c0-stmt) [:vardef t v x]
  (defmethod exec-stmt [cont]
    (let [val (eval x)]
      (with (impl [] (c0-expr) v
              (defmethod eval [] val))
        cont))))

(impl [v x] (c0-stmt) [:implicit_vardef v x]
  (defmethod exec-stmt [cont]
    (let [val (eval x)]
      (with (impl [] (c0-expr) v
              (defmethod eval [] val))
        cont))))

(root-expr test [node]
  (eval node))
```

### Local Variables (`vardef` and `implicit_vardef`)

```go
int64 test() {
  int64 a = 10;
  var b = a + 5;
  return a * b;
}
```
```clojure
(clojure.core/defn test ^long []
  (clojure.core/let [val 10]
    (clojure.core/let [val_1 (clojure.core/+ val 5)]
      (clojure.core/* val val_1))))
```

### Non-Recursive Function Calls with Parameters

```go
int64 add(int64 x, int64 y) {
  return x + y;
}
int64 test() {
  int64 a = 3;
  return add(a, 4);
}
```
```clojure
(clojure.core/defn test ^long []
  (clojure.core/let [val 3]
    (clojure.core/let [arg val]
      (clojure.core/let [arg_1 4]
        (clojure.core/+ arg arg_1)))))
```

### Hygienic Parameter Shadowing Across Function Calls

When `test` has a local `x` and calls `f(1, x)` where `f`'s first parameter is
also named `x`, the second argument still evaluates `test`'s `x`.

```go
int64 f(int64 x, int64 y) {
  return x + y;
}
int64 test() {
  int64 x = 100;
  return f(1, x);
}
```
```clojure
(clojure.core/defn test ^long []
  (clojure.core/let [val 100]
    (clojure.core/let [arg 1]
      (clojure.core/let [arg_1 val]
        (clojure.core/+ arg arg_1)))))
```
