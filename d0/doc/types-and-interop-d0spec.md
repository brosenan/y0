# Constants, Types, `defrecord` Structs/Tuples, Field Access, and Java Interop

This specification covers compile-time constant evaluation (`defconst`,
`const`), associated types (`deftype`), `tuple` and `struct` compilation to
type-hinted `defrecord` classes, `new` and `get`, Java types and static `call`,
and `&` tuple/struct splicing.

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
(clojure.core/defn test ^String [] "fn:test")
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
(clojure.core/defn test ^long [] 25)
```

## Tuples (`defrecord` with `f0`, `f1`, ... and `get`)

Tuple types emit deduplicated type-hinted `(defrecord TupleN [^long f0 ...])`
forms. `new` emits direct JVM constructor calls `(new TupleN ...)` and
`(get t i)` emits `(.fI t)`.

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
(clojure.core/defrecord Tuple2 [^long f0 ^long f1])
(clojure.core/defn test ^long [a b]
  (clojure.core/let [^Tuple2 p (new Tuple2 a b)]
    (clojure.core/+ (.f0 p) (.f1 p))))
```

## Structs (`defrecord` with named fields and `get`)

Struct types emit deduplicated type-hinted `(defrecord Struct_<fields> [...])`
forms. `(get s "field")` emits `(.field s)` (with target type hints wherever
needed to prevent JVM reflection).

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
(clojure.core/defrecord Struct_x_y [^long x ^long y])
(clojure.core/defn test ^long [a b]
  (clojure.core/let [^Struct_x_y pt (new Struct_x_y a b)]
    (clojure.core/+ (.x pt) (.y pt))))
```

## Nested Struct Field Access Type Hints

Because Clojure `defrecord` stores reference fields as `Object`, reading a
field from a nested struct attaches the nested record's type hint to avoid
reflection.

```wisp
(ns example)

(deftrait type []
  (decltype Point)
  (decltype Rect))

(impl [t] (type) t
  (deftype Point (struct "x" Int64 "y" Int64))
  (deftype Rect (struct "origin" (Point t) "end" (Point t))))

(root-expr test [node]
  (let [r (new (Rect node)
               (new (Point node) 1 2)
               (new (Point node) 3 4))]
    (+ (get (get r "origin") "x")
       (get (get r "end") "y"))))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defrecord Struct_x_y [^long x ^long y])
(clojure.core/defrecord Struct_origin_end [^Struct_x_y origin ^Struct_x_y end])
(clojure.core/defn test ^long []
  (clojure.core/let [^Struct_origin_end r (new Struct_origin_end (new Struct_x_y 1 2) (new Struct_x_y 3 4))]
    (clojure.core/+ (.x ^Struct_x_y (.origin r)) (.y ^Struct_x_y (.end r)))))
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
(clojure.core/defrecord Tuple2 [^long f0 ^long f1])
(clojure.core/defrecord Tuple3 [^long f0 ^long f1 ^long f2])
(clojure.core/defn test ^long [a b c]
  (clojure.core/let [^Tuple2 pair (new Tuple2 b c)
                     ^Tuple3 triple (clojure.core/let [^Tuple2 rest__bc5510 pair]
                                      (new Tuple3 a (.f0 rest__bc5510) (.f1 rest__bc5510)))]
    (clojure.core/let [^Tuple3 rest__fde097 triple]
      (clojure.core/+ (.f0 rest__fde097) (.f1 rest__fde097) (.f2 rest__fde097)))))
```

## Java Interop (`java`, `new`, and Static `call`)

`call` compiles to static Java method invocations (with varargs packing when
needed), and `(new (java "Class") ...)` compiles to `(new Class ...)`.

```wisp
(ns example)

(root-expr test [node a b]
  (let [p (new (tuple Int64 Int64) a b)]
    (call "java.lang.Math" "max" (get p 0) (get p 1))))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defrecord Tuple2 [^long f0 ^long f1])
(clojure.core/defn test ^long [a b]
  (clojure.core/let [^Tuple2 p (new Tuple2 a b)]
    (java.lang.Math/max (.f0 p) (.f1 p))))
```

```wisp
(ns example)

(root-expr test [node]
  (new (java "java.lang.StringBuilder") "hello"))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defn test ^java.lang.StringBuilder []
  (new java.lang.StringBuilder "hello"))
```
