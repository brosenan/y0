# Expressions

The examples in this sections will define a `D0` `root-expr` and then a dummy
$C_0$ function. The resulting Clojure code will be based on the `D0` root
expression, disregarding the body of the $C_0$ function.

For example:

```wisp
(ns example)

(root-expr "test" [node]
  42)
```

And here is an example:
```go
int32 test() { return 999; }
```
```clojure
(clojure.core/defn test ^long [] 42)
```

## Literals

`D0` literals are processed as literals in resulting Clojure code.

```wisp
(ns example)

(root-expr "test" [node]
  3.141592)
```

And here is an example:
```go
float64 test() { return 0.0; }
```
```clojure
(clojure.core/defn test ^double [] 3.141592)
```

## `let` Expressions

`D0` `let` expressions are translated to Clojure `let` expressions.

```wisp
(ns example)

(root-expr "test" [node]
  (let [a 1
        b a]
    b))
```

And here is an example:
```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defn test ^long []
  (clojure.core/let [a 1
                     b a]
    b))
```

## `if` Expressions

`D0` `if` expressions are translated to Clojure `if` expressions.

```wisp
(ns example)

(root-expr "test" [node]
  (if 1 2 3))
```

And here is an example:
```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defn test ^long []
  (if 1 2 3))
```

Boolean literals `true` and `false` are compiled directly as Clojure booleans.

```wisp
(ns example)

(root-expr test [node]
  (if true 1 2))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defn test ^long []
  (if true 1 2))
```

## Root Expression Parameters

Parameters declared after `node` in `root-expr` become parameters of the
generated Clojure function.

```wisp
(ns example)

(root-expr test [node a b]
  (+ a b))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defn test [a b]
  (clojure.core/+ a b))
```

## Operators

Arithmetic, comparison, and logical operators translate directly to their
`clojure.core` counterparts.

```wisp
(ns example)

(root-expr test [node x y]
  (min (max (+ x y) (- x y))
       (* (/ x y) (rem x y))))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defn test [x y]
  (clojure.core/min
    (clojure.core/max (clojure.core/+ x y) (clojure.core/- x y))
    (clojure.core/* (clojure.core// x y) (clojure.core/rem x y))))
```

```wisp
(ns example)

(root-expr test [node x y]
  (and (or (= x y) (not= x y))
       (not (and (> x y) (< x y) (>= x y) (<= x y)))))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defn test [x y]
  (clojure.core/and
    (clojure.core/or (clojure.core/= x y) (clojure.core/not= x y))
    (clojure.core/not
      (clojure.core/and
        (clojure.core/> x y)
        (clojure.core/< x y)
        (clojure.core/>= x y)
        (clojure.core/<= x y)))))
```
