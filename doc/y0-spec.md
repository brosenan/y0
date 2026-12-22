# The $y_0$ Language Specification

This document specifies the static semantics of $y_0$ itself, as defined in
[y0.y0](y0.md). Every example block below is validated against `y0.y0` using
the `y0-lang` language configuration in `lang-conf.edn`.

Language: `y0-lang`

## Modules and Namespaces

A $y_0$ module begins with an `ns` declaration naming the module. Additional
namespaces that are referenced without being required (for example, target AST
namespaces) may be introduced with `:declare`.

```clojure
(ns example
  (:declare my-lang.ast))
```
```status
Success
```

## Deduction Rules and Facts

Deduction rules define predicates over terms. They come in three forms:
unconditional rules (`(all [vars...] head)`), conditional rules
(`(all [vars...] head <- conds...)`), and ground facts (`(fact head)`).

### Unconditional and Conditional Rules

A base rule binds the first argument of the predicate to a free variable so
that it matches any term. Specific rules may follow to specialize behavior on
concrete values or patterns.

```clojure
(ns example)

(all [x] (bit x ! "Expected a bit, received" x))
(fact (bit 0))
(fact (bit 1))

(all [x y] (same-bit x y) <-
     (bit x)
     (bit y)
     (= x y ! x "and" y "are not equal bits"))
```
```status
Success
```

### Rule Syntax Errors

The operator following the head of an `all` rule must be omitted, `<-`, or
`=>`. Any other operator is rejected.

```clojure
(ns example)

(all [x] (foo x) -> (bar x))
```
```status
ERROR: Invalid rule operator -> ; expected <- or => in (all [x] (foo ...) ...)
```

An `all` statement requires at least a binding vector and a rule head.

```clojure
(ns example)

(all [x])
```
```status
ERROR: all requires at least a binding vector and a rule head, got ([x]) in (all [x])
```

A deduction rule head must be a non-empty list.

```clojure
(ns example)

(all [x] 42)
```
```status
ERROR: Rule head must be a list, got 42 in (all [x] 42)
```

```clojure
(ns example)

(all [x] ())
```
```status
ERROR: Rule head cannot be empty in (all [x] ())
```

A `fact` takes exactly one argument (the head). Writing `<-` inside `fact` is
rejected because `fact` does not evaluate conditions (use `(all [] head <- ...)`
instead).

```clojure
(ns example)

(all [x] (foo x))
(fact (foo 1) <- (foo 2))
```
```status
ERROR: fact requires exactly one argument, got ((foo ...) <- (foo ...)) in (fact (foo ...) <- ...)
```

```clojure
(ns example)

(fact)
```
```status
ERROR: fact requires exactly one argument, got () in (fact)
```

### Predicate Name Restrictions

A predicate name must be a symbol and may not be a reserved $y_0$ keyword, a
built-in predicate, or a free variable bound by the same `all` rule.

```clojure
(ns example)

(all [x] (42 x))
```
```status
ERROR: Predicate name must be a symbol, got 42 in (all [x] (42 ...))
```

```clojure
(ns example)

(all [x] (given x))
```
```status
ERROR: Cannot define a rule for reserved y0 keyword given in (all [x] (given ...))
```

```clojure
(ns example)

(all [x y] (= x y))
```
```status
ERROR: Cannot redefine built-in predicate = in (all [x ...] (= ...))
```

```clojure
(ns example)

(all [p x] (p x))
```
```status
ERROR: Predicate name p cannot be a free variable bound by the same rule in (all [p ...] (p ...))
```

## Predicate Dispatch and Ordering Rules

Because $y_0$ dispatches predicates deterministically on their first argument,
top-level deduction rules must follow strict base-rule, specificity, and
non-conflict rules.

### Base-Rule-First Requirement

For any predicate whose name does not end with `?`, a base rule (whose first
argument is a free variable bound by that rule) must be defined before any
specific rule for that `(predicate, arity)` pair.

```clojure
(ns example)

(fact (foo 1))
```
```status
ERROR: A specific rule for (foo 1) is defined without first defining a base rule for predicate foo with arity 1 in (fact (foo ...))
```

