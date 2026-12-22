  * [Variable Bindings](#variable-bindings)
  * [Rule Parsing](#rule-parsing)
    * [Trivial Rules](#trivial-rules)
    * [Providing Why-Not-Explanations](#providing-why-not-explanations)
  * [Handling Statements](#handling-statements)
    * [Reporting Unhandled Statements](#reporting-unhandled-statements)
  * [Tree Decoration](#tree-decoration)
    * [Tracing Definitions](#tracing-definitions)
      * [Definition Tracking through Translation Rules](#definition-tracking-through-translation-rules)
      * [Tracking Definitions for `given` Conditions](#tracking-definitions-for-`given`-conditions)
      * [Propagating `:def` through Exports and Imports](#propagating-`:def`-through-exports-and imports)
      * [Propagating `:def` to Rule Bodies](#propagating-`:def`-to-rule-bodies)
    * [Updating Decorations](#updating-decorations)
  * [Failure Instrumentation](#failure-instrumentation)
  * [Custom Conflict Messages (`on-conflict`)](#custom-conflict-messages-(`on-conflict`))
  * [Frames (`frame`)](#frames-(`frame`))
```clojure
(ns y0.rules-test
  (:require
   [midje.sweet :refer [=> fact]]
   [y0.builtins :refer [add-builtins]]
   [y0.core :refer [! <- all export given import] :as y0]
   [y0.explanation :refer [explanation-to-str]]
   [y0.predstore :refer [get-statements-to-match match-rule]]
   [y0.rules :refer [*error-target* *on-goal-failure* add-rule
                     apply-normal-statement apply-statements new-vars
                     satisfy-goal]]
   [y0.status :refer [->s let-s ok]]
   [y0.unify :refer [reify-term]]))

```
This module is responsible for rules and their interpretation.

## Variable Bindings

The term _variable binding_ refers to the matching between a symbol representing a variable
and the underlying variable (an `atom`). Variable bindings are represented programatically as
Clojure maps, with the symbols being keys and the atoms being the values.

In $y_0$, new variable bindings are introduced using vectors of symbols. Each symbol is
assigned a fresh variable (`(atom nil)`).

The function `new-vars` takes a binding and a vector of symbols and returns the binding updated
with the new fresh variables.
```clojure
(fact
 (let [var-binding (new-vars {} '[foo bar baz])]
   (get var-binding 'foo) => #(instance? clojure.lang.Atom %)
   @(get var-binding 'foo) => nil?
   (get var-binding 'bar) => #(instance? clojure.lang.Atom %)
   @(get var-binding 'bar) => nil?
   (get var-binding 'baz) => #(instance? clojure.lang.Atom %)
   @(get var-binding 'baz) => nil?))

```
`new-vars` override any existing variables in the bindings.
```clojure
(fact
 (let [var-binding (new-vars {'foo (atom 3)} '[foo])] 
   @(get var-binding 'foo) => nil?))

```
## Rule Parsing

The function `add-rule` takes a predstore, an s-expression which represents a logic rule and
an initial varmap and returns a status containing the predstore, with the rule added.

### Trivial Rules

A trivial rule has the form: `(all [bindings...] head)`. Its means that for all possible goals
that replace the symbols in `bindings...` in `head` are satisfied.

To make this more clear, let us work through an example. Let us define predicate `amount`,
which matches an "amount" to a given number. `0` is matched with `:zero`, `1` is matched with
`:one` and anything else is matched with `:many`.

We define this predicate through three rules, defined here `amount0`, `amount1` and
`amount-base`.
```clojure
(def amount0 `(all [] (amount 0 :zero)))
(def amount1 `(all [] (amount 1 :one)))
(def amount-base `(all [x] (amount x :many)))

```
Note that in the first two rules, the list of bindings is empty, because the rule matches a
concrete value. The third matches any value, and so a binding of the symbol `x` is used.

Now we use `add-rule` three times to create a predstore consisting of this predicate. Note that
We add the base-rule first to comply with the [rules for defining rules](predstore.md#predicate-definitions).
The predstore should have rules to match goals of the form `(amount x y)`.
```clojure
(fact
 (let-s [ps (->s (ok {})
                 (add-rule amount-base {})
                 (add-rule amount0 {})
                 (add-rule amount1 {}))
         x (ok nil atom)
         r0 (match-rule ps `(amount 0 ~x))
         r1 (match-rule ps `(amount 1 ~x))
         r2 (match-rule ps `(amount 2 ~x))]
        (do (def amount-ps ps)  ;; for future reference
            (def amount-r0 r0)
            (def amount-r1 r1)
            (def amount-r2 r2)
            (ok nil))) => {:ok nil}
 amount-r0 => fn?
 amount-r1 => fn?
 amount-r2 => fn?)

```
A rule's body is a function that takes a goal, a "why not" explanation and the predstore as parameters.
It tries to _satisfy_ the goal by finding an assignment for its variables. It returns a status.
`{:ok nil}` means that the goal was satisfied. In such a case, the free variables in the goal are bound
to the result.
```clojure
(fact
 (let [x (atom nil)
       goal `(amount 0 ~x)]
   (amount-r0 goal ["just-because"] amount-ps) => {:ok nil}
   @x => :zero)
 (let [x (atom nil)
       goal `(amount 2 ~x)]
   (amount-r2 goal ["just-because"] amount-ps) => {:ok nil}
   @x => :many))

```
However, if the given goal does not match the rule's head, an `:err` with the reason wny not is
returned.
```clojure
(fact
 (let [goal `(amount 2 :two)]
   (amount-r2 goal '(just-because) amount-ps) => {:err '(just-because)}))

```
Calls to rules are independent. A rule can be called with different values each time independently.
```clojure
(fact
 (let [x1 (atom nil)
       x2 (atom nil)]
   (amount-r2 `(amount 2 ~x1) ["because-of-1"] amount-ps) => {:ok nil}
   @x1 => :many
   (amount-r2 `(amount 3 ~x2) ["because-of-2"] amount-ps) => {:ok nil}
   @x2 => :many))

```
The function `satisfy-goal` takes a predstore, a goal and a why-not explanation. On success it
returns `(:ok nil)` and assigns the assigns values to free variables in the goal.
```clojure
(fact
 (let [x (atom nil)]
   (satisfy-goal amount-ps `(amount 1 ~x) ["just-because"]) => {:ok nil}
   @x => :one))

```
On failure it returns the given explanation.
```clojure
(fact
 (satisfy-goal amount-ps `(amount 1 :uno) ["just-because"]) => {:err ["just-because"]})

```
### Providing Why-Not Explanations

If the goal sequence contains a `!` symbol, the goal to be evaluated is everything to the left of
the `!`.
```clojure
(fact
 (let [x (atom nil)]
   (satisfy-goal amount-ps `(amount 1 ~x ! "some explanation") ["just-because"]) => {:ok nil}
   @x => :one))

```
The terms after the `!` override the provided why-not explanation in case of a failure.
```clojure
(fact
 (satisfy-goal amount-ps `(amount 1 :uno ! "the" "correct" "explanation") ["with some context"]) =>
 {:err ["the" "correct" "explanation" "with some context"]})

```
A rule can provide its own why not explanation. Rules can be provided to always fail, providing
an explanation. This is useful, for example, when rules are provided to cover all "valid" special
cases, but we want to make the default fail with a proper explanation, e.g., x is not a valid y.

Creating a failing rule is done by placing a `!` in its head. If there is any context provided,
it is appended to the explanation.

To demonstrate this, we extend the `amount` example to have a failing case for `-1`.
```clojure
(fact
 (let [x (atom nil)]
   (->s (ok amount-ps)
        (add-rule `(all [x] (amount -1 x ! "Cannot have negative amounts")) {})
        (satisfy-goal `(amount -1 ~x) ["with some context"]))) =>
 {:err ["Cannot have negative amounts" "with some context"]})

```
The provided explanation may contain variables shared with the head. These make the explanation
refer to the arguments that were given. For example, the following rule takes a 1-place vector
and explains that it cannot provide an amount for a vector containing that value.
```clojure
(fact
 (let [y (atom nil)
       status (->s (ok amount-ps)
                   (add-rule `(all [x xs y] (amount [x y0.core/& xs] y ! "Cannot provide an amount for a vector containing" x)) {})
                   (satisfy-goal `(amount [6] ~y) ["with some context"]))]
   (explanation-to-str (:err status)) =>
   "Cannot provide an amount for a vector containing 6 with some context"))

```
## Handling Statements

A full account of the handling of statements and translation rules is given
[here](statements.md). Here, however, we describe behavior that cannot be
properly tested internally, from within $y_0$.

### Reporting Unhandled Statements

$y_0$ statements can be of any shape and form (so long that they are
representable as EDN s-expressions). However, they only have meaning if they
are either of one of the two statements types that have built-in behavior
(namely, `all` or `assert`), or if there is a translation rule that operates
on them.

Because other statements have no effect, we make them illegal. This makes
sure that every statement is accounted for and avoids situations where a
translation rule that should have acted on a family of statements actually
fails to do so because it got the pattern wrong.

The function `apply-normal-statement` is responsible for handling "normal"
statements, i.e., statements that are not explicitly understood by $y_0$. It
takes a predstore, the statement and a map of variables and returns the
updated predstore, after applying all relevant translation rules and thus
adding all resulting statements.

`apply-normal-statement` succeeds if the statement matches at least on
translation rule.
```clojure
(fact
 (let [x (atom nil)
       status (->s (ok {})
                   (add-rule `(all [x] (my-stmt x) y0/=> (assert (= x x))) {})
                   (apply-normal-statement `(my-stmt 123) {}))]
   (:err status) => nil?))

```
However, without first introducing a translation rule, the statement is
pointless and therefore not allowed.
```clojure
(fact
 (let [x (atom nil)
       status (->s (ok {})
                   (apply-normal-statement `(my-stmt 123) {}))]
   (:err status) =>
   ["No rules are defined to translate statement" `(my-stmt 123)
    "and therefore it does not have any meaning"]))

```
## Tree Decoration

One of the benefits of having a declarative language for defining the
semantics of programming languages is that it can be used to retrieve
semantic information about a program automatically, without the need to
explicitly program this for every language.

In $y_0$, every time a rule is applied to a node in the parse tree, some
semantic information can be gathered. If the tree node has
[mutable decorations](polyglot_loader.md#optional-decoration), they will be
updated with information about the application of this rule.

### Tracing Definitions

One of the primary goals of parse-tree decorations is to connect nodes to
their definitions. One of the benefits of $y_0$ is that it makes definitions
first class citizens with the use of translation rules and `given`
conditions.

However, the given a rule that applies to a node, it is still not trivial to
tell which of the many things that can be considered a "definition" is the
most useful to the user. This is because some statements are generated by the
language definition (using translation rules) and are therefore not useful
for the user, since they are not part of their source code.

We can overcome this problem by tracing the translation rules back to the
original statement, which (almost) definitely originates from the user's
code. Unfortunately, this is not necessarily a good solution either, because
in some cases translation rules are used to deconstruct large statements
(e.g., a class definition in an OOP language) into smaller statements. In
these cases tracing all the way down the translation rule chain would result
connecting everything that is defined in that large definition (e.g., methods
of the class) to that large definition rather to its components.

The solve this problem by first marking tree nodes of user-generated source
files using [decorations](polyglot_loader.md#optional-decoration). Then, we
track definitions of statements (including rules) through translation rules
and `given` definitions.

We define the helper function `decorated` to add empty decorations to a
specific node, marking it as a node in the user's source-code.
```clojure
(defn- decorated [node]
  (vary-meta node #(-> %
                       (assoc :matches (atom {}))
                       (assoc :refs (atom nil)))))

```
In this subsection we discuss the details of this tracking, and in the
following subsections we discuss how these tracked definitions are being
used.

#### Definition Tracking through Translation Rules

When a statement is derived from a decorated statement, the source statement
is marked as the generated statement's `:def` meta property.
```clojure
(fact
 (let-s [ps (->s (ok {})
                 (add-rule `(all [x] (foo x) y0/=> (bar x)) {})
                 (add-rule `(all [x] (bar x) y0/=>) {})
                 (apply-normal-statement (decorated `(foo 42)) {}))
         stmts (ok ps get-statements-to-match `(bar ~(atom nil)))]
        (-> stmts first meta :def)) => `(foo 42))

```
If the source statement is not decorated but its first argument is, the first
argument is taken as the `:def`.
```clojure
(fact
 (let-s [ps (->s (ok {})
                 (add-rule `(all [x] (foo x) y0/=> (bar x)) {})
                 (add-rule `(all [x] (bar x) y0/=>) {})
                 (apply-normal-statement `(foo ~(decorated `baz)) {}))
         stmts (ok ps get-statements-to-match `(bar ~(atom nil)))]
        (-> stmts first meta :def)) => `baz)

```
This should also work when the first argument is a variable.
```clojure
(fact
 (let-s [ps (->s (ok {})
                 (add-rule `(all [x] (foo x) y0/=> (bar x)) {})
                 (add-rule `(all [x] (bar x) y0/=>) {})
                 (apply-normal-statement `(foo ~(atom (decorated `baz))) {}))
         stmts (ok ps get-statements-to-match `(bar ~(atom nil)))]
        (-> stmts first meta :def)) => `baz)

```
If the first argument is also not decorated, the `:origin` of the source is
taken.
```clojure
(fact
 (let-s [ps (->s (ok {})
                 (add-rule `(all [x] (foo x) y0/=> (bar x)) {})
                 (add-rule `(all [x] (bar x) y0/=>) {})
                 (apply-normal-statement (with-meta `(foo 42) {:origin :quux}) {}))
         stmts (ok ps get-statements-to-match `(bar ~(atom nil)))]
        (-> stmts first meta :def)) => :quux)

```
#### Tracking Definitions for `given` Conditions

If a statement is created within a `given` condition in a deduction rule, the
rule's _subject_ (i.e., the predicate's first argument) is considered the
definition.

Testing this functionality is a bit tricky. We will define a predicate
`check` with a custom function, which will bind to its argument the internal
scope (`ps`) it is handed. Then we will define the following rule:

```clojure
(all [x]
     (foo x) <-
     (given (bar x)
            (check ps')))
```

where `ps'` is an extrernally-provided free variable. With that, we will
evaluate predicate `(foo 42)`, and inspect the result we receive. The
returned predstore should contain statement `(bar 42)`, and its `:def` should
point to 42.
```clojure
(fact
 (let-s [ps' (ok nil atom)
         ps (->s (ok {{:name "y0.rules-test/check"
                       :arity 1} {{} (fn [goal _why-not ps]
                                       (let [[_check ps'] goal]
                                         (reset! ps' ps)
                                         (ok nil)))}})
                 (add-rule `(all [x] (bar x) y0/=>) {})
                 (add-rule `(all [x]
                                 (foo x) <-
                                 (given (bar x)
                                        (check ps'))) {`ps' ps'}))
         foo-rule (match-rule ps `(foo 42))
         _ (foo-rule `(foo 42) "just because" ps)]
        (-> @ps'
            (get-statements-to-match `(bar ~(atom nil)))
            first
            meta
            :def)) => 42)

```
#### Propagating `:def` through Exports and Imports

If a definition in one module is exported to another module through the
`export` and `import` statements, the imported rules should be traced to the
statements that created them in the exporting module.

Since `export` statements are typically generated by translation rules, the
logic described above should make sure the `export` statements themselves
have `:def` annotations. Therefore, all that is left to do is to make sure
that this same `:def` value is propagated to the imported statements.

In the following example we create an `export` statement with some `:def`
value. Then we apply an `import` statement and check that the `:def` value
has propagated to the rules it generated.
```clojure
(fact
 (let-s [ps (apply-statements [`(all [x] (foo x ! x "is not foo"))
                               (with-meta `(export [x' x]
                                                   (all []
                                                        (foo x') <- (foo x)))
                                 {:def `y})
                               `(import some-ns/y0.rules-test)] {} {})
         r (match-rule ps `(foo ~'some-ns/x))]
        (-> r meta :def)) => `y)

```
#### Propagating `:def` to Rule Bodies

Finally, in order for rules to have access to their definition, the `:def`
meta property needs to propagate all the way to the rule's body (the rule
function).

To demonstrate this we create a translation rule that results in a deduction
rule. We then add a statement that triggers this rule and extract the rule to
see that the rule has a `:def` meta property that points to the statement.
```clojure
(fact
 (let-s [ps (->s (ok {})
                 (add-rule `(all [x] (foo x) y0/=> (all [] (bar x))) {})
                 (add-rule `(all [x] (bar x)) {})
                 (apply-normal-statement (decorated `(foo 42)) {}))
         rule (match-rule ps `(bar 42))]
        (-> rule meta :def)) => `(foo 42))

```
### Updating Decorations

In this subsection we discuss how mutable decorations are being updated. When
a goal is evaluated, if the goal's _subject_ (its first argument) has mutable
decorations, they are updated to add information about the goal being
evaluated.

In the following example we define predicate `p`, which takes a subject and
two more arguments. We then call it with a `decorated` subject and observe
the annotations.
```clojure
(fact
 (let-s [ps (add-rule {} `(all [x y z] (p x y z)) {})
         node (ok `foo decorated)
         _ (satisfy-goal ps `(p ~node bar baz) ["Something went wrong"])]
        (-> node meta :matches deref reify-term) =>
        {`p {:args [`bar `baz]
             :def nil}}))

```
Here we can see that the `:matches` decoration is updated with a new key, the
name `p` of the predicate that matched this node. The corresponding value is
a map with two elements: `:args`, containing the other arguments in the goal,
and `:def` which is `nil` in this case and will be discussed next.

If the rule we are applying has a `:def` meta property, the node this
property points to becomes the value of the `:def` element in the `:matches`
decoration.
```clojure
(fact
 (let-s [ps (add-rule {} (with-meta `(all [x y z] (p x y z))
                           {:def `(some def)}) {})
         node (ok `foo decorated)
         _ (satisfy-goal ps `(p ~node bar baz) ["Something went wrong"])]
        (-> node meta :matches deref reify-term) =>
        {`p {:args [`bar `baz]
             :def `(some def)}}))

```
If in addition, the definition node is `decorated`, the subject node is added
to the definition node's `:refs`.
```clojure
(fact
 (let-s [def (ok `(some def) decorated)
         ps (add-rule {} (with-meta `(all [x y z] (p x y z))
                           {:def def}) {})
         node (ok `foo decorated)
         _ (satisfy-goal ps `(p ~node bar baz) ["Something went wrong"])]
        (do
          (-> node meta :matches deref reify-term) =>
          {`p {:args [`bar `baz]
               :def `(some def)}}
          (-> def meta :refs deref) => [node])))

```
If a predicate that matched a node emits an explanation (i.e., has a `!` in
its head), that explanation is added to the decoration, as the `:err` key in
that predicate's entry in `:matches`.
```clojure
(fact
 (let-s [ps (add-rule {} (with-meta `(all [x y z]
                                          (p x y z
                                             ! "some explanation for" x))
                           {:def `(some def)}) {})
         node (ok `foo decorated)]
        (do (satisfy-goal ps `(p ~node bar baz) nil)
            (-> node meta :matches deref reify-term))) =>
 {`p {:args [`bar `baz]
      :def `(some def)
      :err ["some explanation for" `foo]}})

```
An error is also reported if the predicate itself does not emit an
explanation, but rather fails to unify against the given arguments.
```clojure
(fact
 (let-s [ps (add-rule {} (with-meta `(all [x]
                                          (p x 1))
                           {:def `(some def)}) {})
         node (ok `foo decorated)]
        (do (satisfy-goal ps `(p ~node 2 ! "this should be 1") nil)
            (-> node meta :matches deref reify-term))) =>
 {`p {:args [2]
      :def `(some def)
      :err ["this should be 1"]}})

```
The same applies to builtin predicates.
```clojure
(fact
 (let-s [ps (->s (ok {})
                 (ok add-builtins)
                 (add-rule (with-meta `(all [x y]
                                            (p x y) <-
                                            (y0/= x y ! x "is not the same as" y))
                             {:def `(some def)}) {}))
         node (ok `foo decorated)]
        (do (satisfy-goal ps `(p ~node bar ! "comparing node to bar") nil)
            (-> node meta :matches deref reify-term))) =>
 {`p {:args [`bar]
      :def `(some def)}
  `y0/= {:args [`bar]
         :def nil
         :err [`foo "is not the same as" `bar "comparing node to bar"]}})

```
Inside the body of a `<-` deduction rule or `=>` translation rule, `?` is
bound to the matched subject node itself, preserving its `:matches`
decoration atom so helper predicates can decorate the subject directly.
```clojure
(fact
 (let-s [ps (->s (ok {})
                 (add-rule `(all [x t] (tag x t)) {})
                 (add-rule `(all [x t] (p x t ! "not a pair")) {})
                 (add-rule `(all [a b t]
                                 (p [:pair a b] t) <-
                                 (tag y0/? t)) {}))
         node (ok [:pair `x `y] decorated)
         _ (satisfy-goal ps `(p ~node `int) nil)]
        (-> node meta :matches deref reify-term keys set)) =>
 #{`p `tag})

(fact
 (let-s [ps (->s (ok {})
                 (add-rule `(all [x t] (tag x t)) {})
                 (add-rule `(all [a t]
                                 [:def a t] y0/=>
                                 (y0/assert (tag y0/? t))) {}))
         node (ok [:def `foo `int] decorated)
         _ (apply-statements [node] ps {})]
        (-> node meta :matches deref reify-term)) =>
 {`tag {:args [`int] :def nil}})

```
## Failure Instrumentation

To support tooling such as IDE autocompletion, `$y_0$` provides a dynamic
hook `*on-goal-failure*`. When bound to a callback function, it is invoked
whenever a goal fails (either during `match-rule` or rule evaluation) or when
a normal statement has no matching translation rules, receiving the failed
goal/statement along with the exact `ps` in effect at that point.
```clojure
(fact
 (let [events (atom [])
       {:keys [ok]} (->s (ok {})
                         (add-rule `(all [x] (inner x ! x "is not valid")) {})
                         (add-rule `(all [x] (outer x) y0/<-
                                         (y0/given (y0/fact (inner local-ok))
                                                   (inner x))) {}))]
   (binding [*on-goal-failure* #(swap! events conj %)]
     (satisfy-goal ok `(outer missing) nil))
   (count @events) => 2
   ;; Inner failure sees the local `given` fact in its `ps`.
   (:kind (first @events)) => :goal
   (:goal (first @events)) => `(inner missing)
   (-> (first @events) :ps
       (get {:name (str `inner) :arity 1})
       (contains? {:symbol (str `local-ok)})) => true
   ;; Outer failure sees the outer `ps` without the local fact.
   (:goal (second @events)) => `(outer missing)
   (-> (second @events) :ps
       (get {:name (str `inner) :arity 1})
       (contains? {:symbol (str `local-ok)})) => false))

```
Rejecting deduction rules (those with `!` in their head) are tagged with
`:reject? true` in their metadata, while normal rules have `:reject? false`.
```clojure
(fact
 (let [{:keys [ok]} (->s (ok {})
                         (add-rule `(all [x] (p x ! "bad")) {})
                         (add-rule `(all [] (p good)) {})
                         (add-rule `(all [] (p bad ! "explicitly bad")) {}))
       pd (get ok {:name (str `p) :arity 1})]
   (-> pd (get {}) meta :reject?) => true
   (-> pd (get {:symbol (str `good)}) meta :reject?) => false
   (-> pd (get {:symbol (str `bad)}) meta :reject?) => true))

```
When a normal statement has no matching translation rules, `*on-goal-failure*`
is invoked with `:kind :translation`.
```clojure
(fact
 (let [events (atom [])
       {:keys [ok]} (add-rule {} `(all [x] (known x) y0/=>) {})]
   (binding [*on-goal-failure* #(swap! events conj %)]
     (apply-statements `[(unknown 1)] ok {}))
   (count @events) => 1
   (:kind (first @events)) => :translation
   (:statement (first @events)) => `(unknown 1)
   (contains? (:ps (first @events))
              {:translations {:list 2 :symbol (str `known)}}) => true))

```
## Custom Conflict Messages (`on-conflict`)

A predicate can define one or more `on-conflict` handlers (ordered by
specificity, just like deduction rules) to produce domain-specific error
messages when two rules collide on the same `arg-key`. Within the
explanation, `?` refers to the incoming conflicting definition (`:def` /
`:origin`) and `?prev` refers to the existing definition it collided with.
```clojure
(fact
 (let [def1 (with-meta `(def-fn foo 1) {:path "/a.c0" :start 1000001 :end 1000010})
       def2 (with-meta `(def-fn foo 2) {:path "/a.c0" :start 2000001 :end 2000010})
       {:keys [ok]} (apply-statements
                     `[(all [f t] (fn-def f t ! f "is undefined"))
                       (y0/on-conflict [f t] (fn-def f t)
                                       y0/! "Duplicate function" f "in" y0/? "conflicts with" y0/?prev)
                       (all [f t] (def-fn f t) y0/=> (y0/fact (fn-def f t)))]
                     {} {})
       res (apply-statements [def1 def2] ok {})]
   (:err res) => ["Duplicate function" `foo "in" def2 "conflicts with" def1]
   ;; Diagnostic location metadata is anchored to the incoming conflicting definition.
   (meta (:err res)) => {:path "/a.c0" :start 2000001 :end 2000010}))

```
Multiple `on-conflict` rules can be defined for the same predicate and are
dispatched by specificity (including non-ground map patterns like `{:k x}`).
```clojure
(fact
 (let [{:keys [ok]} (apply-statements
                     `[(all [x] (item x ! "unknown"))
                       (y0/on-conflict [x] (item x) y0/! "Generic conflict for" x)
                       (y0/on-conflict [k] (item {:k k}) y0/! "Map conflict for key" k)
                       (y0/on-conflict [a] (item [:tag a]) y0/! "Tag conflict for" a)
                       (y0/fact (item foo))
                       (y0/fact (item {:k 42}))
                       (y0/fact (item [:tag bar]))]
                     {} {})]
   (:err (apply-statements `[(y0/fact (item foo))] ok {})) => ["Generic conflict for" `foo]
   (:err (apply-statements `[(y0/fact (item {:k 42}))] ok {})) => ["Map conflict for key" 42]
   (:err (apply-statements `[(y0/fact (item [:tag bar]))] ok {})) => ["Tag conflict for" `bar]))

```
When `*error-target*` is bound, a rule conflict inside a normal statement's
translation rules is recorded in `*error-target*`, remaining translation
rules for that same statement are skipped (preventing cascading duplicate
errors), and subsequent statements still execute.
```clojure
(fact
 (let [errs (atom [])
       {:keys [ok]} (apply-statements
                     `[(all [x] (p1 x ! "no p1"))
                       (all [x] (p2 x ! "no p2"))
                       (y0/on-conflict [x] (p1 x) y0/! "Conflict p1:" x)
                       (y0/on-conflict [x] (p2 x) y0/! "Conflict p2:" x)
                       (all [x] (decl x) y0/=> (y0/fact (p1 x)))
                       (all [x] (decl x) y0/=> (y0/fact (p2 x)))]
                     {} {})
       res (binding [*error-target* errs]
             (apply-statements `[(decl a) (decl a) (decl b)] ok {}))]
   ;; Only one conflict error recorded (not both p1 and p2), and `(decl b)` still ran.
   (count @errs) => 1
   (contains? #{["Conflict p1:" `a] ["Conflict p2:" `a]} (:err (first @errs))) => true
   (satisfy-goal (:ok res) `(p1 b) nil) => {:ok nil}))

```
Negative assertions (`! expected`) still receive conflict errors directly
even when `*error-target*` is bound.
```clojure
(fact
 (let [errs (atom [])
       {:keys [ok]} (apply-statements
                     `[(all [x] (p x ! "no"))
                       (y0/on-conflict [x] (p x) y0/! "Dup" x)
                       (y0/fact (p a))]
                     {} {})
       res (binding [*error-target* errs]
             (apply-statements `[(y0/assert (y0/given (y0/fact (p a)) y0/! "Dup" a))] ok {}))]
   (contains? res :ok) => true
   @errs => []))

```
## Frames (`frame`)

`(frame cond...)` evaluates its conditions conjunctively against a derived
child predstore. Definitions added via `given` inside the frame may shadow
definitions from outer scopes without conflicting, while duplicate
definitions within the same frame still fail with the predicate's conflict
handler. After the frame exits, the outer scope is unchanged.
```clojure
(fact
 (let [{:keys [ok]} (apply-statements
                     `[(all [v t] (typeof v t ! v "is undefined"))
                       (y0/on-conflict [v t] (typeof v t) y0/! "Duplicate variable" v)
                       (y0/fact (typeof x int))
                       (y0/fact (typeof y bool))]
                     {} {})]
   ;; Shadowing `x` inside a frame succeeds and leaves `y` inherited; outer `x` stays `int`.
   (apply-statements
    `[(y0/assert
       (y0/frame
        (y0/given (y0/fact (typeof x string))
                  (typeof x string)
                  (typeof y bool)
                  (y0/frame
                   (y0/given (y0/fact (typeof x float))
                             (typeof x float)
                             (typeof y bool)))
                  (typeof x string)))
       (typeof x int))]
    ok {}) => (fn [res] (contains? res :ok))
   ;; Defining `x` twice in the *same* frame still triggers `on-conflict`.
   (apply-statements
    `[(y0/assert
       (y0/frame
        (y0/given (y0/fact (typeof x string))
                  (y0/given (y0/fact (typeof x float))
                            (typeof x float)))
        y0/! "Duplicate variable" x))]
    ok {}) => (fn [res] (contains? res :ok))))

```
An empty `(frame)` succeeds, and a failing condition inside `(frame ...)`
propagates its error.
```clojure
(fact
 (let [{:keys [ok]} (apply-statements
                     `[(all [v] (ok-v v ! v "is bad"))
                       (y0/fact (ok-v good))]
                     {} {})]
   (apply-statements `[(y0/assert (y0/frame))] ok {}) => (fn [res] (contains? res :ok))
   (apply-statements `[(y0/assert (y0/frame (ok-v good) (ok-v nope) y0/! nope "is bad"))] ok {})
   => (fn [res] (contains? res :ok))))

```
`*on-goal-failure*` receives the frame's `ps` with its `:parent` link intact.
```clojure
(fact
 (let [events (atom [])
       {:keys [ok]} (apply-statements
                     `[(all [v t] (typeof v t ! v "is undefined"))
                       (y0/fact (typeof outer-var int))]
                     {} {})]
   (binding [*on-goal-failure* #(swap! events conj %)]
     (apply-statements
      `[(y0/assert
         (y0/frame
          (y0/given (y0/fact (typeof inner-var bool))
                    (typeof missing t))))]
      ok {}))
   (count @events) => 1
   (let [ps (:ps (first @events))
         pd (get ps {:name (str `typeof) :arity 2})]
     (contains? pd {:symbol (str `inner-var)}) => true
     (contains? (:parent pd) {:symbol (str `outer-var)}) => true)))
```

