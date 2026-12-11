# Mutable Values (`mutable`, `get`, and `let!`)

`D0` provides a first-class parametric `(mutable T)` type backed by a
type-hinted 1-element JVM primitive or object array (`^longs`, `^doubles`,
`^booleans`, or `^objects`), constructed with `(new (mutable T) init)`, read
with 1-argument `(get m)`, and mutated with `(let! [m val ...] expr)`.

## Mutable Primitives (`Int64`, `Float64`, `Bool`)

```wisp
(ns example)

(deftrait typeof [t]
  (declmethod bump [Int64] Int64))

(impl [n t] (typeof t) n
  (defmethod bump [x]
    (let [c (new (mutable Int64) x)]
      (let! [c (+ (get c) 1)]
        (get c)))))

(root-expr test [node x]
  (bump node x))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defn test ^long [x]
  (clojure.core/let [^longs c (clojure.lang.Numbers/long_array 1 (clojure.lang.RT/longCast x))]
    (do
      (clojure.lang.RT/aset c 0 (clojure.lang.RT/longCast (clojure.core/+ (clojure.lang.RT/aget c 0) 1)))
      (clojure.lang.RT/aget c 0))))
```

Multiple bindings in `let!` execute sequentially before evaluating the body,
and floating-point / boolean cells use `^doubles` and `^booleans` arrays.

```wisp
(ns example)

(deftrait typeof [t]
  (declmethod compute [] Float64))

(impl [n t] (typeof t) n
  (defmethod compute []
    (let [x (new (mutable Float64) 1.5)
          flag (new (mutable Bool) false)]
      (let! [x (+ (get x) 2.5)
             flag true]
        (if (get flag) (get x) 0.0)))))

(root-expr test [node]
  (compute node))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defn test ^double []
  (clojure.core/let [^doubles x (clojure.lang.Numbers/double_array 1 1.5)
                     ^booleans flag (clojure.lang.Numbers/boolean_array 1 false)]
    (do
      (clojure.lang.RT/aset x 0 (clojure.lang.RT/doubleCast (clojure.core/+ (clojure.lang.RT/aget x 0) 2.5)))
      (clojure.lang.RT/aset flag 0 true)
      (if (clojure.lang.RT/aget flag 0)
        (clojure.lang.RT/aget x 0)
        0.0))))
```

## Mutable Structs

A `(mutable (struct ...))` cell stores its value in an `^objects` array, and
1-argument `(get cell)` preserves the inner struct type so subsequent field
accesses receive the exact `defrecord` type hint with zero reflection.

```wisp
(ns example)

(deftrait typeof [t]
  (declmethod move [] Int64))

(impl [n t] (typeof t) n
  (defmethod move []
    (let [p (new (mutable (struct "x" Int64 "y" Int64))
                 (new (struct "x" Int64 "y" Int64) 1 2))]
      (let! [p (new (struct "x" Int64 "y" Int64)
                    (+ (get (get p) "x") 10)
                    (+ (get (get p) "y") 20))]
        (+ (get (get p) "x") (get (get p) "y"))))))

(root-expr test [node]
  (move node))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defrecord Struct_x_y [^long x ^long y])
(clojure.core/defn test ^long []
  (clojure.core/let [^objects p (clojure.core/let [^objects cell__a010a3 (clojure.lang.RT/object_array 1)]
                                  (do
                                    (clojure.lang.RT/aset cell__a010a3 0 (new Struct_x_y 1 2))
                                    cell__a010a3))]
    (do
      (clojure.lang.RT/aset p 0 (new Struct_x_y
                                     (clojure.core/+ (.x ^Struct_x_y (clojure.lang.RT/aget p 0)) 10)
                                     (clojure.core/+ (.y ^Struct_x_y (clojure.lang.RT/aget p 0)) 20)))
      (clojure.core/+ (.x ^Struct_x_y (clojure.lang.RT/aget p 0))
                      (.y ^Struct_x_y (clojure.lang.RT/aget p 0))))))
```