### Predicates Ending in `?` and Arity

Predicates whose names end with `?` are exempt from the base-rule-first
requirement and may also take zero arguments.

```clojure
(ns example)

(fact (flag?))
(fact (special? :yes))

(assert
 (flag?)
 (special? :yes))
```
```status
Success
```

Non-`?` predicates require at least one argument.

```clojure
(ns example)

(fact (flag))
```
```status
ERROR: Predicate flag requires at least one argument in (flag) in (fact (flag))
```

### Multiple Arities

The same predicate name may be defined at multiple distinct arities; each
`(predicate, arity)` pair is tracked independently.

```clojure
(ns example)

(all [x] (p x))
(fact (p 1))
(all [x y] (p x y))
(fact (p 1 2))

(assert
 (p 1)
 (p 1 2))
```
```status
Success
```

### Specificity Ordering

More generic rules must be defined before more specific rules. Defining a
pattern like `(x & xs)` after `()` violates specificity ordering.

```clojure
(ns example)

(all [xs] (walk xs))
(fact (walk ()))
(all [x xs] (walk (x & xs)))
```
```status
ERROR: Rule (example/walk (_ ...)) must be defined before rule (example/walk ()) because it is more generic in predicate walk with arity 1
```

### Duplicate Rule Conflicts

Two rules for the same predicate and arity that have the same dispatch key
conflict and are rejected.

```clojure
(ns example)

(all [x] (color x))
(fact (color :red))
(fact (color :red))
```
```status
ERROR: The rule for (example/color :red) conflicts with a previous rule defining (example/color :red) in predicate color with arity 1
```

Defining two base rules for the same predicate also conflicts.

```clojure
(ns example)

(all [x] (color x))
(all [y] (color y))
```
```status
ERROR: The rule for (example/color _) conflicts with a previous rule defining (example/color _) in predicate color with arity 1
```

### Ambiguous List Pattern Exclusion

Within the same predicate, a fixed-size list pattern with a variable head (such
as `(a b)`) cannot coexist with a variadic form-list pattern (such as
`(foo & rest)`), because their generalizations are ambiguous.

```clojure
(ns example)

(all [x] (expr x))
(all [rest] (expr (foo & rest)))
(all [a b] (expr (a b)))
```
```status
ERROR: A rule with the pattern (_ _) cannot coexist with a rule with the pattern (foo & _) within the same predicate due to ambiguous generalizations in predicate expr with arity 1
```

## Binding Vectors and Lexical Scoping

Binding vectors in `all` and `exist` must be vectors of non-reserved symbols.
Inner `all` and `exist` blocks may shadow variables from outer scopes.

```clojure
(ns example)

(all [x y] (pair x y))
(all [x y]
     (nested x y) <-
     (exist [x]
            (pair x y)
            (exist [y]
                   (pair x y))))
```
```status
Success
```

Non-vector binding forms, non-symbol elements, and reserved keywords in binding
vectors are rejected.

```clojure
(ns example)

(all (x) (foo x))
```
```status
ERROR: Expected a vector of variable symbols, got (x) in (all (x) (foo ...))
```

```clojure
(ns example)

(all [123] (foo 123))
```
```status
ERROR: Binding variable must be a symbol, got 123 in (all [123] (foo ...))
```

```clojure
(ns example)

(all [exist] (foo exist))
```
```status
ERROR: Cannot bind reserved y0 keyword exist in (all [exist] (foo ...))
```

## Terms, Patterns, and Rest Tails (`&`)

Terms in $y_0$ may be integers, floats, booleans, strings, keywords, symbols,
lists, vectors, maps, and sets. Lists and vectors may end with `& tail` to
match or construct the remaining elements.

```clojure
(ns example)

(all [x] (val x))
(fact (val 42))
(fact (val 3.14))
(fact (val true))
(fact (val "hello"))
(fact (val :kw))
(fact (val {:a 1 :b #{2 3}}))
(all [h t] (val (h & t)))
(all [h t] (val [h & t]))
```
```status
Success
```

In a list or vector, `&` must be followed by exactly one element.

