# Traits, Pattern Matching, Method Inlining, and Literals

This specification tests trait method dispatch against decorated $C_0$ ASTs,
DAST trait-argument extraction, `literal` / `literal-name`, and call-by-name
method inlining.

## Dispatching on Tree-Node Patterns and `literal-name`

In `d0-spec-analyzer`, the root AST node passed to `root-expr` is the $C_0$
expression `[:func_call c0/test]`. A trait method can match this vector pattern
and inspect the function name with `literal-name`.

```wisp
(ns example)

(deftrait typeof [t]
  (declmethod func-name [] String))

(impl [t f] (typeof t) [:func_call f]
  (defmethod func-name []
    (literal-name f)))

(root-expr test [node]
  (func-name node))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defn test ^String [] "test")
```

## Dispatching on Trait Arguments (DAST `:matches`)

The trait argument `t` of `(typeof t)` is extracted from the decorated AST's
`:matches` map and can itself be dispatched to another trait.

```wisp
(ns example)

(deftrait type []
  (declmethod type-tag [] String))

(impl [] (type) [:int64_type]
  (defmethod type-tag [] "int64"))

(impl [] (type) [:float64_type]
  (defmethod type-tag [] "float64"))

(deftrait typeof [t]
  (declmethod result-tag [] String))

(impl [t f] (typeof t) [:func_call f]
  (defmethod result-tag []
    (type-tag t)))

(root-expr test [node]
  (result-tag node))
```

```go
int64 test() { return 42; }
```
```clojure
(clojure.core/defn test ^String [] "int64")
```

```go
float64 test() { return 3.14; }
```
```clojure
(clojure.core/defn test ^String [] "float64")
```

## Call-by-Name Method Inlining vs. Eager `let`

Method arguments are inlined lazily (call-by-name): referencing a parameter
multiple times duplicates its expression, while binding it in a `let` forces
eager single evaluation.

```wisp
(ns example)

(deftrait typeof [t]
  (declmethod twice [Int64] Int64)
  (declmethod eager-twice [Int64] Int64))

(impl [t f] (typeof t) [:func_call f]
  (defmethod twice [x]
    (+ x x))
  (defmethod eager-twice [x]
    (let [v x]
      (+ v v))))

(root-expr test [node a]
  (+ (twice node (+ a 1))
     (eager-twice node (+ a 2))))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defn test ^long [a]
  (clojure.core/+
    (clojure.core/+ (clojure.core/+ a 1) (clojure.core/+ a 1))
    (clojure.core/let [v (clojure.core/+ a 2)]
      (clojure.core/+ v v))))
```

## Wildcard and Variadic Patterns

A wildcard pattern matches any node when no more specific pattern matches, and
variadic patterns (`&`) capture the remaining elements.

```wisp
(ns example)

(deftrait type []
  (declmethod size [] Int64))

(impl [] (type) [:int64_type]
  (defmethod size [] 8))

(impl [other] (type) other
  (defmethod size [] 4))

(deftrait typeof [t]
  (declmethod ret-size [] Int64))

(impl [t f & args] (typeof t) [:func_call f & args]
  (defmethod ret-size []
    (size t)))

(root-expr test [node]
  (ret-size node))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defn test ^long [] 8)
```

```go
int32 test() { return 0; }
```
```clojure
(clojure.core/defn test ^long [] 4)
```

## Receiver Placeholder (`this`) in Trait Declarations

A `declmethod` signature can reference an associated `decltype` declared in the
same trait applied to `this`, giving the method a concrete per-node return type
(such as a heterogeneously-typed tuple).

```wisp
(ns example)

(deftrait c0-type []
  (decltype RunType))

(impl [] (c0-type) [:int64_type]
  (deftype RunType Int64))

(impl [] (c0-type) [:bool_type]
  (deftype RunType Bool))

(deftrait expr-of-type [t]
  (decltype ExprType)
  (declmethod eval-expr [] (RunType t)))

(impl [n t] (expr-of-type t) [:int n]
  (deftype ExprType (RunType t))
  (defmethod eval-expr [] (literal n)))

(impl [t] (expr-of-type t) [:true_lit]
  (deftype ExprType (RunType t))
  (defmethod eval-expr [] true))

(impl [x t] (expr-of-type t) [:expr x]
  (deftype ExprType (RunType t))
  (defmethod eval-expr [] (eval-expr x)))

(deftrait arg-tuple []
  (decltype ArgTuple)
  (declmethod eval-args [] (ArgTuple this)))

(impl [] (arg-tuple) []
  (deftype ArgTuple (tuple))
  (defmethod eval-args []
    (new (tuple))))

(impl [a as] (arg-tuple) [a & as]
  (deftype ArgTuple (tuple (ExprType a) & (ArgTuple as)))
  (defmethod eval-args []
    (new (tuple (ExprType a) & (ArgTuple as))
         (eval-expr a) & (eval-args as))))

(deftrait call-tuple []
  (declmethod call-first [] Int64))

(impl [f args] (call-tuple) [:func_call f & args]
  (defmethod call-first []
    (get (eval-args args) 0)))

(impl [x] (call-tuple) [:expr x]
  (defmethod call-first []
    (call-first x)))

(impl [x] (call-tuple) [:return_stmt x]
  (defmethod call-first []
    (call-first x)))

(impl [s ss] (call-tuple) [s & ss]
  (defmethod call-first []
    (call-first s)))

(deftrait function [params ret]
  (declmethod run-fn [] Int64))

(impl [f params ret] (function params ret) f
  (match-def [rt fn pdefs stmts] [:func_def rt fn pdefs & stmts]
    (defmethod run-fn []
      (call-first stmts)))
  :no-default-defs)

(deftrait entry []
  (declmethod run-entry [] Int64))

(impl [f args] (entry) [:func_call f & args]
  (defmethod run-entry []
    (run-fn f)))

(root-expr test [node]
  (run-entry node))
```

```go
int64 foo(int64 a, bool b) { return a; }
int64 test() { return foo(42, true); }
```
```clojure
(clojure.core/defrecord Tuple1 [^boolean f0])
(clojure.core/defrecord Tuple2 [^long f0 ^boolean f1])
(clojure.core/defn test ^long []
  (.f0
    ^Tuple2 (clojure.core/let [^Tuple1 rest__bc5510 (new Tuple1 true)]
              (new Tuple2 42 (.f0 rest__bc5510)))))
```
