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

## Node Parameters and Recursive Cycle Keys

Method parameters declared with type `Node` receive parse-tree nodes at compile
time and are included in the cycle-detection key (and omitted from the runtime
Clojure `defn` parameter list).

When a method recurses on the *same* `Node` argument, cycle detection outlines
it into a recursive Clojure function taking only its runtime parameters:

```wisp
(ns example)

(deftrait c0-expr []
  (declmethod eval-lit [] Int64))

(deftrait c0-stmt []
  (declmethod run-stmt [Int64] Int64))

(deftrait repeater []
  (declmethod repeat-add [Node Int64] Int64))

(deftrait function [params ret]
  (declmethod run-with [Int64] Int64))

(deftrait call-driver []
  (declmethod drive [Int64] Int64))

(impl [n] (c0-expr) [:int n]
  (defmethod eval-lit [] (literal n)))

(impl [x] (c0-expr) [:expr x]
  (defmethod eval-lit [] (eval-lit x)))

(impl [x] (c0-stmt) [:return_stmt x]
  (defmethod run-stmt [k]
    (repeat-add x x k)))

(impl [n] (repeater) n
  (defmethod repeat-add [body k]
    (if (<= k 0)
      0
      (+ (eval-lit body) (repeat-add n body (- k 1))))))

(impl [f params ret] (function params ret) f
  (match-def [rt fn pdefs stmt] [:func_def rt fn pdefs stmt]
    (defmethod run-with [k]
      (run-stmt stmt k)))
  :no-default-defs)

(impl [f] (call-driver) [:func_call f]
  (defmethod drive [k] (run-with f k)))

(root-expr test [node x]
  (drive node x))
```

```go
int64 test() { return 7; }
```
```clojure
(clojure.core/declare repeat-add)
(clojure.core/defn repeat-add ^long [^long k]
  (if (clojure.core/<= k 0)
    0
    (clojure.core/+ 7 (repeat-add (clojure.core/- k 1)))))
(clojure.core/defn test ^long [x]
  (repeat-add x))
```

When a method calls itself on the *same* receiver node with a *different* `Node`
argument, the distinct `Node` argument produces a distinct cycle key, so it
inlines cleanly without triggering a false cycle:

```wisp
(ns example)

(deftrait step-node []
  (declmethod visit [Node] Int64))

(deftrait driver []
  (declmethod run-pair [Node] Int64))

(deftrait c0-stmt []
  (declmethod run-ret [Node] Int64))

(deftrait function [params ret]
  (declmethod run-fn [] Int64))

(deftrait call-driver []
  (declmethod drive [] Int64))

(impl [n] (step-node) [:int n]
  (defmethod visit [ctx] (literal n)))

(impl [a b] (step-node) [:add a b]
  (defmethod visit [ctx]
    (+ (run-pair ctx a) (run-pair ctx b))))

(impl [x] (step-node) [:expr x]
  (defmethod visit [ctx] (visit x ctx)))

(impl [p] (driver) p
  (defmethod run-pair [sub]
    (visit sub p)))

(impl [x] (c0-stmt) [:return_stmt x]
  (defmethod run-ret [ctx]
    (run-pair ctx x)))

(impl [f params ret] (function params ret) f
  (match-def [rt fn pdefs stmt] [:func_def rt fn pdefs stmt]
    (defmethod run-fn []
      (run-ret stmt f)))
  :no-default-defs)

(impl [f] (call-driver) [:func_call f]
  (defmethod drive [] (run-fn f)))

(root-expr test [node]
  (drive node))
```

```go
int64 test() { return 10 + 20; }
```
```clojure
(clojure.core/defn test ^long []
  (clojure.core/+ 10 20))
```