```clojure
(ns example)

(all [x] (bad x))
(all [x] (bad (x &)))
```
```status
ERROR: & must be followed by a single element, got () in (all [x] (bad ...))
```

```clojure
(ns example)

(all [x] (bad x))
(all [x y z] (bad [x & y z]))
```
```status
ERROR: & must be followed by a single element, got [y z] in (all [x ...] (bad ...))
```

## Conditions

Conditions appear in `<-` rule bodies and inside `assert` / `assert!` blocks.
Supported condition forms are goals, `exist`, `given`, `trace`, and debug
`(? ...)`.

```clojure
(ns example)

(all [x] (ok-val x))
(on-conflict [x] (ok-val x) ! "Duplicate ok-val" x)
(fact (ok-val 1))

(all [x]
     (check x) <-
     (trace
      (? "checking" x)
      (exist [y]
             (= y x)
             (given (fact (ok-val y))
                    (ok-val y)))))
```
```status
Success
```

Inside a top-level `assert`, predicates introduced locally via `given` are
visible within the `given` body.

```clojure
(ns example)

(on-conflict [x] (local-p x) ! "Duplicate local-p" x)
(on-conflict [x] (local-q? x) ! "Duplicate local-q?" x)

(assert
 (given (all [x] (local-p x))
        (local-p 1))
 (given (fact (local-q? 42))
        (local-q? 42)))
```
```status
Success
```

Conditions must be lists, and `exist` and `given` require their mandatory
arguments. Reserved keywords cannot be called as goal predicates.

```clojure
(ns example)

(all [x]
     (bad x) <-
     42)
```
```status
ERROR: Invalid condition 42 in (all [x] (bad ...) ...)
```

```clojure
(ns example)

(all [x]
     (bad x) <-
     (exist))
```
```status
ERROR: exist requires a binding vector, got () in (all [x] (bad ...) ...)
```

```clojure
(ns example)

(all [x]
     (bad x) <-
     (given))
```
```status
ERROR: given requires a statement, got () in (all [x] (bad ...) ...)
```

```clojure
(ns example)

(all [x]
     (bad x) <-
     (all x))
```
```status
ERROR: Invalid use of reserved y0 keyword all as a goal predicate in (all [x] (bad ...) ...)
```

## Why-Not Explanations (`!`, `!?`, `?`)

Failing deduction heads use `!` followed by an explanation, and may reference
the matched rule subject with `?`. Goal calls may also attach `!` explanations
that embed the underlying failure cause with `!?`.

```clojure
(ns example)

(all [x] (bit x ! x "is not a bit"))
(fact (bit 0))
(fact (bit 1))

(all [x] (wrapped x ! x "is not wrapped"))
(all [b]
     (wrapped (box b)) <-
     (bit b ! "invalid" ? "because:" !?))
```
```status
Success
```

A deduction rule with `<-` cannot also have `!` in its head.

```clojure
(ns example)

(all [x] (foo x))
(all [x]
     (foo (a x) ! "bad" x) <-
     (foo x))
```
```status
ERROR: A deduction rule with <- cannot also have ! in its head: (foo (a ...) ! ...) in (all [x] (foo ...) ...)
```

The cause placeholder `!?` is only valid inside a why-not explanation (after
`!`).

```clojure
(ns example)

(all [x] (foo x))
(all [x]
     (bar x) <-
     (foo !?))
```
```status
ERROR: !? can only be used inside a why-not explanation in (all [x] (bar ...) ...)
```

The subject placeholder `?` is only valid inside a rule where a subject is in
scope, not in a top-level `assert`.

```clojure
(ns example)

(all [x] (foo x))
(assert
 (foo ?))
```
```status
ERROR: ? can only be used inside a rule where a subject is in scope in (assert (foo ...))
```

## Built-in Predicates

$y_0$ provides 9 built-in predicates: `=` (arity 2), `inspect` (arity 2),
`replace-meta` (arity 3), `to-list` (arity 2), `to-vec` (arity 2),
`symbolize` (arity 3), `length` (arity 2), `re-match` (arity 2), and
`symbol-name` (arity 2).

