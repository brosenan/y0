# Function Types (`Fn`), Lambda Expressions (`fn`), and Application (`apply`)

This specification tests D0 first-class function types `(Fn [types...] ret)`,
contextual lambda compilation `(fn [params...] expr)` to `reify` instances of
fingerprinted `definterface fn-<hex8>` interfaces, and invocation via
`(apply f args...)`.

## Closures and Fingerprinted `definterface`

A `(Fn [Int64] Int64)` type emits a deterministic `definterface fn-<hex8>`
defining a single `call` method with primitive JVM parameter and return hints.
`(fn [x] ...)` receives its `Fn` type from the enclosing context (here, the
declared return type of `make-adder`) and compiles to `(reify fn-<hex8> ...)`.

```wisp
(ns example)

(deftrait typeof [t]
  (declmethod make-adder [Int64] (Fn [Int64] Int64)))

(impl [n t] (typeof t) n
  (defmethod make-adder [delta]
    (fn [x] (+ x delta))))

(root-expr test [node a b]
  (let [f (make-adder node a)]
    (apply f b)))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/definterface fn-b20d0b6b (^long call [^long a0]))
(clojure.core/defn test ^long [a b]
  (clojure.core/let [^fn-b20d0b6b f (clojure.core/reify fn-b20d0b6b
                                      (call [this__54c8b7 x] (clojure.core/+ x a)))]
    (.call f b)))
```

## Passing Lambdas as Method Parameters

Method parameter declarations propagate `(Fn ...)` types to call-site lambda
arguments.

```wisp
(ns example)

(deftrait typeof [t]
  (declmethod apply-twice [(Fn [Int64] Int64) Int64] Int64))

(impl [n t] (typeof t) n
  (defmethod apply-twice [f x]
    (let [g f]
      (apply g (apply g x)))))

(root-expr test [node x]
  (apply-twice node (fn [y] (* y 2)) x))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/definterface fn-b20d0b6b (^long call [^long a0]))
(clojure.core/defn test ^long [x]
  (clojure.core/let [^fn-b20d0b6b g (clojure.core/reify fn-b20d0b6b
                                      (call [this__54c8b7 y] (clojure.core/* y 2)))]
    (.call g (.call g x))))
```

## Storing Lambdas in Structs and `&` Splicing in `apply`

`new` propagates field/element `Fn` types to lambda arguments, emits
`definterface` declarations before dependent `defrecord`s, and `apply` supports
`&` tuple splicing.

```wisp
(ns example)

(root-expr test [node a b]
  (let [h (new (struct "op" (Fn [Int64 Int64] Int64)) (fn [x y] (+ x y)))
        args (new (tuple Int64 Int64) a b)]
    (apply (get h "op") & args)))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/definterface fn-235e6f0f (^long call [^long a0 ^long a1]))
(clojure.core/defrecord Struct_op [^fn-235e6f0f op])
(clojure.core/defrecord Tuple2 [^long f0 ^long f1])
(clojure.core/defn test ^long [a b]
  (clojure.core/let [^Struct_op h (new Struct_op
                                       (clojure.core/reify fn-235e6f0f
                                         (call [this__54c8b7 x y] (clojure.core/+ x y))))
                     ^Tuple2 args (new Tuple2 a b)]
    (clojure.core/let [^Tuple2 rest__fde097 args]
      (.call ^fn-235e6f0f (.op h) (.f0 rest__fde097) (.f1 rest__fde097)))))
```

## Variadic `Fn` Types and Zero-Allocation Variadic Lambdas

A `Fn` parameter vector can end with `& TupleType` (including `(Fn [& TupleType] Ret)`),
flattening the tuple's element types into the same canonical `fn-<hex8>`
interface. A matching `(fn [p1 ... & args] expr)` binds `args` as a virtual
tuple: `(get args i)` and `& args` compile directly to the underlying `call`
parameters with zero `Tuple` allocation.

```wisp
(ns example)

(deftrait typeof [t]
  (decltype MyArgs)
  (declmethod make-fn [] (Fn [& (MyArgs this)] Int64)))

(impl [n t] (typeof t) n
  (deftype MyArgs (tuple Int64 Int64))
  (defmethod make-fn []
    (fn [& args]
      (+ (get args 0) (get args 1)))))

(root-expr test [node a b]
  (apply (make-fn node) a b))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/definterface fn-235e6f0f (^long call [^long a0 ^long a1]))
(clojure.core/defn test ^long [a b]
  (.call ^fn-235e6f0f (clojure.core/reify fn-235e6f0f
                        (call [this__54c8b7 arg__97bdb9 arg__c7cd7a]
                          (clojure.core/+ arg__97bdb9 arg__c7cd7a)))
         a b))
```

```wisp
(ns example)

(deftrait typeof [t]
  (declmethod make-fn [] (Fn [Int64 & (tuple Int64 Int64)] Int64)))

(impl [n t] (typeof t) n
  (defmethod make-fn []
    (fn [first & rest]
      (+ first & rest))))

(root-expr test [node a b c]
  (apply (make-fn node) a b c))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/definterface fn-02ddd744 (^long call [^long a0 ^long a1 ^long a2]))
(clojure.core/defn test ^long [a b c]
  (.call ^fn-02ddd744 (clojure.core/reify fn-02ddd744
                        (call [this__54c8b7 first arg__97bdb9 arg__c7cd7a]
                          (clojure.core/+ first arg__97bdb9 arg__c7cd7a)))
         a b c))
```
