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