```clojure
(ns example)

(assert
 (= 1 1)
 (inspect 42 :int)
 (inspect 3.14 :float)
 (inspect true :bool)
 (inspect "hi" :string)
 (inspect foo :symbol)
 (inspect :k :keyword)
 (inspect [1 2] :vector)
 (inspect (1 2) :list)
 (inspect #{1} :set)
 (inspect {:a 1} :map)
 (exist [x] (replace-meta [a] (f a) x))
 (exist [l] (to-list [1 2] l))
 (exist [v] (to-vec (1 2) v))
 (exist [s] (symbolize "ns" ["a" 1] s))
 (length [1 2 3] 3)
 (re-match "abc" "a.*")
 (symbol-name foo "foo"))
```
```status
Success
```

Calling a built-in predicate with the wrong number of arguments is rejected.

```clojure
(ns example)

(assert
 (= 1 2 3))
```
```status
ERROR: Built-in predicate = expects 2 arguments, but 3 were given in (assert (= ...))
```

When `inspect` is given a literal keyword as its second argument, it must be
one of the recognized $y_0$ term kinds.

```clojure
(ns example)

(assert
 (inspect 42 :number))
```
```status
ERROR: :number is not a valid inspect kind in (assert (inspect ...))
```

The second argument to `symbolize` must be a vector or a bound variable.

```clojure
(ns example)

(assert
 (exist [s] (symbolize "ns" "not-a-vec" s)))
```
```status
ERROR: Second argument to symbolize must be a vector or variable, got not-a-vec in (assert (exist ...))
```

The second argument to `re-match` must be a regex string or a bound variable.

```clojure
(ns example)

(assert
 (re-match "abc" 123))
```
```status
ERROR: Second argument to re-match must be a regex string or variable, got 123 in (assert (re-match ...))
```

## Assertions (`assert` and `assert!`)

Top-level `assert` and `assert!` blocks check conditions eagerly and verify
that any user predicate called inside them has already been defined at that
arity. Expected-failure assertions may attach `! ...` to any condition,
including `exist` and `given`.

```clojure
(ns example)

(all [x] (even-bit x ! x "is not 0"))
(on-conflict [x] (even-bit x) ! "Duplicate even-bit" x)
(fact (even-bit 0))

(assert
 (even-bit 0)
 (even-bit 1 ! 1 "is not 0")
 (exist [x] (= x 1) (even-bit x) ! 1 "is not 0")
 (given (fact (even-bit 2)) (even-bit 2)))

(assert!
 (even-bit 0))
```
```status
Success
```

Calling an undefined predicate (or a defined predicate with the wrong arity)
inside a top-level `assert` or `assert!` is rejected.

```clojure
(ns example)

(assert
 (no-such-pred 1 2))
```
```status
ERROR: Undefined predicate no-such-pred with arity 2 in (assert (no-such-pred ...))
```

```clojure
(ns example)

(all [x] (only-one x))
(assert
 (only-one 1 2))
```
```status
ERROR: Undefined predicate only-one with arity 2 in (assert (only-one ...))
```

By contrast, deduction rule bodies (`<-`) and translation rule bodies (`=>`)
allow forward references to predicates defined later in the module.

```clojure
(ns example)

(all [x]
     (caller x) <-
     (callee x))

(all [x] (callee x))
(fact (callee 1))

(assert
 (caller 1))
```
```status
Success
```

Every entry in an `assert` block must be a list condition.

```clojure
(ns example)

(assert
 :not-a-condition)
```
```status
ERROR: Assertion must be a list condition, got :not-a-condition in (assert :not-a-condition)
```

## Translation Rules (`=>`) and Extensible Statements

Translation rules have the form `(all [vars...] head => stmts...)` where `head`
is a non-empty list or vector pattern. Multiple translation rules may match the
same statement pattern, and top-level normal statements are accepted once a
matching translation rule has been defined.

```clojure
(ns example)

(all [x] (foo x ! x "is not foo"))
(on-conflict [x] (foo x) ! "Duplicate foo" x)
(all [x] (bar x ! x "is not bar"))
(on-conflict [x] (bar x) ! "Duplicate bar" x)

(all [x]
     (defoo x) =>
     (fact (foo x)))

(all [x]
     (defoo x) =>
     (fact (bar x)))

(all [x]
     [:def-vec x] =>
     (fact (foo x)))

(defoo alpha)
[:def-vec beta]
```
```status
Success
```

