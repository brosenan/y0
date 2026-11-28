# Constants, Types, `defrecord` Structs/Tuples, Field Access, and Java Interop

This specification covers compile-time constant evaluation (`defconst`,
`const`), associated types (`deftype`), `tuple` and `struct` compilation to
`defrecord` classes, `new` and `get`, Java types and static `call`, and `&`
tuple/struct splicing.

## Compile-Time Constants (`defconst` and `const`)

Constant expressions (including compile-time static Java calls and trait
`defconst`s) are evaluated at compile time and emitted as literal values.

```wisp
(ns example)

(deftrait typeof [t]
  (declconst label))

(impl [t f] (typeof t) [:func_call f]
  (defconst label (call "java.lang.String" "format" "fn:%s" (literal-name f))))

(root-expr test [node]
  (const (label node)))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defn test [] "fn:test")
```

```wisp
(ns example)

(root-expr test [node]
  (const (call "java.lang.Math" "max" 10 25)))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defn test [] 25)
```

## Tuples (`defrecord` with `f0`, `f1`, ... and `get`)

Tuple types emit deduplicated `(defrecord TupleN [f0 ...])` forms. `new` emits
`(->TupleN ...)` and `(get t i)` emits `(.fI t)`.

```wisp
(ns example)

(root-expr test [node a b]
  (let [p (new (tuple Int64 Int64) a b)]
    (+ (get p 0) (get p 1))))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defrecord Tuple2 [f0 f1])
(clojure.core/defn test [a b]
  (clojure.core/let [p (->Tuple2 a b)]
    (clojure.core/+ (.f0 p) (.f1 p))))
```

## Structs (`defrecord` with named fields and `get`)

Struct types emit deduplicated `(defrecord Struct_<fields> [...])` forms.
`(get s "field")` emits `(.field s)`.

```wisp
(ns example)

(deftrait type []
  (decltype Point))

(impl [t] (type) t
  (deftype Point (struct "x" Int64 "y" Int64)))

(root-expr test [node a b]
  (let [pt (new (Point node) a b)]
    (+ (get pt "x") (get pt "y"))))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defrecord Struct_x_y [x y])
(clojure.core/defn test [a b]
  (clojure.core/let [pt (->Struct_x_y a b)]
    (clojure.core/+ (.x pt) (.y pt))))
```

## Tuple & Struct Extension and `&` Splicing

Tuples and structs can extend a parent type with `&`, and `new`, `call`, and
operators can splice a tuple or struct suffix with `&`.

```wisp
(ns example)

(root-expr test [node a b c]
  (let [pair (new (tuple Int64 Int64) b c)
        triple (new (tuple Int64 & (tuple Int64 Int64)) a & pair)]
    (+ & triple)))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defrecord Tuple2 [f0 f1])
(clojure.core/defrecord Tuple3 [f0 f1 f2])
(clojure.core/defn test [a b c]
  (clojure.core/let [pair (->Tuple2 b c)
                     triple (clojure.core/let [rest pair]
                              (->Tuple3 a (.f0 rest) (.f1 rest)))]
    (clojure.core/let [rest triple]
      (clojure.core/+ (.f0 rest) (.f1 rest) (.f2 rest)))))
```

## Java Interop (`java`, `new`, and Static `call`)

`call` compiles to static Java method invocations (with varargs packing when
needed), and `(new (java "Class") ...)` compiles to `(new Class ...)`.

```wisp
(ns example)

(root-expr test [node a b]
  (call "java.lang.Math" "max" a b))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defn test [a b]
  (java.lang.Math/max a b))
```

```wisp
(ns example)

(root-expr test [node s]
  (new (java "java.lang.StringBuilder") s))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defn test [s]
  (new java.lang.StringBuilder s))
```
