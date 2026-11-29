# Cycle Detection and Automatic Function Extraction

Non-cyclic `D0` method calls inline directly along the AST. When a method call
re-enters an active `(method, node)` frame on the compilation stack, the
compiler automatically breaks the cycle by extracting the frame into a
type-hinted recursive Clojure function (`declare` + `defn`).

## Self-Recursive Method Extraction

```wisp
(ns example)

(deftrait typeof [t]
  (declmethod fact [Int64] Int64))

(impl [n t] (typeof t) n
  (defmethod fact [k]
    (if (<= k 1)
      1
      (* k (fact n (- k 1))))))

(root-expr test [node x]
  (fact node x))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/declare fact)
(clojure.core/defn fact ^long [^long k]
  (if (clojure.core/<= k 1)
    1
    (clojure.core/* k (fact (clojure.core/- k 1)))))
(clojure.core/defn test ^long [x]
  (fact x))
```

## Mutual Recursion and Tail-Call Optimization (`recur`)

When `is-even` calls `is-odd` and `is-odd` calls `is-even` on the same node,
cycle detection extracts the entry frame into a recursive function while
inlining the intermediate step cleanly. Direct self-calls in tail position are
automatically rewritten to Clojure `recur` so loops and tail-recursive
functions execute in $O(1)$ stack space.

```wisp
(ns example)

(deftrait typeof [t]
  (declmethod is-even [Int64] Bool)
  (declmethod is-odd [Int64] Bool))

(impl [n t] (typeof t) n
  (defmethod is-even [k]
    (if (= k 0) true (is-odd n (- k 1))))
  (defmethod is-odd [k]
    (if (= k 0) false (is-even n (- k 1)))))

(root-expr test [node x]
  (is-even node x))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/declare is-even)
(clojure.core/defn is-even [^long k]
  (if (clojure.core/= k 0)
    true
    (if (clojure.core/= (clojure.core/- k 1) 0)
      false
      (recur (clojure.core/- (clojure.core/- k 1) 1)))))
(clojure.core/defn test [x]
  (is-even x))
```

Self-tail-calls inside `let` bodies also rewrite to `recur`.

```wisp
(ns example)

(deftrait typeof [t]
  (declmethod sum-acc [Int64 Int64] Int64))

(impl [n t] (typeof t) n
  (defmethod sum-acc [k acc]
    (if (<= k 0)
      acc
      (let [next-acc (+ acc k)]
        (sum-acc n (- k 1) next-acc)))))

(root-expr test [node x]
  (sum-acc node x 0))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/declare sum-acc)
(clojure.core/defn sum-acc ^long [^long k ^long acc]
  (if (clojure.core/<= k 0)
    acc
    (clojure.core/let [next-acc (clojure.core/+ acc k)]
      (recur (clojure.core/- k 1) next-acc))))
(clojure.core/defn test ^long [x]
  (sum-acc x 0))
```

## Non-Cyclic Methods Continue to Inline

A non-cyclic method call does not emit any auxiliary `defn`.

```wisp
(ns example)

(deftrait typeof [t]
  (declmethod double-it [Int64] Int64))

(impl [n t] (typeof t) n
  (defmethod double-it [k]
    (+ k k)))

(root-expr test [node x]
  (double-it node x))
```

```go
int64 test() { return 0; }
```
```clojure
(clojure.core/defn test ^long [x]
  (clojure.core/+ x x))
```