A top-level normal statement with no matching translation rule is rejected.

```clojure
(ns example)

(unknown-stmt 1 2)
```
```status
ERROR: No rules are defined to translate statement (unknown-stmt 1 2) and therefore it does not have any meaning
```

Translation rule heads must be non-empty lists or vectors.

```clojure
(ns example)

(all [x] () =>)
```
```status
ERROR: Translation rule head cannot be empty in (all [x] () ...)
```

```clojure
(ns example)

(all [x] x =>)
```
```status
ERROR: Translation rule head must be a non-empty list or vector, got x in (all [x] x ...)
```

### Variable Statements, Subject Statements, and Computed Predicates

Inside a translation rule or `given`, a bound variable or `?` may be used
directly as a statement, and a bound variable computed via `symbolize` may be
used as a predicate name.

```clojure
(ns example)

(all [x] (ok x))

(all [stmt]
     (run-stmt stmt) =>
     stmt)

(all [x p]
     (make-pred x) =>
     (assert!
      (symbolize "dynamic-stmts-ok" ["pred" x] p))
     (all [] (p x))
     (assert
      (given ?
             (p x))))
```
```status
Success
```

An unbound symbol cannot be used as a statement.

```clojure
(ns example)

(all [x]
     (my-stmt x) =>
     not-a-bound-var)
```
```status
ERROR: Symbol not-a-bound-var is not a valid statement (not a bound variable in scope) in (all [x] (my-stmt ...) ...)
```

## Meta-Programming with `with-meta`

`with-meta` binds meta-variables from ground values and substitutes them into a
body statement before applying it. Meta-variables may stand in for binding
vectors, rule heads, predicate names, or entire statements.

```clojure
(ns example)

(all [name params body]
     (defmacro name params body) =>
     (with-meta [$params params
                 $name name
                 $body body]
       (all $params
            ($name & $params) =>
            $body)))
```
```status
Success
```

`with-meta` requires an even-length `[symbol value ...]` vector and a single
body statement.

```clojure
(ns example)

(with-meta [$x]
  (assert (= 1 1)))
```
```status
ERROR: with-meta bindings must have an even number of elements; $x has no value in (with-meta [$x] (assert ...))
```

```clojure
(ns example)

(with-meta [$x 1])
```
```status
ERROR: with-meta requires a binding vector and a body statement, got ([$x ...]) in (with-meta [$x ...])
```

Using `?` in a top-level `with-meta` binding value (where no rule subject is in
scope) is rejected.

```clojure
(ns example)

(with-meta [$x ?]
  (assert (= 1 1)))
```
```status
ERROR: ? can only be used inside a rule where a subject is in scope in (with-meta [$x ...] (assert ...))
```

## Exports and Imports

`export` registers statements to be replayed when another module runs `import`.
An optional set of export keys may precede the `[imp exp]` symbol-mapping
vector, and `imp` is bound in the scope of the exported statements.

```clojure
(ns example)

(all [x] (word x ! x "is not a word"))
(on-conflict [x] (word x) ! "Duplicate word" x)

(all [w]
     (defword w) =>
     (fact (word w))
     (export #{:words w} [w' w]
             (all [] (word w') <- (word w))))

(all [m]
     (use-words m) =>
     (import m :words ! "Could not import words from" m))

(all [m]
     (use-all m) =>
     (import m))
```
```status
Success
```

`export` requires a 2-element `[imp exp]` vector (optionally preceded by a key
set) where `imp` is a symbol.

```clojure
(ns example)

(all [w]
     (defword w) =>
     (export [w]
             (fact (word w))))
```
```status
ERROR: export binding must be a 2-element vector [imp exp], got [w] in (all [w] (defword ...) ...)
```

```clojure
(ns example)

(all [w]
     (defword w) =>
     (export :not-a-set-or-vec [w' w]
             (fact (word w'))))
```
```status
ERROR: export requires an optional key set followed by [imp exp], got :not-a-set-or-vec in (all [w] (defword ...) ...)
```

`import` expects 1 or 2 arguments (plus an optional `!` explanation).

```clojure
(ns example)

(import)
```
```status
ERROR: import expects 1 or 2 arguments (module [key]), got () in (import)
```

```clojure
(ns example)

(import mod :k1 :k2)
```
```status
ERROR: import expects 1 or 2 arguments (module [key]), got (mod :k1 :k2) in (import mod :k1 ...)
```

## Debug Statements (`?`)

The `?` debug statement prints the predicate store (0 arguments) or a specific
predicate entry (1 argument), and works both at top level and nested inside
statements such as `given`.

```clojure
(ns example)

(?)
(? foo)

(assert
 (given (? foo)
        (= 1 1)))
```
```status
Success
```

Passing more than one argument to the `?` debug statement is rejected.

```clojure
(ns example)

(? a b)
```
```status
ERROR: ? debug statement takes 0 or 1 argument, got (a b) in (? a b)
```

## Custom Conflict Handlers (`on-conflict`)

`on-conflict` defines a custom conflict explanation for a predicate when two
rules collide on the same `arg-key`. Multiple `on-conflict` handlers may be
defined for the same predicate (ordered from generic to specific), and `?` and
`?prev` refer to the incoming and previous definitions respectively.

```clojure
(ns example)

(all [x t] (fn-def x t ! x "is not defined"))
(on-conflict [x _t] (fn-def x _t)
  ! "Conflicting definition for" x "in" ? ". Previous:" ?prev)
(on-conflict [k _t] (fn-def [:special k] _t)
  ! "Conflicting special definition for" k ". Previous:" ?prev)

(all [x t]
     (def-fn x t) =>
     (fact (fn-def x t)))
```
```status
Success
```

Any concrete predicate that has deduction rules generated dynamically inside a
translation rule (`=>`), `given`, or `export` must have an `on-conflict`
handler declared beforehand.

```clojure
(ns example)

(all [x] (p x ! x "is not p"))
(all [x]
     (def-p x) =>
     (fact (p x)))
```
```status
ERROR: Predicate p with arity 1 is defined dynamically without an on-conflict handler in (all [x] (def-p ...) ...)
```

`?prev` can only be used inside an `on-conflict` explanation.

```clojure
(ns example)

(all [x] (p x ! "bad" ?prev))
```
```status
ERROR: ?prev can only be used inside an on-conflict explanation in (all [x] (p ...))
```

`on-conflict` requires `!` followed by an explanation, and its head cannot
contain `!`.

```clojure
(ns example)

(on-conflict [x] (p x) "missing bang")
```
```status
ERROR: on-conflict requires ! followed by an explanation, got ("missing bang") in (on-conflict [x] (p ...) ...)
```

## Scoped Frames (`frame`)

`(frame cond...)` evaluates its conditions conjunctively in a derived child
predstore, allowing local definitions (via `given`) to shadow outer definitions
without conflicting.

```clojure
(ns example)

(all [x t] (typeof x t ! x "is undefined"))
(on-conflict [x _t] (typeof x _t) ! "Duplicate variable" x)

(fact (typeof a int))

(all [x t]
     (with-shadow x t) <-
     (frame
      (given (fact (typeof x t))
             (typeof x t))))

(assert
 (with-shadow a string)
 (typeof a int))
```
```status
Success
```

`frame` is a reserved `$y_0$` keyword and cannot be bound as a variable or used
as a user predicate name.

```clojure
(ns example)

(all [frame] (p frame))
```
```status
ERROR: Cannot bind reserved y0 keyword frame in (all [frame] (p ...))
```

Dynamic rules defined inside a `frame` still require an `on-conflict` handler
because conflicting definitions within the same frame remain possible.

```clojure
(ns example)

(all [x] (p x ! x "is not p"))
(all [x]
     (q x) <-
     (frame
      (given (fact (p x))
             (p x))))
```
```status
ERROR: Predicate p with arity 1 is defined dynamically without an on-conflict handler in (all [x] (q ...) ...)
```
