* [Neutrino Static Semantics in $y_0$](#neutrino-static-semantics-in-$y_0$)
  * [LSP Decoration Hooks](#lsp-decoration-hooks)
  * [Utilities & Symbol Helpers](#utilities-&-symbol-helpers)
  * [Canonical Types and Type Resolution](#canonical-types-and-type-resolution)
  * [Built-in-Type-Classes-and Instances](#built-in-type-classes-and-instances)
    * [`basic_type`](#`basic_type`)
    * [`owned` (reference-free-types)](#`owned`-(reference-free-types))
    * [`delete`](#`delete`)
    * [`ref_eq`](#`ref_eq`)
    * [`eq`](#`eq`)
    * [`ord`](#`ord`)
    * [`plus`, `minus`, `times`, `div`](#`plus`,-`minus`,-`times`,-`div`)
    * [`(A ->-R)`-(`fn_once_class`)-and `(A ~> R)` (`fn_many_class`)](#`(a-->-r)`-(`fn_once_class`)-and `(a ~> r)` (`fn_many_class`))
    * [Class Registry (`class-info`)](#class-registry-(`class-info`))
    * [Constraint Checking & Assumption](#constraint-checking-&-assumption)
    * [Left-to-Right-Type-Variable-Flow-Validation](#left-to-right-type-variable-flow-validation)
  * [Structs, Unions, and Built-in-Algebraic-Data-Types](#structs,-unions,-and-built-in-algebraic-data-types)
    * [Coinductive `delete` Auto-Derivation](#coinductive-`delete`-auto-derivation)
    * [Coinductive Reference-Containment-Analysis-(`type-ref-info`-/-`type-ref-status`)](#coinductive-reference-containment-analysis-(`type-ref-info`-/-`type-ref-status`))
  * [Function Signatures and Built-in-Functions](#function-signatures-and-built-in-functions)
  * [Top-Level-`struct`-and-`union` Definitions](#top-level-`struct`-and-`union`-definitions)
    * [Union Definitions](#union-definitions)
  * [Type Class Definitions (`class_def`)](#type-class-definitions-(`class_def`))
  * [Fully-Parametric-Instance-Definitions-(`instance_def`)](#fully-parametric-instance-definitions-(`instance_def`))
  * [Function Declarations (`fn_decl`) and Definitions (`fn_def`)](#function-declarations-(`fn_decl`)-and-definitions (`fn_def`))
  * [Top-Level-`assert`-and-`import` Statements](#top-level-`assert`-and-`import`-statements)
  * [Local Variables & Pattern Checking](#local-variables-&-pattern-checking)
  * [Lambda Free-Variable-Capture-Analysis](#lambda-free-variable-capture-analysis)
  * [Expressions & Type Inference (`infer-expr`)](#expressions-&-type-inference-(`infer-expr`))
  * [Linear Type and Borrow Checker](#linear-type-and-borrow-checker)
    * [Borrow-Origin-Environment-&-Helpers](#borrow-origin-environment-&-helpers)
  * [D0 Compilation Hooks](#d0-compilation-hooks)
  * [Self-Tests](#self-tests)
```clojure
(ns neutrino
  (:declare neutrino.builtin)
  (:declare neutrino.op)
  (:declare neutrino.cls)
  (:declare neutrino.fn)
  (:declare neutrino.rigid)
  (:declare neutrino.mrigid)
  (:declare neutrino.gen)
  (:declare neutrino.pat)
  (:declare neutrino.fmt)
  (:declare neutrino.origin))

```
# Neutrino Static Semantics in $y_0$
This module defines the complete static semantics of **Neutrino**—a purely
functional, linearly-typed programming language with algebraic data types
(structs and unions), immutable borrowing (`&T`) and dereferencing (`*e`),
type classes with **fully-parametric** instances, single-use (`->`) and
multi-use (`~>`) lambdas, and syntactic sugar (`if`, `.`, `<<`, list
literals).

## LSP Decoration Hooks
These total predicates attach semantic token, hover, and go-to-definition
metadata to AST symbol leaves for the `"neutrino"` stylesheet in `lang-conf.edn`.

```clojure
(all [s] (sym-def-site s))
(on-conflict [s] (sym-def-site s)
  ! "Internal error: duplicate sym-def-site for" s)
(all [s] (has-sym-def-site s :no))
(on-conflict [s _f] (has-sym-def-site s _f)
  ! "Internal error: duplicate has-sym-def-site for" s)

(all [s has]
     (register-sym-def-site s) =>
     (assert! (has-sym-def-site s has))
     (register-sym-def-site-if has s))
(all [has s] (register-sym-def-site-if has s) =>)
(all [s]
     (register-sym-def-site-if :no s) =>
     (register-sym-def-site-emit s))
(all [s]
     (register-sym-def-site-emit s) =>
     (fact (has-sym-def-site s :yes))
     (fact (sym-def-site s))
     (export #{:global} [s' s]
             (register-sym-def-site s')))

(all [is-id s] (maybe-register-sym-def-site is-id s) =>)
(all [s]
     (maybe-register-sym-def-site :yes s) =>
     (register-sym-def-site s))

(all [node t] (var-ref node t))
(all [s t] (var-ref [:ident s] t) <- (var-ref s t))

(all [node params ret] (fn-ref node params ret))
(all [s params ret]
     (fn-ref [:ident s] params ret) <-
     (fn-ref s params ret)
     (sym-def-site s))

(all [node arity] (type-ref node arity))
(all [s arity] (type-ref [:ident s] arity) <- (type-ref s arity))

(all [node] (type-var-ref node))
(all [s] (type-var-ref [:type_var s]) <- (type-var-ref s))

(all [node arity] (class-ref-decor node arity))
(all [s arity] (class-ref-decor [:ident s] arity) <- (class-ref-decor s arity))

(all [node t] (ctor-ref node t))
(all [s t]
     (ctor-ref [:ident s] t) <-
     (ctor-ref s t)
     (sym-def-site s))

(all [node t] (expr-type node t))
(all [node t] (d0-expr-t node t))
(all [node info] (d0-call-types node info))
(all [node kind] (d0-ident-kind node kind))
(all [node desug] (d0-pipe-desug node desug))

(all [k] (d0-meta k :none))
(on-conflict [k _v] (d0-meta k _v)
  ! "Internal error: duplicate d0-meta for" k)
(all [dkey head aux] (d0-inst-method dkey head aux :none))
(on-conflict [dkey _head _aux _res] (d0-inst-method dkey _head _aux _res)
  ! "Internal error: duplicate d0-inst-method for" dkey)

```
## Utilities & Symbol Helpers

Collision-free total symbol equality returning `:yes` or `:no`.
```clojure
(all [x res] (same-sym x res ! "Invalid same-sym key" x))
(all [x xs] (same-sym [x & xs] :no))
(all [x] (same-sym [x] :no))
(on-conflict [x _res] (same-sym x _res)
  ! "Internal error: duplicate same-sym entry for" x)

(all [s x res]
     (eq-sym s x res) <-
     (exist [k]
            (inspect x k)
            (eq-sym-kind k s x res)))

(all [k s x res] (eq-sym-kind k s x :no))
(all [s x res]
     (eq-sym-kind :symbol s x res) <-
     (frame
      (given (fact (same-sym [s] :yes))
             (same-sym [x] res))))

```
Concatenate two vectors.
```clojure
(all [xs ys out] (vec-concat xs ys out ! "vec-concat expects a vector, got" xs))
(all [x xs ys rest]
     (vec-concat [x & xs] ys [x & rest]) <-
     (vec-concat xs ys rest))
(all [ys] (vec-concat [] ys ys))

```
Reverse a vector.
```clojure
(all [xs out]
     (vec-reverse xs out) <-
     (vec-reverse-acc xs [] out))
(all [xs acc out] (vec-reverse-acc xs acc out ! "Expected vector, got" xs))
(all [x xs acc out]
     (vec-reverse-acc [x & xs] acc out) <-
     (vec-reverse-acc xs [x & acc] out))
(all [acc] (vec-reverse-acc [] acc acc))

```
Build a unique symbol key for `(name, arity)` so functions can be overloaded
by arity (e.g., `solve_for/2` and `solve_for/3`).
```clojure
(all [sym arity key]
     (make-fn-key sym arity key) <-
     (symbolize sym [arity] key))

```
Map operator strings to clean, EDN-safe canonical operator symbols.
```clojure
(all [op sym] (op-str-to-sym op sym ! "Unknown operator" op))
(fact (op-str-to-sym "==" neutrino.op/eq))
(fact (op-str-to-sym "!=" neutrino.op/neq))
(fact (op-str-to-sym "<=" neutrino.op/le))
(fact (op-str-to-sym ">=" neutrino.op/ge))
(fact (op-str-to-sym "<" neutrino.op/lt))
(fact (op-str-to-sym ">" neutrino.op/gt))
(fact (op-str-to-sym "+" neutrino.op/plus))
(fact (op-str-to-sym "-" neutrino.op/minus))
(fact (op-str-to-sym "*" neutrino.op/times))
(fact (op-str-to-sym "/" neutrino.op/div))
(fact (op-str-to-sym "%" neutrino.op/mod))
(fact (op-str-to-sym "del" neutrino.op/del))
(fact (op-str-to-sym "![]" neutrino.op/invoke-once))
(fact (op-str-to-sym "[]" neutrino.op/invoke-many))

```
Normalize a `fn_name` AST node (`[:ident sym]` or `[:op_name [:op_sym op]]`)
to a canonical symbol.
```clojure
(all [node sym] (fn-name-sym node sym ! "Expected function or operator name, got" node))
(all [s] (fn-name-sym [:ident s] s))
(all [op sym]
     (fn-name-sym [:op_name [:op_sym op]] sym) <-
     (op-str-to-sym op sym))

```
Check whether a `fn_name` is a regular identifier (exportable) vs operator.
```clojure
(all [node res] (is-ident-fn-name node res ! "Expected function name, got" node))
(all [s] (is-ident-fn-name [:ident s] :yes))
(all [op] (is-ident-fn-name [:op_name op] :no))

```
Count a unary list counter to produce fresh generator symbols.
```clojure
(all [n sym]
     (fresh-gen-sym n sym) <-
     (exist [len]
            (length n len)
            (symbolize "neutrino.gen" [len] sym)))

```
Convert a `[:type_var sym]` symbol to its rigid type symbol (`neutrino.rigid/<Name>`).
```clojure
(all [sym rigid]
     (rigid-sym sym rigid) <-
     (exist [n]
            (symbol-name sym n)
            (symbolize "neutrino.rigid" [n] rigid)))

```
Convert a method-local polymorphic type var symbol to a distinct rigid namespace
(`neutrino.mrigid/<Name>`) so it never collides with an instance's type parameters.
```clojure
(all [sym mrigid]
     (method-rigid-sym sym mrigid) <-
     (exist [n]
            (symbol-name sym n)
            (symbolize "neutrino.mrigid" [n] mrigid)))

```
## Canonical Types and Type Resolution
Canonical types put the type constructor symbol in position 0 so that `$y_0$`
dispatches type-class instances on each type constructor without key collisions:
- Built-in primitives: `[neutrino.builtin/int64]`, `[neutrino.builtin/float64]`,
  `[neutrino.builtin/string]`, `[neutrino.builtin/bool]`,
  `[neutrino.builtin/void]`, `[neutrino.builtin/io]`
- Built-in parametric types: `[neutrino.builtin/list T]`,
  `[neutrino.builtin/maybe T]`, `[neutrino.builtin/result T]`
- User types: `[M/foo]`, `[M/pair A B]`
- References: `[neutrino.builtin/ref T]`
- Tuples (arity >= 2): `[neutrino.builtin/tuple T1 T2 ...]`
- Closures: `[neutrino.builtin/fn-once A R caps]`, `[neutrino.builtin/fn-many A R caps]`
- Rigid type variables (inside polymorphic bodies): `neutrino.rigid/T`

Built-in type constructors keyed by string name (module-independent fallback).
```clojure
(all [s canon arity]
     (builtin-type-ctor s canon arity !))
(fact (builtin-type-ctor "int64" neutrino.builtin/int64 0))
(fact (builtin-type-ctor "float64" neutrino.builtin/float64 0))
(fact (builtin-type-ctor "string" neutrino.builtin/string 0))
(fact (builtin-type-ctor "bool" neutrino.builtin/bool 0))
(fact (builtin-type-ctor "void" neutrino.builtin/void 0))
(fact (builtin-type-ctor "io" neutrino.builtin/io 0))
(fact (builtin-type-ctor "list" neutrino.builtin/list 1))
(fact (builtin-type-ctor "maybe" neutrino.builtin/maybe 1))
(fact (builtin-type-ctor "result" neutrino.builtin/result 1))
(fact (builtin-type-ctor "array" neutrino.builtin/array 1))

```
User-defined (and imported) type constructors.
```clojure
(all [sym canon arity]
     (type-ctor sym canon arity) <-
     (exist [s]
            (symbol-name sym s)
            (builtin-type-ctor s canon arity ! "Unknown type" sym)))
(on-conflict [sym _canon _arity] (type-ctor sym _canon _arity)
  ! "Conflicting type definition for" sym ". Previous definition:" ?prev)

```
Type-variable mapping during type resolution (bound inside `frame`).
```clojure
(all [sym target] (tvar-map sym target ! "Type variable" sym "is not in scope"))
(on-conflict [sym _target] (tvar-map sym _target)
  ! "Duplicate type variable" sym)

```
Duplicate type-parameter detector (bound inside `frame`).
```clojure
(all [sym] (seen-tparam sym !))
(on-conflict [sym] (seen-tparam sym)
  ! "Duplicate type parameter" sym ". Previous occurrence:" ?prev)

```
Resolve a type AST node into a canonical type using `tvar-map`.
```clojure
(all [node t] (resolve-type node t ! "Invalid type" node))

(all [inner t]
     (resolve-type [:paren_type inner] t) <-
     (resolve-type inner t))

(all [inner t]
     (resolve-type [:ref_type inner] [neutrino.builtin/ref t]) <-
     (resolve-type inner t))

(all [sym t]
     (resolve-type [:type_var sym] t) <-
     (type-var-ref ?)
     (tvar-map sym t))

```
Built-in 0-arg canonical type vectors (preserving exact type names in diagnostics).
```clojure
(all [canon t] (zero-type-vec canon [canon]))
(fact (zero-type-vec neutrino.builtin/int64 [neutrino.builtin/int64]))
(fact (zero-type-vec neutrino.builtin/float64 [neutrino.builtin/float64]))
(fact (zero-type-vec neutrino.builtin/string [neutrino.builtin/string]))
(fact (zero-type-vec neutrino.builtin/bool [neutrino.builtin/bool]))
(fact (zero-type-vec neutrino.builtin/void [neutrino.builtin/void]))
(fact (zero-type-vec neutrino.builtin/io [neutrino.builtin/io]))

```
Format a canonical type `t` as a clean metadata-free symbol (for error messages).
```clojure
(all [t sym]
     (fmt-type t sym) <-
     (exist [k]
            (inspect t k)
            (fmt-type-kind k t sym)))

(all [k t sym]
     (fmt-type-kind k t sym) <-
     (symbolize "neutrino.fmt" ["_"] sym))
(all [s sym]
     (fmt-type-kind :symbol s sym) <-
     (exist [n]
            (symbol-name s n)
            (symbolize "neutrino.fmt" [n] sym)))
(all [head args sym]
     (fmt-type-kind :vector [head & args] sym) <-
     (fmt-type-vec head args sym))

(all [head args sym]
     (fmt-type-vec head args sym) <-
     (exist [hn arg-strs]
            (symbol-name head hn)
            (fmt-type-strs args arg-strs)
            (symbolize "neutrino.fmt" [hn & arg-strs] sym)))
(all [a r caps _lam sym]
     (fmt-type-vec neutrino.builtin/fn-once [a r caps _lam] sym) <-
     (exist [as rs]
            (fmt-type-str a as)
            (fmt-type-str r rs)
            (symbolize "neutrino.fmt" ["fn-once" as rs] sym)))
(all [a r caps _lam sym]
     (fmt-type-vec neutrino.builtin/fn-many [a r caps _lam] sym) <-
     (exist [as rs]
            (fmt-type-str a as)
            (fmt-type-str r rs)
            (symbolize "neutrino.fmt" ["fn-many" as rs] sym)))

(all [t s]
     (fmt-type-str t s) <-
     (exist [sym]
            (fmt-type t sym)
            (symbol-name sym s)))

(all [ts ss] (fmt-type-strs ts ss ! "Invalid type list" ts))
(all [t ts s ss]
     (fmt-type-strs [t & ts] [s & ss]) <-
     (fmt-type-str t s)
     (fmt-type-strs ts ss))
(fact (fmt-type-strs [] []))

```
Format a vector of canonical types into a metadata-free vector of `neutrino.fmt/*`
symbols (so `extract-expr-text` renders `"int64, string"` instead of `[t & ts]`).
```clojure
(all [ts fts]
     (fmt-type-list ts fts) <-
     (exist [raw]
            (fmt-type-list-acc ts raw)
            (to-vec raw fts)))

(all [ts out] (fmt-type-list-acc ts out ! "Invalid type list" ts))
(all [t ts ft fts]
     (fmt-type-list-acc [t & ts] [ft & fts]) <-
     (fmt-type t ft)
     (fmt-type-list-acc ts fts))
(fact (fmt-type-list-acc [] []))

```
Unify `actual` and `expected` types, formatting both cleanly on mismatch.
```clojure
(all [actual expected expr]
     (expect-type actual expected expr) <-
     (exist [fa fe]
            (fmt-type actual fa)
            (fmt-type expected fe)
            (= actual expected
               ! "Type mismatch: expression" expr
               "expected to have type" fe ", inferred" fa)))

```
Require `actual` to be `bool`, formatting it cleanly on mismatch.
```clojure
(all [actual expr]
     (expect-bool actual expr) <-
     (exist [fa]
            (fmt-type actual fa)
            (= actual [neutrino.builtin/bool]
               ! "Type mismatch: expression" expr "expected to be bool, inferred" fa)))

```
Attach `fn-ref` with formatted parameter and return types to a function ident node.
```clojure
(all [node ps ret]
     (decorate-fn-ref node ps ret) <-
     (exist [fps fret]
            (fmt-type-list ps fps)
            (fmt-type ret fret)
            (fn-ref node fps fret)))

(all [ident-node sym canon arity t]
     (resolve-type [:type_name ident-node] t) <-
     (= ident-node [:ident sym])
     (type-ctor sym canon arity)
     (= arity 0 ! "Type" ident-node "expects" arity "type arguments, got 0")
     (zero-type-vec canon t)
     (type-ref ident-node 0))

(all [ident-node sym raw-args canon arity resolved-args actual]
     (resolve-type [:type_app ident-node [:type_list & raw-args]] [canon & resolved-args]) <-
     (= ident-node [:ident sym])
     (type-ctor sym canon arity)
     (length raw-args actual)
     (= actual arity ! "Type" ident-node "expects" arity "type arguments, got" actual)
     (type-ref ident-node arity)
     (resolve-types raw-args resolved-args))

(all [elems resolved]
     (resolve-type [:tuple_type & elems] [neutrino.builtin/tuple & resolved]) <-
     (resolve-types elems resolved))

(all [nodes ts] (resolve-types nodes ts ! "Expected a list of types, got" nodes))
(all [n ns t ts]
     (resolve-types [n & ns] [t & ts]) <-
     (resolve-type n t)
     (resolve-types ns ts))
(fact (resolve-types [] []))

```
Collect unique `[:type_var sym]` symbols appearing in AST type expressions,
using `sym-in-vec acc sym` so deduplication persists cleanly across multiple
calls without relying on scoped `given` facts.
```clojure
(all [node acc out]
     (collect-tvars-in-type node acc out) <-
     (collect-tvars-list [node] acc out))

(all [nodes acc out] (collect-tvars-list nodes acc out ! "Invalid type list" nodes))
(all [n ns acc out]
     (collect-tvars-list [n & ns] acc out) <-
     (collect-tvars-one n ns acc out))
(all [acc] (collect-tvars-list [] acc acc))

(all [n ns acc out] (collect-tvars-one n ns acc out ! "Invalid type node" n))
(all [inner ns acc out]
     (collect-tvars-one [:paren_type inner] ns acc out) <-
     (collect-tvars-list [inner & ns] acc out))
(all [inner ns acc out]
     (collect-tvars-one [:ref_type inner] ns acc out) <-
     (collect-tvars-list [inner & ns] acc out))
(all [id ns acc out]
     (collect-tvars-one [:type_name id] ns acc out) <-
     (collect-tvars-list ns acc out))
(all [id args ns acc out]
     (collect-tvars-one [:type_app id [:type_list & args]] ns acc out) <-
     (exist [combined]
            (vec-concat args ns combined)
            (collect-tvars-list combined acc out)))
(all [elems ns acc out]
     (collect-tvars-one [:tuple_type & elems] ns acc out) <-
     (exist [combined]
            (vec-concat elems ns combined)
            (collect-tvars-list combined acc out)))
(all [sym ns acc out]
     (collect-tvars-one [:type_var sym] ns acc out) <-
     (exist [seen]
            (sym-in-vec acc sym seen)
            (collect-tvar-add seen sym ns acc out)))

(all [seen sym ns acc out] (collect-tvar-add seen sym ns acc out ! "Invalid flag" seen))
(all [sym ns acc out]
     (collect-tvar-add :yes sym ns acc out) <-
     (collect-tvars-list ns acc out))
(all [sym ns acc out]
     (collect-tvar-add :no sym ns acc out) <-
     (collect-tvars-list ns [sym & acc] out))

```
Collect type variables from a list of AST `[:constraint t cref]` nodes.
```clojure
(all [cs acc out] (collect-tvars-in-constraints cs acc out ! "Invalid constraints" cs))
(all [t cref cs acc out]
     (collect-tvars-in-constraints [[:constraint t cref] & cs] acc out) <-
     (exist [ts mid]
            (class-ref-arg-types cref ts)
            (collect-tvars-list [t & ts] acc mid)
            (collect-tvars-in-constraints cs mid out)))
(all [acc] (collect-tvars-in-constraints [] acc acc))

(all [cref ts] (class-ref-arg-types cref ts ! "Invalid class ref" cref))
(all [id] (class-ref-arg-types [:named_class id] []))
(all [id args] (class-ref-arg-types [:named_class id [:type_list & args]] args))
(all [a r] (class-ref-arg-types [:fn_once_class a r] [a r]))
(all [a r] (class-ref-arg-types [:fn_many_class a r] [a r]))

```
Helper to map each `sym` in `vars` to a `neutrino.gen/<name>` ground symbol
for building `with-meta` rule templates.
```clojure
(all [sym gsym]
     (tvar-template-sym sym gsym) <-
     (exist [s]
            (symbol-name sym s)
            (symbolize "neutrino.gen" [s] gsym)))

(all [vars gvars] (tvar-template-syms vars gvars ! "Expected vector of symbols, got" vars))
(all [v vs gv gvs]
     (tvar-template-syms [v & vs] [gv & gvs]) <-
     (tvar-template-sym v gv)
     (tvar-template-syms vs gvs))
(fact (tvar-template-syms [] []))

```
Check that a canonical type contains NO unbound logic variables (ground check
for undeclared monomorphic function parameters).
```clojure
(all [t param-node]
     (check-ground-type t param-node) <-
     (exist [k]
            (inspect t k)
            (check-ground-type-kind k t param-node)))

(all [k t param-node] (check-ground-type-kind k t param-node))
(all [t param-node]
     (check-ground-type-kind :unknown t param-node
                             ! "Cannot infer the type of argument" param-node
                             ". Please provide an explicit declaration."))
(all [elems param-node]
     (check-ground-type-kind :vector elems param-node) <-
     (check-ground-types-vec elems param-node))

(all [elems param-node]
     (check-ground-types-vec elems param-node) <-
     (check-ground-types elems param-node))
(all [a r caps _lam param-node]
     (check-ground-types-vec [neutrino.builtin/fn-once a r caps _lam] param-node) <-
     (check-ground-types [a r caps] param-node))
(all [a r caps _lam param-node]
     (check-ground-types-vec [neutrino.builtin/fn-many a r caps _lam] param-node) <-
     (check-ground-types [a r caps] param-node))

(all [ts param-node] (check-ground-types ts param-node ! "Invalid type vector" ts))
(all [t ts param-node]
     (check-ground-types [t & ts] param-node) <-
     (check-ground-type t param-node)
     (check-ground-types ts param-node))
(all [param-node] (check-ground-types [] param-node))

```
Generalize any remaining unbound logic variables in a canonical type into
fresh `neutrino.gen/<N>` symbols (used for undeclared functions whose return
type has polymorphic/phantom type variables like `empty = []` or `prompt`).
```clojure
(all [t n-in n-out vars-in vars-out]
     (generalize-type t n-in n-out vars-in vars-out) <-
     (exist [k]
            (inspect t k)
            (generalize-type-kind k t n-in n-out vars-in vars-out)))

(all [k t n-in n-out vars-in vars-out]
     (generalize-type-kind k t n-in n-in vars-in vars-in))
(all [t n-in vars-in sym]
     (generalize-type-kind :unknown t n-in [:s & n-in] vars-in [sym & vars-in]) <-
     (fresh-gen-sym n-in sym)
     (= t sym))
(all [elems n-in n-out vars-in vars-out]
     (generalize-type-kind :vector elems n-in n-out vars-in vars-out) <-
     (generalize-type-head elems n-in n-out vars-in vars-out))

(all [elems n-in n-out vars-in vars-out]
     (generalize-type-head elems n-in n-out vars-in vars-out) <-
     (generalize-type-vec elems n-in n-out vars-in vars-out))
(all [a r caps _lam n-in n-out vars-in vars-out]
     (generalize-type-head [neutrino.builtin/fn-once a r caps _lam] n-in n-out vars-in vars-out) <-
     (generalize-type-vec [a r caps] n-in n-out vars-in vars-out))
(all [a r caps _lam n-in n-out vars-in vars-out]
     (generalize-type-head [neutrino.builtin/fn-many a r caps _lam] n-in n-out vars-in vars-out) <-
     (generalize-type-vec [a r caps] n-in n-out vars-in vars-out))

(all [ts n-in n-out vars-in vars-out]
     (generalize-type-vec ts n-in n-out vars-in vars-out ! "Invalid type vec" ts))
(all [t ts n-in n-out vars-in vars-out]
     (generalize-type-vec [t & ts] n-in n-out vars-in vars-out) <-
     (exist [n-mid vars-mid]
            (generalize-type t n-in n-mid vars-in vars-mid)
            (generalize-type-vec ts n-mid n-out vars-mid vars-out)))
(all [n vars] (generalize-type-vec [] n n vars vars))

```
## Built-in Type Classes and Instances

### `basic_type`
Total classification predicate returning `:yes` or `:no` (so the linearity
checker can query it without failing).
```clojure
(all [t] (basic-type-kind t :no))
(on-conflict [t _res] (basic-type-kind t _res)
  ! "Duplicate basic_type registration for" t)

(fact (basic-type-kind [neutrino.builtin/int64] :yes))
(fact (basic-type-kind [neutrino.builtin/float64] :yes))
(fact (basic-type-kind [neutrino.builtin/bool] :yes))
(all [t] (basic-type-kind [neutrino.builtin/ref t] :yes))

```
Class predicate for `basic_type` (cannot be instantiated by user `instance`).
```clojure
(all [t aux]
     (neutrino.cls/basic_type t aux) <-
     (exist [res]
            (basic-type-kind t res)
            (require-basic-type res t)))
(on-conflict [t _aux] (neutrino.cls/basic_type t _aux)
  ! "Cannot define custom instance for built-in class basic_type")

(all [res t] (require-basic-type res t ! "Invalid basic-type flag" res))
(all [t] (require-basic-type :yes t))
(all [t]
     (require-basic-type :no t) <-
     (exist [ts]
            (fmt-type t ts)
            (= :no :yes ! "Type" ts "is not an instance of class basic_type")))

```
### `owned` (reference-free types)
Built-in non-instantiable class satisfied by every type guaranteed not to
contain a borrowed reference (`type-ref-status` = `:no-ref`). Required when
a polymorphic function destroys a `~>` callable while returning its generic
result type `T2` (preventing dangling references into the destroyed callable).
```clojure
(all [t] (assumed-owned t :no))
(on-conflict [t _res] (assumed-owned t _res)
  ! "Duplicate assumed-owned for" t)

(all [t aux]
     (neutrino.cls/owned t aux) <-
     (exist [st]
            (type-ref-status t st)
            (require-owned-type st t)))
(on-conflict [t _aux] (neutrino.cls/owned t _aux)
  ! "Cannot define custom instance for built-in class owned")

(all [st t] (require-owned-type st t ! "Invalid ref status" st))
(all [t] (require-owned-type :no-ref t))
(all [t]
     (require-owned-type :concrete-ref t) <-
     (exist [ts]
            (fmt-type t ts)
            (= :no :yes ! "Type" ts "is not an instance of class owned")))
(all [t]
     (require-owned-type :poly-ref t) <-
     (exist [ts]
            (fmt-type t ts)
            (= :no :yes ! "Type" ts "is not an instance of class owned")))

```
### `delete`
```clojure
(all [t aux]
     (neutrino.cls/delete t aux) <-
     (exist [ts]
            (fmt-type t ts)
            (= :no :yes ! "Type" ts "is not an instance of class delete")))
(on-conflict [t _aux] (neutrino.cls/delete t _aux)
  ! "Conflicting instance for type" t "of class delete . Previous instance:" ?prev)

(fact (neutrino.cls/delete [neutrino.builtin/int64] []))
(fact (neutrino.cls/delete [neutrino.builtin/float64] []))
(fact (neutrino.cls/delete [neutrino.builtin/string] []))
(fact (neutrino.cls/delete [neutrino.builtin/bool] []))
(fact (neutrino.cls/delete [neutrino.builtin/void] []))
(all [t] (neutrino.cls/delete [neutrino.builtin/ref t] []))
(all [ts]
     (neutrino.cls/delete [neutrino.builtin/tuple & ts] []) <-
     (all-cls-delete ts))
(all [t]
     (neutrino.cls/delete [neutrino.builtin/list t] []) <-
     (check-opt neutrino.cls/delete t))
(all [t]
     (neutrino.cls/delete [neutrino.builtin/maybe t] []) <-
     (check-opt neutrino.cls/delete t))
(all [t]
     (neutrino.cls/delete [neutrino.builtin/result t] []) <-
     (check-opt neutrino.cls/delete t))
(all [t]
     (neutrino.cls/delete [neutrino.builtin/array t] []) <-
     (check-opt neutrino.cls/delete t))
(all [a r caps _lam]
     (neutrino.cls/delete [neutrino.builtin/fn-once a r caps _lam] []) <-
     (all-cls-delete caps))
(all [a r caps _lam]
     (neutrino.cls/delete [neutrino.builtin/fn-many a r caps _lam] []) <-
     (all-cls-delete caps))

(all [ts] (all-cls-delete ts ! "Invalid type list for delete:" ts))
(all [t ts]
     (all-cls-delete [t & ts]) <-
     (check-opt neutrino.cls/delete t)
     (all-cls-delete ts))
(fact (all-cls-delete []))

```
### `ref_eq`
```clojure
(all [t aux]
     (neutrino.cls/ref_eq t aux ! "Type" t "is not an instance of class ref_eq"))
(on-conflict [t _aux] (neutrino.cls/ref_eq t _aux)
  ! "Conflicting instance for type" t "of class ref_eq . Previous instance:" ?prev)

(fact (neutrino.cls/ref_eq [neutrino.builtin/int64] []))
(fact (neutrino.cls/ref_eq [neutrino.builtin/float64] []))
(fact (neutrino.cls/ref_eq [neutrino.builtin/string] []))
(fact (neutrino.cls/ref_eq [neutrino.builtin/bool] []))
(fact (neutrino.cls/ref_eq [neutrino.builtin/void] []))
(all [t]
     (neutrino.cls/ref_eq [neutrino.builtin/array t] []) <-
     (check-opt neutrino.cls/ref_eq t))

```
### `eq`
Note that reference equality uses the fully-parametric rule `&T : eq where T : ref_eq`,
so `&string == &string` works out of the box without non-parametric `&string` specialization.
```clojure
(all [t aux]
     (neutrino.cls/eq t aux ! "Type" t "is not an instance of class eq"))
(on-conflict [t _aux] (neutrino.cls/eq t _aux)
  ! "Conflicting instance for type" t "of class eq . Previous instance:" ?prev)

(fact (neutrino.cls/eq [neutrino.builtin/int64] []))
(fact (neutrino.cls/eq [neutrino.builtin/float64] []))
(fact (neutrino.cls/eq [neutrino.builtin/string] []))
(fact (neutrino.cls/eq [neutrino.builtin/bool] []))
(fact (neutrino.cls/eq [neutrino.builtin/void] []))
(all [t]
     (neutrino.cls/eq [neutrino.builtin/ref t] []) <-
     (check-opt neutrino.cls/ref_eq t))
(all [ts]
     (neutrino.cls/eq [neutrino.builtin/tuple & ts] []) <-
     (all-cls-eq ts))
(all [t]
     (neutrino.cls/eq [neutrino.builtin/list t] []) <-
     (check-opt neutrino.cls/eq t))
(all [t]
     (neutrino.cls/eq [neutrino.builtin/maybe t] []) <-
     (check-opt neutrino.cls/eq t)
     (check-opt neutrino.cls/delete t))
(all [t]
     (neutrino.cls/eq [neutrino.builtin/result t] []) <-
     (check-opt neutrino.cls/eq t)
     (check-opt neutrino.cls/delete t))
(all [t]
     (neutrino.cls/eq [neutrino.builtin/array t] []) <-
     (check-opt neutrino.cls/eq t)
     (check-opt neutrino.cls/delete t))

(all [ts] (all-cls-eq ts ! "Invalid type list for eq:" ts))
(all [t ts]
     (all-cls-eq [t & ts]) <-
     (check-opt neutrino.cls/eq t)
     (all-cls-eq ts))
(fact (all-cls-eq []))

```
### `ord`
```clojure
(all [t aux]
     (neutrino.cls/ord t aux ! "Type" t "is not an instance of class ord"))
(on-conflict [t _aux] (neutrino.cls/ord t _aux)
  ! "Conflicting instance for type" t "of class ord . Previous instance:" ?prev)

(fact (neutrino.cls/ord [neutrino.builtin/int64] []))
(fact (neutrino.cls/ord [neutrino.builtin/float64] []))
(fact (neutrino.cls/ord [neutrino.builtin/string] []))

```
### `plus`, `minus`, `times`, `div`
```clojure
(all [t aux]
     (neutrino.cls/plus t aux ! "Type" t "is not an instance of class plus"))
(on-conflict [t _aux] (neutrino.cls/plus t _aux)
  ! "Conflicting instance for type" t "of class plus . Previous instance:" ?prev)
(fact (neutrino.cls/plus [neutrino.builtin/int64] []))
(fact (neutrino.cls/plus [neutrino.builtin/float64] []))
(fact (neutrino.cls/plus [neutrino.builtin/string] []))

(all [t aux]
     (neutrino.cls/minus t aux ! "Type" t "is not an instance of class minus"))
(on-conflict [t _aux] (neutrino.cls/minus t _aux)
  ! "Conflicting instance for type" t "of class minus . Previous instance:" ?prev)
(fact (neutrino.cls/minus [neutrino.builtin/int64] []))
(fact (neutrino.cls/minus [neutrino.builtin/float64] []))

(all [t aux]
     (neutrino.cls/times t aux ! "Type" t "is not an instance of class times"))
(on-conflict [t _aux] (neutrino.cls/times t _aux)
  ! "Conflicting instance for type" t "of class times . Previous instance:" ?prev)
(fact (neutrino.cls/times [neutrino.builtin/int64] []))
(fact (neutrino.cls/times [neutrino.builtin/float64] []))

(all [t aux]
     (neutrino.cls/div t aux ! "Type" t "is not an instance of class div"))
(on-conflict [t _aux] (neutrino.cls/div t _aux)
  ! "Conflicting instance for type" t "of class div . Previous instance:" ?prev)
(fact (neutrino.cls/div [neutrino.builtin/int64] []))
(fact (neutrino.cls/div [neutrino.builtin/float64] []))

(all [t aux]
     (neutrino.cls/mod t aux ! "Type" t "is not an instance of class mod"))
(on-conflict [t _aux] (neutrino.cls/mod t _aux)
  ! "Conflicting instance for type" t "of class mod . Previous instance:" ?prev)
(fact (neutrino.cls/mod [neutrino.builtin/int64] []))
(fact (neutrino.cls/mod [neutrino.builtin/float64] []))

```
### `(A -> R)` (`fn_once_class`) and `(A ~> R)` (`fn_many_class`)
```clojure
(all [t aux]
     (neutrino.cls/fn-once t aux) <-
     (exist [ts]
            (fmt-type t ts)
            (= :no :yes ! "Type" ts "is not an instance of class (A -> R)")))
(on-conflict [t _aux] (neutrino.cls/fn-once t _aux)
  ! "Conflicting instance for type" t "of class (A -> R) . Previous instance:" ?prev)
(all [a r caps _lam req-aux]
     (neutrino.cls/fn-once [neutrino.builtin/fn-once a r caps _lam] req-aux) <-
     (unify-constraint-aux neutrino.cls/fn-once [neutrino.builtin/fn-once a r caps _lam] [a r] req-aux))

(all [t aux]
     (neutrino.cls/fn-many t aux) <-
     (exist [ts]
            (fmt-type t ts)
            (= :no :yes ! "Type" ts "is not an instance of class (A ~> R)")))
(on-conflict [t _aux] (neutrino.cls/fn-many t _aux)
  ! "Conflicting instance for type" t "of class (A ~> R) . Previous instance:" ?prev)
(all [a r caps _lam req-aux]
     (neutrino.cls/fn-many [neutrino.builtin/fn-many a r caps _lam] req-aux) <-
     (unify-constraint-aux neutrino.cls/fn-many [neutrino.builtin/fn-many a r caps _lam] [a r] req-aux))
(all [t req-aux]
     (neutrino.cls/fn-many [neutrino.builtin/array t] req-aux) <-
     (unify-constraint-aux neutrino.cls/fn-many [neutrino.builtin/array t]
                           [[neutrino.builtin/int64] [neutrino.builtin/ref t]] req-aux))

```
### Class Registry (`class-info`)
Each class records:
- `cpred`: predicate symbol (`neutrino.cls/<name>` for built-ins, or unique
  per-class predicate symbol for user classes)
- `param-modes`: vector of `:in` / `:out` for each class parameter (determining
  which parameters are inputs from method args vs outputs inferred by instances)
- `self-var`: template symbol for self type
- `cparams`: vector of template symbols for class parameters
- `methods`: vector of `[mname arity param-types ret-type m-constraints m-extra-vars]`
- `instantiable`: `:yes` or `:no` (`basic_type` is `:no`)

```clojure
(all [s cpred modes self-v cparams methods inst]
     (builtin-class-info s cpred modes self-v cparams methods inst
                         ! "Type class" s "does not exist"))

(fact (builtin-class-info "basic_type" neutrino.cls/basic_type []
                          neutrino.gen/T [] [] :no))

(fact (builtin-class-info "owned" neutrino.cls/owned []
                          neutrino.gen/T [] [] :no))

(fact (builtin-class-info "delete" neutrino.cls/delete []
                          neutrino.gen/T []
                          [[neutrino.op/del 2 [neutrino.gen/X neutrino.gen/T] neutrino.gen/X [] [neutrino.gen/X]]]
                          :yes))

(fact (builtin-class-info "ref_eq" neutrino.cls/ref_eq []
                          neutrino.gen/T []
                          [[neutrino.op/eq_ref 2 [[neutrino.builtin/ref neutrino.gen/T] [neutrino.builtin/ref neutrino.gen/T]] [neutrino.builtin/bool] [] []]]
                          :yes))

(fact (builtin-class-info "eq" neutrino.cls/eq []
                          neutrino.gen/E []
                          [[neutrino.op/eq 2 [neutrino.gen/E neutrino.gen/E] [neutrino.builtin/bool] [] []]]
                          :yes))

(fact (builtin-class-info "ord" neutrino.cls/ord []
                          neutrino.gen/T []
                          [[neutrino.op/lt 2 [neutrino.gen/T neutrino.gen/T] [neutrino.builtin/bool] [] []]
                           [neutrino.op/le 2 [neutrino.gen/T neutrino.gen/T] [neutrino.builtin/bool] [] []]
                           [neutrino.op/gt 2 [neutrino.gen/T neutrino.gen/T] [neutrino.builtin/bool] [] []]
                           [neutrino.op/ge 2 [neutrino.gen/T neutrino.gen/T] [neutrino.builtin/bool] [] []]]
                          :yes))

(fact (builtin-class-info "plus" neutrino.cls/plus []
                          neutrino.gen/T []
                          [[neutrino.op/plus 2 [neutrino.gen/T neutrino.gen/T] neutrino.gen/T [] []]]
                          :yes))

(fact (builtin-class-info "minus" neutrino.cls/minus []
                          neutrino.gen/T []
                          [[neutrino.op/minus 2 [neutrino.gen/T neutrino.gen/T] neutrino.gen/T [] []]]
                          :yes))

(fact (builtin-class-info "times" neutrino.cls/times []
                          neutrino.gen/T []
                          [[neutrino.op/times 2 [neutrino.gen/T neutrino.gen/T] neutrino.gen/T [] []]]
                          :yes))

(fact (builtin-class-info "div" neutrino.cls/div []
                          neutrino.gen/T []
                          [[neutrino.op/div 2 [neutrino.gen/T neutrino.gen/T] neutrino.gen/T [] []]]
                          :yes))

(fact (builtin-class-info "mod" neutrino.cls/mod []
                          neutrino.gen/T []
                          [[neutrino.op/mod 2 [neutrino.gen/T neutrino.gen/T] neutrino.gen/T [] []]]
                          :yes))

```
User-defined (and imported) classes, falling back to `builtin-class-info`.
```clojure
(all [sym cpred modes self-v cparams methods inst]
     (class-info sym cpred modes self-v cparams methods inst) <-
     (exist [s]
            (symbol-name sym s)
            (builtin-class-info s cpred modes self-v cparams methods inst)))
(on-conflict [sym _cp _m _sv _cps _ms _inst] (class-info sym _cp _m _sv _cps _ms _inst)
  ! "Conflicting type class definition for" sym ". Previous definition:" ?prev)

```
Resolve a `class_ref` AST node to `[cpred aux-types modes self-v cparams methods inst]`.
```clojure
(all [cref cpred aux modes self-v cparams methods inst]
     (resolve-class-ref cref cpred aux modes self-v cparams methods inst
                        ! "Invalid type class reference" cref))

(all [ident-node sym cpred modes self-v cparams methods inst arity]
     (resolve-class-ref [:named_class ident-node] cpred [] modes self-v cparams methods inst) <-
     (= ident-node [:ident sym])
     (class-info sym cpred modes self-v cparams methods inst)
     (length cparams arity)
     (= arity 0 ! "Type class" ident-node "expects" arity "type arguments, got 0")
     (class-ref-decor ident-node 0))

(all [ident-node sym raw-args cpred aux modes self-v cparams methods inst expected actual]
     (resolve-class-ref [:named_class ident-node [:type_list & raw-args]]
                        cpred aux modes self-v cparams methods inst) <-
     (= ident-node [:ident sym])
     (class-info sym cpred modes self-v cparams methods inst)
     (length cparams expected)
     (length raw-args actual)
     (= actual expected ! "Type class" ident-node "expects" expected "type arguments, got" actual)
     (class-ref-decor ident-node expected)
     (resolve-types raw-args aux))

(all [a-node r-node a r]
     (resolve-class-ref [:fn_once_class a-node r-node]
                        neutrino.cls/fn-once [a r] [:in :out]
                        neutrino.gen/F [neutrino.gen/A neutrino.gen/R]
                        [[neutrino.op/invoke-once 2 [neutrino.gen/F neutrino.gen/A] neutrino.gen/R [] []]]
                        :yes) <-
     (resolve-type a-node a)
     (resolve-type r-node r))

(all [a-node r-node a r]
     (resolve-class-ref [:fn_many_class a-node r-node]
                        neutrino.cls/fn-many [a r] [:in :out]
                        neutrino.gen/F [neutrino.gen/A neutrino.gen/R]
                        [[neutrino.op/invoke-many 2 [[neutrino.builtin/ref neutrino.gen/F] neutrino.gen/A] neutrino.gen/R [] []]]
                        :yes) <-
     (resolve-type a-node a)
     (resolve-type r-node r))

```
Resolve a list of `[:constraint t cref]` AST nodes into canonical constraints
`[cpred self-t aux-ts]`.
```clojure
(all [cs out] (resolve-constraints cs out ! "Invalid constraints" cs))
(all [t-node cref cs cpred t aux rest]
     (resolve-constraints [[:constraint t-node cref] & cs] [[cpred t aux] & rest]) <-
     (exist [_modes _sv _cps _ms _inst]
            (resolve-type t-node t)
            (resolve-class-ref cref cpred aux _modes _sv _cps _ms _inst)
            (resolve-constraints cs rest)))
(fact (resolve-constraints [] []))

```
### Constraint Checking & Assumption

Check a non-parametric constraint `[cpred t []]`, tolerating unbound `:unknown`
type variables (e.g., empty list `[]` or `none`).
```clojure
(all [cpred t]
     (check-opt cpred t) <-
     (exist [k]
            (inspect t k)
            (check-opt-k k cpred t)))

(all [k cpred t]
     (check-opt-k k cpred t) <-
     (cpred t []))
(all [cpred t] (check-opt-k :unknown cpred t))

```
Check a single canonical constraint `[cpred t aux]`.
```clojure
(all [c] (check-one-constraint c ! "Invalid constraint" c))
(all [cpred t aux]
     (check-one-constraint [cpred t aux]) <-
     (check-one-constraint-aux aux cpred t))

(all [aux cpred t] (check-one-constraint-aux aux cpred t ! "Invalid aux" aux))
(all [a as cpred t]
     (check-one-constraint-aux [a & as] cpred t) <-
     (cpred t [a & as]))
(all [cpred t]
     (check-one-constraint-aux [] cpred t) <-
     (check-opt cpred t))

```
Sequential constraint checking (used as fallback for instances with >6 constraints).
```clojure
(all [cs] (check-constraints-seq cs ! "Invalid constraints" cs))
(all [c cs]
     (check-constraints-seq [c & cs]) <-
     (check-one-constraint c)
     (check-constraints-seq cs))
(fact (check-constraints-seq []))

```
Two-pass constraint checking (used at expression boundaries):
Pass 1 solves parametric constraints (`aux` non-empty) to a fixpoint so that
both outer-to-inner (`let(1, x -> x + x)`) and inner-to-outer (`convert(convert(x))`,
`by_currying![1]![2]![3]`, `do(w1, f![val])`) chains resolve in any order.
Pass 2 checks all non-parametric constraints (`aux` empty) once types are resolved.
```clojure
(all [cs]
     (check-constraints cs) <-
     (exist [param-cs nonparam-cs]
            (partition-constraints cs param-cs nonparam-cs)
            (solve-param-fixpoint param-cs)
            (check-nonparam-seq nonparam-cs)))

(all [cs] (check-nonparam-seq cs ! "Invalid constraints" cs))
(all [cpred t cs]
     (check-nonparam-seq [[cpred t []] & cs]) <-
     (check-opt cpred t)
     (check-nonparam-seq cs))
(fact (check-nonparam-seq []))

(all [cs ps nps] (partition-constraints cs ps nps ! "Invalid constraints" cs))
(all [cpred t aux cs ps nps]
     (partition-constraints [[cpred t aux] & cs] ps nps) <-
     (partition-one-constraint aux cpred t cs ps nps))
(fact (partition-constraints [] [] []))

(all [aux cpred t cs ps nps]
     (partition-one-constraint aux cpred t cs ps nps ! "Invalid aux" aux))
(all [a as cpred t cs rest-ps nps]
     (partition-one-constraint [a & as] cpred t cs [[cpred t [a & as]] & rest-ps] nps) <-
     (partition-constraints cs rest-ps nps))
(all [cpred t cs ps rest-nps]
     (partition-one-constraint [] cpred t cs ps [[cpred t []] & rest-nps]) <-
     (partition-constraints cs ps rest-nps))

(all [cs]
     (solve-param-fixpoint cs) <-
     (exist [deferred progress]
            (solve-param-sweep cs [] deferred :no progress)
            (solve-param-continue deferred progress)))
(fact (solve-param-fixpoint []))

(all [cs def-in def-out prog-in prog-out]
     (solve-param-sweep cs def-in def-out prog-in prog-out ! "Invalid constraints" cs))
(all [cpred t aux cs def-in def-out prog-in prog-out]
     (solve-param-sweep [[cpred t aux] & cs] def-in def-out prog-in prog-out) <-
     (exist [k]
            (inspect t k)
            (solve-param-one k cpred t aux cs def-in def-out prog-in prog-out)))
(all [def prog] (solve-param-sweep [] def def prog prog))

(all [k cpred t aux cs def-in def-out prog-in prog-out]
     (solve-param-one k cpred t aux cs def-in def-out prog-in prog-out) <-
     (cpred t aux)
     (solve-param-sweep cs def-in def-out :yes prog-out))
(all [cpred t aux cs def-in def-out prog-in prog-out]
     (solve-param-one :unknown cpred t aux cs def-in def-out prog-in prog-out) <-
     (solve-param-sweep cs [[cpred t aux] & def-in] def-out prog-in prog-out))

(all [deferred progress]
     (solve-param-continue deferred progress ! "Invalid deferred constraints" deferred))
(all [c cs progress]
     (solve-param-continue [c & cs] progress) <-
     (solve-param-next progress [c & cs]))
(all [progress] (solve-param-continue [] progress))

(all [progress cs] (solve-param-next progress cs ! "Invalid progress flag" progress))
(all [cs]
     (solve-param-next :yes cs) <-
     (solve-param-fixpoint cs))
(all [cpred t aux cs]
     (solve-param-next :no [[cpred t aux] & cs]) <-
     (cpred t aux))

```
Superclass constraints registered per class predicate `cpred`, enabling
both instance superclass verification and transitive assumption inside
polymorphic function/method bodies.
```clojure
(all [cpred self-v cparams super-cs]
     (class-super-cs cpred neutrino.gen/T [] []))
(on-conflict [cpred _sv _cps _scs] (class-super-cs cpred _sv _cps _scs)
  ! "Duplicate superclass registration for" cpred)

```
Built-in classes that already cover all tuple arities via a variadic rule
(`eq` and `delete`), so user `instance (A, B, ...) : eq/delete` conflicts.
```clojure
(all [cpred] (builtin-tuple-cls cpred :no))
(fact (builtin-tuple-cls neutrino.cls/eq :yes))
(fact (builtin-tuple-cls neutrino.cls/delete :yes))

```
Instantiate superclass constraints of `cpred` for subject `t` and args `aux`.
```clojure
(all [cpred t aux out]
     (inst-super-constraints cpred t aux out) <-
     (exist [sv cps scs]
            (class-super-cs cpred sv cps scs)
            (inst-super-if-nonempty scs sv cps t aux out)))

(all [scs sv cps t aux out]
     (inst-super-if-nonempty scs sv cps t aux out ! "Invalid super constraints" scs))
(all [c cs sv cps t aux out]
     (inst-super-if-nonempty [c & cs] sv cps t aux out) <-
     (replace-meta [sv & cps]
                   [[sv & cps] [c & cs]]
                   [[t & aux] out]))
(all [sv cps t aux] (inst-super-if-nonempty [] sv cps t aux []))

```
Guard against assuming the same `(cpred, t)` constraint twice in one frame
(e.g., when both `T : a` and `T : b` appear where `b` has superclass `a`).
Keyed on a symbolized `cpred-<fmt-t>` symbol so different types `t` for the
same `cpred` never collide in predstore indexing.
```clojure
(all [key] (assumed-cls key :no))
(on-conflict [key _v] (assumed-cls key _v)
  ! "Duplicate assumed-cls for" key)

(all [cpred t akey]
     (make-assumed-key cpred t akey) <-
     (exist [ft]
            (fmt-type t ft)
            (symbolize cpred [ft] akey)))

```
Assume a list of canonical constraints (and transitively their superclass
constraints) as local facts inside a `frame`.
```clojure
(all [cs] (assume-constraints-stmt cs) =>)
(all [cpred t aux cs
      akey already]
     (assume-constraints-stmt [[cpred t aux] & cs]) =>
     (assert!
      (exist []
             (make-assumed-key cpred t akey)
             (assumed-cls akey already)))
     (assume-if-new already akey cpred t aux)
     (assume-constraints-stmt cs))

(all [already akey cpred t aux] (assume-if-new already akey cpred t aux) =>)
(all [akey cpred t aux
      is-basic is-owned inst-super]
     (assume-if-new :no akey cpred t aux) =>
     (fact (assumed-cls akey :yes))
     (assert!
      (exist []
             (eq-sym cpred neutrino.cls/basic_type is-basic)
             (eq-sym cpred neutrino.cls/owned is-owned)
             (inst-super-constraints cpred t aux inst-super)))
     (assume-one-constraint is-basic is-owned cpred t aux)
     (assume-constraints-stmt inst-super))

```
Unify expected vs actual class auxiliary type arguments with clear diagnostics.
```clojure
(all [cpred t expected actual]
     (unify-constraint-aux cpred t expected actual) <-
     (unify-aux-by-cls cpred t expected actual))

(all [cpred t expected actual]
     (unify-aux-by-cls cpred t expected actual) <-
     (exist [ft fe fa]
            (fmt-type t ft)
            (fmt-type-list expected fe)
            (fmt-type-list actual fa)
            (= actual expected
               ! "Type class" cpred "argument mismatch for" ft
               ": expected" fe ", found" fa)))

(all [pat body ea er aa ar]
     (unify-lambda-aux pat body ea er aa ar) <-
     (exist [fea faa fer far]
            (fmt-type ea fea)
            (fmt-type aa faa)
            (= aa ea
               ! "Type mismatch in lambda parameter" pat ": inferred" fea
               ", expected" faa)
            (fmt-type er fer)
            (fmt-type ar far)
            (= ar er
               ! "Type mismatch in lambda body" body ": inferred" fer
               ", expected" far)))

(all [t ea er aa ar]
     (unify-fn-once-generic t ea er aa ar) <-
     (exist [ft fea faa fer far]
            (fmt-type t ft)
            (fmt-type ea fea)
            (fmt-type aa faa)
            (= aa ea
               ! "Type mismatch invoking" ft "with ![]: expected argument of type" fea
               ", found" faa)
            (fmt-type er fer)
            (fmt-type ar far)
            (= ar er
               ! "Return type mismatch invoking" ft "with ![]: expected" fer
               ", found" far)))

(all [t ea er aa ar]
     (unify-fn-many-generic t ea er aa ar) <-
     (exist [ft fea faa fer far]
            (fmt-type t ft)
            (fmt-type ea fea)
            (fmt-type aa faa)
            (= aa ea
               ! "Type mismatch invoking" ft "with []: expected argument of type" fea
               ", found" faa)
            (fmt-type er fer)
            (fmt-type ar far)
            (= ar er
               ! "Return type mismatch invoking" ft "with []: expected" fer
               ", found" far)))

(all [lam t ea er aa ar]
     (unify-fn-once-lam lam t ea er aa ar) <-
     (unify-fn-once-generic t ea er aa ar))
(all [pat body _caps t ea er aa ar]
     (unify-fn-once-lam [:lam-once pat body _caps] t ea er aa ar) <-
     (unify-lambda-aux pat body ea er aa ar))

(all [lam t ea er aa ar]
     (unify-fn-many-lam lam t ea er aa ar) <-
     (unify-fn-many-generic t ea er aa ar))
(all [pat body _caps t ea er aa ar]
     (unify-fn-many-lam [:lam-many pat body _caps] t ea er aa ar) <-
     (unify-lambda-aux pat body ea er aa ar))

(all [t ea er aa ar]
     (unify-fn-once-aux t ea er aa ar) <-
     (unify-fn-once-generic t ea er aa ar))
(all [a r caps lam ea er aa ar]
     (unify-fn-once-aux [neutrino.builtin/fn-once a r caps lam] ea er aa ar) <-
     (unify-fn-once-lam lam [neutrino.builtin/fn-once a r caps lam] ea er aa ar))

(all [t ea er aa ar]
     (unify-fn-many-aux t ea er aa ar) <-
     (unify-fn-many-generic t ea er aa ar))
(all [a r caps lam ea er aa ar]
     (unify-fn-many-aux [neutrino.builtin/fn-many a r caps lam] ea er aa ar) <-
     (unify-fn-many-lam lam [neutrino.builtin/fn-many a r caps lam] ea er aa ar))

(all [t ea er aa ar]
     (unify-aux-by-cls neutrino.cls/fn-once t [ea er] [aa ar]) <-
     (unify-fn-once-aux t ea er aa ar))

(all [t ea er aa ar]
     (unify-aux-by-cls neutrino.cls/fn-many t [ea er] [aa ar]) <-
     (unify-fn-many-aux t ea er aa ar))

(all [is-basic is-owned cpred t aux] (assume-one-constraint is-basic is-owned cpred t aux) =>)
(all [is-owned cpred t aux
      already-b]
     (assume-one-constraint :yes is-owned cpred t aux) =>
     (assert! (basic-type-kind t already-b))
     (assume-basic-if-new already-b t))
(all [is-owned cpred t aux]
     (assume-one-constraint :no is-owned cpred t aux) =>
     (assume-nonbasic-constraint is-owned cpred t aux))

(all [is-owned cpred t aux] (assume-nonbasic-constraint is-owned cpred t aux) =>)
(all [cpred t aux
      already-o]
     (assume-nonbasic-constraint :yes cpred t aux) =>
     (assert! (assumed-owned t already-o))
     (assume-owned-if-new already-o t))
(all [cpred t aux]
     (assume-nonbasic-constraint :no cpred t aux) =>
     (assume-constraint-by-aux aux cpred t))

(all [already-o t] (assume-owned-if-new already-o t) =>)
(all [t]
     (assume-owned-if-new :no t) =>
     (fact (assumed-owned t :yes)))

(all [aux cpred t] (assume-constraint-by-aux aux cpred t) =>)
(all [a as cpred t]
     (assume-constraint-by-aux [a & as] cpred t) =>
     (with-meta [$cpred cpred $t t $aux [a & as]]
       (all [req-aux]
            ($cpred $t req-aux) <-
            (unify-constraint-aux $cpred $t $aux req-aux))))
(all [cpred t]
     (assume-constraint-by-aux [] cpred t) =>
     (with-meta [$cpred cpred $t t]
       (fact ($cpred $t []))))

(all [already-b t] (assume-basic-if-new already-b t) =>)
(all [t]
     (assume-basic-if-new :no t) =>
     (fact (basic-type-kind t :yes)))

```
### Left-to-Right Type-Variable Flow Validation
Verifies that all type variables in `where` constraints and return types are
inferable from the parameter types (for functions/methods) or instance head +
input class parameters (for instances), flowing strictly left to right.

```clojure
(all [sym] (known-tvar sym :no))
(on-conflict [sym _v] (known-tvar sym _v)
  ! "Duplicate known-tvar for" sym)

(all [vars] (mark-known-tvars vars) =>)
(all [v vs]
     (mark-known-tvars [v & vs]) =>
     (mark-known-tvar-if-new v)
     (mark-known-tvars vs))

(all [v flag]
     (mark-known-tvar-if-new v) =>
     (assert! (known-tvar v flag))
     (mark-known-tvar-add flag v))

(all [flag v] (mark-known-tvar-add flag v) =>)
(all [v]
     (mark-known-tvar-add :no v) =>
     (fact (known-tvar v :yes)))

```
Check that every type variable in `vars` is already known.
```clojure
(all [vars] (check-all-known-tvars vars ! "Expected vector of type vars, got" vars))
(all [v vs]
     (check-all-known-tvars [v & vs]) <-
     (exist [flag]
            (known-tvar v flag)
            (= flag :yes ! "Type variable" v "cannot be inferred in this context"))
     (check-all-known-tvars vs))
(fact (check-all-known-tvars []))

```
Walk `constraints` left-to-right, checking that each constraint's subject
(and `:in` class args) only use known type variables, then adding type vars
from its `:out` class args to `known-tvar`, and finally checking `target-types`.
```clojure
(all [cs target-types]
     (check-type-flow-constraints cs target-types ! "Invalid constraints" cs))
(all [t-node cref cs target-types]
     (check-type-flow-constraints [[:constraint t-node cref] & cs] target-types) <-
     (exist [out-vars]
            (check-one-flow-constraint t-node cref out-vars)
            (given (mark-known-tvars out-vars)
                   (check-type-flow-constraints cs target-types))))

(all [t-node cref out-vars]
     (check-one-flow-constraint t-node cref out-vars) <-
     (exist [subj-vars modes arg-nodes in-nodes out-nodes in-vars]
            (frame (collect-tvars-list [t-node] [] subj-vars))
            (check-all-known-tvars subj-vars)
            (class-ref-modes-and-args cref modes arg-nodes)
            (split-by-modes modes arg-nodes in-nodes out-nodes)
            (frame (collect-tvars-list in-nodes [] in-vars))
            (check-all-known-tvars in-vars)
            (frame (collect-tvars-list out-nodes [] out-vars))))
(all [target-types]
     (check-type-flow-constraints [] target-types) <-
     (exist [ret-vars]
            (frame (collect-tvars-list target-types [] ret-vars))
            (check-all-known-tvars ret-vars)))

(all [cref modes args] (class-ref-modes-and-args cref modes args ! "Invalid class ref" cref))
(all [id sym _cp modes _sv _cps _ms _inst]
     (class-ref-modes-and-args [:named_class id] modes []) <-
     (= id [:ident sym])
     (class-info sym _cp modes _sv _cps _ms _inst))
(all [id sym args _cp modes _sv _cps _ms _inst]
     (class-ref-modes-and-args [:named_class id [:type_list & args]] modes args) <-
     (= id [:ident sym])
     (class-info sym _cp modes _sv _cps _ms _inst))
(all [a r] (class-ref-modes-and-args [:fn_once_class a r] [:in :out] [a r]))
(all [a r] (class-ref-modes-and-args [:fn_many_class a r] [:in :out] [a r]))

```
Wait: for `F : (A -> R)` in `where` clauses (like `where F : (T -> NXT)`),
BOTH `A` and `R` can be inferred from `F`! Let's check `map(S, F) : seq(T2)`:
`S : seq(T1)` introduces `T1`; `F : (T1 ~> T2)` has `T1` already known and
introduces `T2`. What about `declare apply_once(F, int64) -> int64 where F : (int64 -> int64)`?
`int64` has 0 type vars. What about `declare f(F) -> A where F : (A -> R)`?
Since `F` determines `(A, R)` in `cls-fn-once`, BOTH `A` and `R` are `:out`
relative to `F`! Wait: let's verify `class P : proc(W, T)` too:
`do(W, P) -> (W, result(T))` has `W` in args (`:in`), `T` only in ret (`:out`).
For `F : (A -> R)`, `A` is in `(![] )(F, A)` args, so `A` is `:in` for `instance`
heads, and in `where F : (A -> R)` if `A` wasn't known yet (rare) wait: in
`map` and `filter` and `let_io` and `bind_maybe` and `map_list`, `T1` is ALWAYS
known before `F : (T1 -> T2)`! Let's check:
- `map_list(list(T1), F) -> list(T2) where F : (T1 ~> T2)`: `T1` in params!
- `map(S, F) : seq(T2) where S : seq(T1), F : (T1 ~> T2)`: `T1` from `S : seq(T1)`!
- `filter(S, F) : seq(T) where S : seq(T), T : delete, F : (&T ~> bool)`: `T` from `S : seq(T)`!
- `let_io(P, F, T1) : proc(W, T1) where P : proc(W, T), T : delete, F : (T -> NXT), F : delete, NXT : proc(W, T1)`: `W` is `:in` of `proc`, `T` from `P : proc(W, T)`, `NXT` from `F : (T -> NXT)`!
- `let(T1, F) -> T2 where F : (T1 -> T2)`: `T1` in params!
- `update_first((T1, T2), F) -> (T1, T2) where F : (T1 -> T1)`: `T1` in params!
Every single one has `:in` known BEFORE the constraint!
```clojure
(all [modes args ins outs] (split-by-modes modes args ins outs ! "Mode/arg mismatch:" modes args))
(all [m ms a as ins outs]
     (split-by-modes [m & ms] [a & as] ins outs) <-
     (split-by-mode-one m a ms as ins outs))
(fact (split-by-modes [] [] [] []))

(all [m a ms as ins outs] (split-by-mode-one m a ms as ins outs ! "Invalid mode" m))
(all [a ms as ins outs]
     (split-by-mode-one :in a ms as [a & ins] outs) <-
     (split-by-modes ms as ins outs))
(all [a ms as ins outs]
     (split-by-mode-one :out a ms as ins [a & outs]) <-
     (split-by-modes ms as ins outs))

```
## Structs, Unions, and Built-in Algebraic Data Types

`union-def` maps a canonical union type constructor symbol to
`[tparams-template options]`, where each option is `[opt-key opt-name arity field-types]`.
```clojure
(all [canon tparams opts]
     (union-def canon tparams opts !))
(on-conflict [canon _tp _opts] (union-def canon _tp _opts)
  ! "Conflicting union definition for" canon ". Previous definition:" ?prev)

```
`union-opt` maps a union option key (e.g. `example/leaf-1` or `neutrino.builtin/just-1`)
to `[canon tparams fields idx]`.
```clojure
(all [opt-key canon tparams fields idx]
     (union-opt opt-key canon tparams fields idx ! "Unknown union option" opt-key))
(on-conflict [opt-key _c _tp _fs _i] (union-opt opt-key _c _tp _fs _i)
  ! "Conflicting union option" opt-key ". Previous definition:" ?prev)

```
`struct-ctor` maps a struct constructor key to `[canon tparams fields]`.
```clojure
(all [ctor-key canon tparams fields]
     (struct-ctor ctor-key canon tparams fields ! ctor-key "is not a struct constructor"))
(on-conflict [ctor-key _c _tp _fs] (struct-ctor ctor-key _c _tp _fs)
  ! "Conflicting struct constructor" ctor-key ". Previous definition:" ?prev)

```
`is-ctor0` classifies zero-arity constructors (struct or union option) so
patterns like `void`, `input`, `none`, `true`, `false` are distinguished from
variable bindings.
```clojure
(all [sym res]
     (is-ctor0 sym res) <-
     (exist [s]
            (symbol-name sym s)
            (builtin-ctor0 s res)))
(on-conflict [sym _res] (is-ctor0 sym _res)
  ! "Conflicting zero-arity constructor" sym ". Previous definition:" ?prev)

(all [s] (builtin-ctor0 s :no))
(fact (builtin-ctor0 "true" [:union neutrino.builtin/true]))
(fact (builtin-ctor0 "false" [:union neutrino.builtin/false]))
(fact (builtin-ctor0 "void" [:struct neutrino.builtin/void]))
(fact (builtin-ctor0 "none" [:union neutrino.builtin/none]))

```
Built-in union & struct definitions.
```clojure
(fact (union-def neutrino.builtin/bool []
                 [[neutrino.builtin/true-0 neutrino.builtin/true 0 []]
                  [neutrino.builtin/false-0 neutrino.builtin/false 0 []]]))
(fact (union-opt neutrino.builtin/true-0 neutrino.builtin/bool [] [] 0))
(fact (union-opt neutrino.builtin/false-0 neutrino.builtin/bool [] [] 1))

(fact (union-def neutrino.builtin/list [neutrino.gen/T]
                 [[neutrino.builtin/nil-0 neutrino.builtin/nil 0 []]
                  [neutrino.builtin/cons-2 neutrino.builtin/cons 2 [neutrino.gen/T [neutrino.builtin/list neutrino.gen/T]]]]))
(fact (union-opt neutrino.builtin/nil-0 neutrino.builtin/list [neutrino.gen/T] [] 0))
(fact (union-opt neutrino.builtin/cons-2 neutrino.builtin/list [neutrino.gen/T]
                 [neutrino.gen/T [neutrino.builtin/list neutrino.gen/T]] 1))

(fact (union-def neutrino.builtin/maybe [neutrino.gen/T]
                 [[neutrino.builtin/just-1 neutrino.builtin/just 1 [neutrino.gen/T]]
                  [neutrino.builtin/none-0 neutrino.builtin/none 0 []]]))
(fact (union-opt neutrino.builtin/just-1 neutrino.builtin/maybe [neutrino.gen/T] [neutrino.gen/T] 0))
(fact (union-opt neutrino.builtin/none-0 neutrino.builtin/maybe [neutrino.gen/T] [] 1))

(fact (union-def neutrino.builtin/result [neutrino.gen/T]
                 [[neutrino.builtin/ok-1 neutrino.builtin/ok 1 [neutrino.gen/T]]
                  [neutrino.builtin/error-1 neutrino.builtin/error 1 [[neutrino.builtin/string]]]]))
(fact (union-opt neutrino.builtin/ok-1 neutrino.builtin/result [neutrino.gen/T] [neutrino.gen/T] 0))
(fact (union-opt neutrino.builtin/error-1 neutrino.builtin/result [neutrino.gen/T] [[neutrino.builtin/string]] 1))

(fact (struct-ctor neutrino.builtin/void-0 neutrino.builtin/void [] []))
(fact (d0-meta neutrino.builtin/void [:struct [] []]))
(fact (d0-meta neutrino.builtin/io [:struct [] []]))

```
Lookup helper for union options (checks user-defined first, then built-in name).
```clojure
(all [sym arity canon tparams fields idx]
     (lookup-union-opt sym arity canon tparams fields idx) <-
     (exist [key found]
            (make-fn-key sym arity key)
            (has-user-union-opt key found)
            (lookup-union-opt-dispatch found key sym arity canon tparams fields idx)))

(all [key] (has-user-union-opt key :no))
(on-conflict [key _f] (has-user-union-opt key _f)
  ! "Conflicting union option" key ". Previous definition:" ?prev)

(all [found key sym arity canon tparams fields idx]
     (lookup-union-opt-dispatch found key sym arity canon tparams fields idx
                                ! "Invalid flag" found))
(all [key sym arity canon tparams fields idx]
     (lookup-union-opt-dispatch :yes key sym arity canon tparams fields idx) <-
     (union-opt key canon tparams fields idx))
(all [key sym arity canon tparams fields idx]
     (lookup-union-opt-dispatch :no key sym arity canon tparams fields idx) <-
     (exist [s bkey]
            (symbol-name sym s)
            (symbolize "neutrino.builtin" [s arity] bkey)
            (union-opt bkey canon tparams fields idx ! "Unknown union option" sym)))

```
Lookup helper for struct constructors (checks user-defined first, then built-in).
```clojure
(all [key] (has-user-struct-ctor key :no))
(on-conflict [key _f] (has-user-struct-ctor key _f)
  ! "Conflicting struct constructor" key ". Previous definition:" ?prev)

(all [sym arity canon tparams fields]
     (lookup-struct-ctor sym arity canon tparams fields) <-
     (exist [key found]
            (make-fn-key sym arity key)
            (has-user-struct-ctor key found)
            (lookup-struct-ctor-dispatch found key sym arity canon tparams fields)))

(all [found key sym arity canon tparams fields]
     (lookup-struct-ctor-dispatch found key sym arity canon tparams fields ! "Invalid flag" found))
(all [key sym arity canon tparams fields]
     (lookup-struct-ctor-dispatch :yes key sym arity canon tparams fields) <-
     (struct-ctor key canon tparams fields))
(all [key sym arity canon tparams fields]
     (lookup-struct-ctor-dispatch :no key sym arity canon tparams fields) <-
     (exist [s bkey]
            (symbol-name sym s)
            (symbolize "neutrino.builtin" [s arity] bkey)
            (struct-ctor bkey canon tparams fields ! sym "is not a struct constructor")))

```
### Coinductive `delete` Auto-Derivation
When defining a `struct` or `union`, we check whether all its fields are
deletable assuming the type itself is deletable (for recursive types like
`tree(T)` or `expr(T)`), and collect only the type parameters that actually
require `delete` (excluding phantom parameters and parameters under `&T`).

```clojure
(all [canon] (type-deletable-info canon :no))
(on-conflict [canon _res] (type-deletable-info canon _res)
  ! "Duplicate deletable-info for" canon)
(fact (type-deletable-info neutrino.builtin/int64 [:yes []]))
(fact (type-deletable-info neutrino.builtin/float64 [:yes []]))
(fact (type-deletable-info neutrino.builtin/string [:yes []]))
(fact (type-deletable-info neutrino.builtin/bool [:yes []]))
(fact (type-deletable-info neutrino.builtin/void [:yes []]))
(fact (type-deletable-info neutrino.builtin/io :no))
(fact (type-deletable-info neutrino.builtin/list [:yes [0]]))
(fact (type-deletable-info neutrino.builtin/maybe [:yes [0]]))
(fact (type-deletable-info neutrino.builtin/result [:yes [0]]))
(fact (type-deletable-info neutrino.builtin/array [:yes [0]]))

```
Given a list of field types (using `neutrino.gen/<name>` template symbols for
the type's own parameters), compute `res = [:yes req-vars]` or `:no`.
```clojure
(all [fields res]
     (analyze-fields-deletable fields res) <-
     (analyze-fields-del-loop fields [] res))

(all [fields acc res] (analyze-fields-del-loop fields acc res ! "Invalid fields" fields))
(all [f fs acc res]
     (analyze-fields-del-loop [f & fs] acc res) <-
     (exist [r1]
            (analyze-type-del f acc r1)
            (analyze-fields-del-cont r1 fs res)))
(all [acc] (analyze-fields-del-loop [] acc [:yes acc]))

(all [r1 fs res] (analyze-fields-del-cont r1 fs res ! "Invalid flag" r1))
(all [fs] (analyze-fields-del-cont :no fs :no))
(all [acc fs res]
     (analyze-fields-del-cont [:yes acc] fs res) <-
     (analyze-fields-del-loop fs acc res))

(all [t acc res]
     (analyze-type-del t acc res) <-
     (exist [k]
            (inspect t k)
            (analyze-type-del-kind k t acc res)))

(all [k t acc res] (analyze-type-del-kind k t acc :no))
```
A template type variable symbol (`neutrino.gen/<P>`) requires `P : delete`
(deduplicated via `sym-in-vec` so repeated fields don't duplicate constraints).
```clojure
(all [sym acc res]
     (analyze-type-del-kind :symbol sym acc res) <-
     (exist [seen]
            (sym-in-vec acc sym seen)
            (analyze-tvar-del seen sym acc res)))
(all [seen sym acc res] (analyze-tvar-del seen sym acc res ! "Invalid flag" seen))
(all [sym acc] (analyze-tvar-del :yes sym acc [:yes acc]))
(all [sym acc]
     (analyze-tvar-del :no sym acc [:yes [sym & acc]]))

```
Compound canonical type `[head & args]`.
```clojure
(all [head args acc res]
     (analyze-type-del-kind :vector [head & args] acc res) <-
     (analyze-ctor-del head args acc res))

(all [head args acc res]
     (analyze-ctor-del head args acc res) <-
     (exist [info]
            (type-deletable-info head info)
            (analyze-ctor-del-info info args acc res)))
```
References `&T` are always deletable regardless of `T`.
```clojure
(all [args acc] (analyze-ctor-del neutrino.builtin/ref args acc [:yes acc]))
```
Tuples are deletable iff all elements are deletable.
```clojure
(all [args acc res]
     (analyze-ctor-del neutrino.builtin/tuple args acc res) <-
     (analyze-fields-del-loop args acc res))

(all [info args acc res] (analyze-ctor-del-info info args acc res ! "Invalid info" info))
(all [args acc] (analyze-ctor-del-info :no args acc :no))
(all [needed-idxs args acc res]
     (analyze-ctor-del-info [:yes needed-idxs] args acc res) <-
     (exist [selected]
            (select-by-indices needed-idxs args selected)
            (analyze-fields-del-loop selected acc res)))

```
Select elements at 0-based integer indices (using `nth-elem`).
```clojure
(all [idxs xs out] (select-by-indices idxs xs out ! "Invalid indices" idxs))
(all [i is xs e rest]
     (select-by-indices [i & is] xs [e & rest]) <-
     (nth-elem xs i e)
     (select-by-indices is xs rest))
(all [xs] (select-by-indices [] xs []))

```
`nth-elem` using unary or integer indexing via `index-of` / `take-by-idx`.
```clojure
(all [xs idx out]
     (nth-elem xs idx out) <-
     (nth-elem-walk xs [] idx out))
(all [xs count idx out] (nth-elem-walk xs count idx out ! "Index out of bounds:" idx))
(all [x xs count idx out]
     (nth-elem-walk [x & xs] count idx out) <-
     (exist [len eq]
            (length count len)
            (eq-int len idx eq)
            (nth-elem-cont eq x xs [:s & count] idx out)))

(all [a res] (same-int a res ! "Invalid int" a))
(all [a xs] (same-int [a & xs] :no))
(all [a] (same-int [a] :no))
(on-conflict [a _r] (same-int a _r) ! "Duplicate same-int")
(all [a b res]
     (eq-int a b res) <-
     (frame (given (fact (same-int [a] :yes))
                   (same-int [b] res))))

(all [eq x xs next-c idx out] (nth-elem-cont eq x xs next-c idx out ! "Invalid eq" eq))
(all [x xs next-c idx] (nth-elem-cont :yes x xs next-c idx x))
(all [x xs next-c idx out]
     (nth-elem-cont :no x xs next-c idx out) <-
     (nth-elem-walk xs next-c idx out))

```
Find indices of `req-vars` inside `tparams` so `type-deletable-info` knows
which arguments of a user type constructor require `delete`.
```clojure
(all [tparams req-vars idxs]
     (find-needed-indices tparams req-vars idxs) <-
     (find-needed-idxs-loop tparams [] req-vars idxs))

(all [tps count req out] (find-needed-idxs-loop tps count req out ! "Invalid tparams" tps))
(all [tp tps count req out]
     (find-needed-idxs-loop [tp & tps] count req out) <-
     (exist [in-req len]
            (sym-in-vec req tp in-req)
            (length count len)
            (find-needed-idxs-cont in-req len tps [:s & count] req out)))
(all [count req] (find-needed-idxs-loop [] count req []))

(all [in-req len tps next-c req out]
     (find-needed-idxs-cont in-req len tps next-c req out ! "Invalid flag" in-req))
(all [len tps next-c req rest]
     (find-needed-idxs-cont :yes len tps next-c req [len & rest]) <-
     (find-needed-idxs-loop tps next-c req rest))
(all [len tps next-c req out]
     (find-needed-idxs-cont :no len tps next-c req out) <-
     (find-needed-idxs-loop tps next-c req out))

(all [xs s res] (sym-in-vec xs s res ! "Invalid vec" xs))
(all [x xs s res]
     (sym-in-vec [x & xs] s res) <-
     (exist [eq]
            (eq-sym x s eq)
            (sym-in-vec-cont eq xs s res)))
(all [s] (sym-in-vec [] s :no))

(all [eq xs s res] (sym-in-vec-cont eq xs s res ! "Invalid eq" eq))
(all [xs s] (sym-in-vec-cont :yes xs s :yes))
(all [xs s res]
     (sym-in-vec-cont :no xs s res) <-
     (sym-in-vec xs s res))

```
Build delete constraints `[[neutrino.cls/delete v []] ...]` for required type vars.
```clojure
(all [vs cs] (make-delete-constraints vs cs ! "Invalid vars" vs))
(all [v vs rest]
     (make-delete-constraints [v & vs] [[neutrino.cls/delete v []] & rest]) <-
     (make-delete-constraints vs rest))
(fact (make-delete-constraints [] []))

```
Monotone fixpoint over required type-parameter indices for recursive
`struct`/`union` `delete` derivation (handles swapped/nested recursive args
such as `union weird(A, B) = base(A) | rec(weird(B, A))`).
```clojure
(all [name gtparams fields del-res]
     (analyze-recursive-deletable name gtparams fields del-res) <-
     (analyze-rec-del-iter name gtparams fields [] del-res))

(all [name gtparams fields prev-idxs del-res]
     (analyze-rec-del-iter name gtparams fields prev-idxs del-res) <-
     (exist [r1]
            (frame
             (given (fact (type-deletable-info name [:yes prev-idxs]))
                    (analyze-fields-deletable fields r1)))
            (analyze-rec-del-step r1 name gtparams fields prev-idxs del-res)))

(all [r1 name gtparams fields prev-idxs del-res]
     (analyze-rec-del-step r1 name gtparams fields prev-idxs del-res ! "Invalid del result" r1))
(all [name gtparams fields prev-idxs]
     (analyze-rec-del-step :no name gtparams fields prev-idxs :no))
(all [req-vars name gtparams fields prev-idxs del-res]
     (analyze-rec-del-step [:yes req-vars] name gtparams fields prev-idxs del-res) <-
     (exist [new-idxs len1 len2 same]
            (find-needed-indices gtparams req-vars new-idxs)
            (length prev-idxs len1)
            (length new-idxs len2)
            (eq-int len1 len2 same)
            (analyze-rec-del-cont same req-vars new-idxs name gtparams fields del-res)))

(all [same req-vars new-idxs name gtparams fields del-res]
     (analyze-rec-del-cont same req-vars new-idxs name gtparams fields del-res ! "Invalid flag" same))
(all [req-vars new-idxs name gtparams fields]
     (analyze-rec-del-cont :yes req-vars new-idxs name gtparams fields [:yes req-vars]))
(all [req-vars new-idxs name gtparams fields del-res]
     (analyze-rec-del-cont :no req-vars new-idxs name gtparams fields del-res) <-
     (analyze-rec-del-iter name gtparams fields new-idxs del-res))

```
Emit `neutrino.cls/delete` instance and `type-deletable-info` if deletable.
```clojure
(all [del-res canon tparams] (emit-auto-delete del-res canon tparams) =>)
(all [req-vars canon tparams
      needed-idxs del-cs head]
     (emit-auto-delete [:yes req-vars] canon tparams) =>
     (assert!
      (exist []
             (find-needed-indices tparams req-vars needed-idxs)
             (make-delete-constraints req-vars del-cs)
             (= head [canon & tparams])))
     (fact (type-deletable-info canon [:yes needed-idxs]))
     (emit-instance-rule neutrino.cls/delete tparams head [] del-cs))

```
### Coinductive Reference-Containment Analysis (`type-ref-info` / `type-ref-status`)
Classifies canonical types into:
- `:concrete-ref` — structurally contains `&` (directly, in a struct/union/
  tuple/array field, or in a closure's capture list)
- `:poly-ref`     — contains a type variable symbol that could be instantiated
  with a reference-bearing type (and does not structurally contain `&`)
- `:no-ref`       — guaranteed reference-free

```clojure
(all [canon] (type-ref-info canon :never))
(on-conflict [canon _res] (type-ref-info canon _res)
  ! "Duplicate type-ref-info for" canon)
(fact (type-ref-info neutrino.builtin/int64 :never))
(fact (type-ref-info neutrino.builtin/float64 :never))
(fact (type-ref-info neutrino.builtin/string :never))
(fact (type-ref-info neutrino.builtin/bool :never))
(fact (type-ref-info neutrino.builtin/void :never))
(fact (type-ref-info neutrino.builtin/io :never))
(fact (type-ref-info neutrino.builtin/list [:params [0]]))
(fact (type-ref-info neutrino.builtin/maybe [:params [0]]))
(fact (type-ref-info neutrino.builtin/result [:params [0]]))
(fact (type-ref-info neutrino.builtin/array [:params [0]]))

```
Analyze a list of template field types to compute `:always` or `[:vars vs]`.
```clojure
(all [fields res]
     (analyze-fields-ref fields res) <-
     (analyze-fields-ref-loop fields [] res))

(all [fields acc res] (analyze-fields-ref-loop fields acc res ! "Invalid fields" fields))
(all [f fs acc res]
     (analyze-fields-ref-loop [f & fs] acc res) <-
     (exist [r1]
            (analyze-type-ref f acc r1)
            (analyze-fields-ref-cont r1 fs res)))
(all [acc] (analyze-fields-ref-loop [] acc [:vars acc]))

(all [r1 fs res] (analyze-fields-ref-cont r1 fs res ! "Invalid ref result" r1))
(all [fs] (analyze-fields-ref-cont :always fs :always))
(all [acc fs res]
     (analyze-fields-ref-cont [:vars acc] fs res) <-
     (analyze-fields-ref-loop fs acc res))

(all [t acc res]
     (analyze-type-ref t acc res) <-
     (exist [k]
            (inspect t k)
            (analyze-type-ref-kind k t acc res)))

(all [k t acc res] (analyze-type-ref-kind k t acc [:vars acc]))
(all [sym acc res]
     (analyze-type-ref-kind :symbol sym acc res) <-
     (exist [seen]
            (sym-in-vec acc sym seen)
            (analyze-tvar-ref seen sym acc res)))
(all [seen sym acc res] (analyze-tvar-ref seen sym acc res ! "Invalid flag" seen))
(all [sym acc] (analyze-tvar-ref :yes sym acc [:vars acc]))
(all [sym acc] (analyze-tvar-ref :no sym acc [:vars [sym & acc]]))

(all [head args acc res]
     (analyze-type-ref-kind :vector [head & args] acc res) <-
     (analyze-ctor-ref head args acc res))

(all [head args acc res]
     (analyze-ctor-ref head args acc res) <-
     (exist [info]
            (type-ref-info head info)
            (analyze-ctor-ref-info info args acc res)))
(all [args acc] (analyze-ctor-ref neutrino.builtin/ref args acc :always))
(all [args acc res]
     (analyze-ctor-ref neutrino.builtin/tuple args acc res) <-
     (analyze-fields-ref-loop args acc res))

(all [info args acc res] (analyze-ctor-ref-info info args acc res ! "Invalid ref info" info))
(all [args acc] (analyze-ctor-ref-info :never args acc [:vars acc]))
(all [args acc] (analyze-ctor-ref-info :always args acc :always))
(all [needed-idxs args acc res]
     (analyze-ctor-ref-info [:params needed-idxs] args acc res) <-
     (exist [selected]
            (select-by-indices needed-idxs args selected)
            (analyze-fields-ref-loop selected acc res)))

```
Monotone fixpoint over ref-bearing type-parameter indices for recursive types.
```clojure
(all [name gtparams fields ref-res]
     (analyze-recursive-ref name gtparams fields ref-res) <-
     (analyze-rec-ref-iter name gtparams fields [] ref-res))

(all [name gtparams fields prev-idxs ref-res]
     (analyze-rec-ref-iter name gtparams fields prev-idxs ref-res) <-
     (exist [r1]
            (frame
             (given (fact (type-ref-info name [:params prev-idxs]))
                    (analyze-fields-ref fields r1)))
            (analyze-rec-ref-step r1 name gtparams fields prev-idxs ref-res)))

(all [r1 name gtparams fields prev-idxs ref-res]
     (analyze-rec-ref-step r1 name gtparams fields prev-idxs ref-res ! "Invalid ref step" r1))
(all [name gtparams fields prev-idxs]
     (analyze-rec-ref-step :always name gtparams fields prev-idxs :always))
(all [req-vars name gtparams fields prev-idxs ref-res]
     (analyze-rec-ref-step [:vars req-vars] name gtparams fields prev-idxs ref-res) <-
     (exist [new-idxs len1 len2 same]
            (find-needed-indices gtparams req-vars new-idxs)
            (length prev-idxs len1)
            (length new-idxs len2)
            (eq-int len1 len2 same)
            (analyze-rec-ref-cont same new-idxs name gtparams fields ref-res)))

(all [same new-idxs name gtparams fields ref-res]
     (analyze-rec-ref-cont same new-idxs name gtparams fields ref-res ! "Invalid flag" same))
(all [new-idxs name gtparams fields res]
     (analyze-rec-ref-cont :yes new-idxs name gtparams fields res) <-
     (finalize-ref-idxs new-idxs res))
(all [new-idxs name gtparams fields ref-res]
     (analyze-rec-ref-cont :no new-idxs name gtparams fields ref-res) <-
     (analyze-rec-ref-iter name gtparams fields new-idxs ref-res))

(all [idxs res] (finalize-ref-idxs idxs res ! "Invalid idxs" idxs))
(all [i is] (finalize-ref-idxs [i & is] [:params [i & is]]))
(fact (finalize-ref-idxs [] :never))

(all [ref-res canon] (emit-type-ref-info ref-res canon) =>)
(all [canon]
     (emit-type-ref-info :always canon) =>
     (fact (type-ref-info canon :always)))
(all [idxs canon]
     (emit-type-ref-info [:params idxs] canon) =>
     (fact (type-ref-info canon [:params idxs])))

```
Join two ref-statuses (`:concrete-ref` > `:poly-ref` > `:no-ref`).
```clojure
(all [a b out] (join-ref-status a b out ! "Invalid ref status" a b))
(all [b] (join-ref-status :concrete-ref b :concrete-ref))
(all [b out] (join-ref-status :poly-ref b out) <- (join-ref-poly b out))
(all [b] (join-ref-status :no-ref b b))

(all [b out] (join-ref-poly b out ! "Invalid ref status" b))
(fact (join-ref-poly :concrete-ref :concrete-ref))
(fact (join-ref-poly :poly-ref :poly-ref))
(fact (join-ref-poly :no-ref :poly-ref))

```
Classify any canonical type `t` into `:concrete-ref`, `:poly-ref`, or `:no-ref`.
```clojure
(all [t st]
     (type-ref-status t st) <-
     (exist [k]
            (inspect t k)
            (type-ref-status-kind k t st)))

(all [k t] (type-ref-status-kind k t :no-ref))
(all [sym st]
     (type-ref-status-kind :symbol sym st) <-
     (exist [is-o]
            (assumed-owned sym is-o)
            (tvar-ref-status is-o st)))
(all [is-o st] (tvar-ref-status is-o st ! "Invalid flag" is-o))
(fact (tvar-ref-status :yes :no-ref))
(fact (tvar-ref-status :no :poly-ref))
(all [head args st]
     (type-ref-status-kind :vector [head & args] st) <-
     (type-ref-status-vec head args st))

(all [head args st]
     (type-ref-status-vec head args st) <-
     (exist [info]
            (type-ref-info head info)
            (type-ref-status-info info args st)))
(all [args] (type-ref-status-vec neutrino.builtin/ref args :concrete-ref))
(all [args st]
     (type-ref-status-vec neutrino.builtin/tuple args st) <-
     (type-ref-status-list args :no-ref st))
(all [_a _r caps _lam st]
     (type-ref-status-vec neutrino.builtin/fn-once [_a _r caps _lam] st) <-
     (type-ref-status-list caps :no-ref st))
(all [_a _r caps _lam st]
     (type-ref-status-vec neutrino.builtin/fn-many [_a _r caps _lam] st) <-
     (type-ref-status-list caps :no-ref st))

(all [info args st] (type-ref-status-info info args st ! "Invalid type-ref-info" info))
(all [args] (type-ref-status-info :never args :no-ref))
(all [args] (type-ref-status-info :always args :concrete-ref))
(all [idxs args st]
     (type-ref-status-info [:params idxs] args st) <-
     (exist [selected]
            (select-by-indices idxs args selected)
            (type-ref-status-list selected :no-ref st)))

(all [ts acc out] (type-ref-status-list ts acc out ! "Invalid type list" ts))
(all [t ts acc out]
     (type-ref-status-list [t & ts] acc out) <-
     (exist [st mid]
            (type-ref-status t st)
            (join-ref-status acc st mid)
            (type-ref-status-list ts mid out)))
(all [acc] (type-ref-status-list [] acc acc))

```
Per-function return-reference policy (`:arg0` vs `:union`).
```clojure
(all [fn-key] (fn-ref-policy fn-key :union))
(on-conflict [fn-key _p] (fn-ref-policy fn-key _p)
  ! "Duplicate fn-ref-policy for" fn-key)

(all [s arity] (builtin-fn-ref-policy s arity :union))
(fact (builtin-fn-ref-policy "array_get" 2 :arg0))

(all [sym arity policy]
     (lookup-fn-ref-policy sym arity policy) <-
     (exist [key found]
            (make-fn-key sym arity key)
            (has-fn-sig key found)
            (lookup-fn-ref-policy-k found key sym arity policy)))

(all [found key sym arity policy]
     (lookup-fn-ref-policy-k found key sym arity policy ! "Invalid flag" found))
(all [key sym arity policy]
     (lookup-fn-ref-policy-k :yes key sym arity policy) <-
     (fn-ref-policy key policy))
(all [key sym arity policy]
     (lookup-fn-ref-policy-k :no key sym arity policy) <-
     (exist [s]
            (symbol-name sym s)
            (builtin-fn-ref-policy s arity policy)))

(all [policy fn-key] (maybe-register-fn-ref-policy policy fn-key) =>)
(all [fn-key]
     (maybe-register-fn-ref-policy :arg0 fn-key) =>
     (fact (fn-ref-policy fn-key :arg0)))

```
Validate the Arg-0 rule on a function/method signature and compute its policy.
```clojure
(all [fname-node ptypes ret policy]
     (check-ref-return-sig fname-node ptypes ret policy) <-
     (exist [ret-st]
            (type-ref-status ret ret-st)
            (check-ref-return-sig-st ret-st fname-node ptypes ret policy)))

(all [st fname-node ptypes ret policy]
     (check-ref-return-sig-st st fname-node ptypes ret policy ! "Invalid ref status" st))
(all [fname-node ptypes ret]
     (check-ref-return-sig-st :no-ref fname-node ptypes ret :union))
(all [fname-node ptypes ret]
     (check-ref-return-sig-st :poly-ref fname-node ptypes ret :union))
(all [fname-node ptypes ret]
     (check-ref-return-sig-st :concrete-ref fname-node ptypes ret :arg0) <-
     (require-ref-first-param ptypes fname-node ret))

(all [ptypes fname-node ret]
     (require-ref-first-param ptypes fname-node ret ! "Invalid param types" ptypes))
(all [p0 ps fname-node ret]
     (require-ref-first-param [p0 & ps] fname-node ret) <-
     (exist [p0-st]
            (type-ref-status p0 p0-st)
            (require-ref-p0-status p0-st fname-node p0 ret)))
(all [fname-node ret]
     (require-ref-first-param [] fname-node ret) <-
     (exist [fret]
            (fmt-type ret fret)
            (fail-ref-ret-no-params fname-node fret)))

(all [fname-node fret]
     (fail-ref-ret-no-params fname-node fret
                             ! "Function" fname-node "returns a reference type" fret
                             "and must take a reference as its first parameter"))

(all [p0-st fname-node p0 ret]
     (require-ref-p0-status p0-st fname-node p0 ret ! "Invalid ref status" p0-st))
(all [fname-node p0 ret] (require-ref-p0-status :concrete-ref fname-node p0 ret))
(all [fname-node p0 ret] (require-ref-p0-status :poly-ref fname-node p0 ret))
(all [fname-node p0 ret]
     (require-ref-p0-status :no-ref fname-node p0 ret) <-
     (exist [fp0 fret]
            (fmt-type p0 fp0)
            (fmt-type ret fret)
            (fail-ref-ret-nonref-p0 fname-node fret fp0)))

(all [fname-node fret fp0]
     (fail-ref-ret-nonref-p0 fname-node fret fp0
                             ! "Function" fname-node "returns a reference type" fret
                             ", so its first parameter must be a reference, found" fp0))

(all [t policy]
     (ret-type-policy t policy) <-
     (exist [st]
            (type-ref-status t st)
            (ret-status-to-policy st policy)))
(all [st policy] (ret-status-to-policy st policy ! "Invalid ref status" st))
(fact (ret-status-to-policy :concrete-ref :arg0))
(fact (ret-status-to-policy :poly-ref :union))
(fact (ret-status-to-policy :no-ref :union))

```
## Function Signatures and Built-in Functions
`(fn-sig fn-key param-types ret-type constraints)` stores a function,
constructor, or method signature. Each call instantiates its `all`-quantified
type variables with fresh logic variables.

```clojure
(all [fn-key params ret cs]
     (fn-sig fn-key params ret cs ! "Undefined function" fn-key))
(on-conflict [fn-key _ps _r _cs] (fn-sig fn-key _ps _r _cs)
  ! "Conflicting declaration for function" fn-key ". Previous declaration:" ?prev)

(all [fn-key] (fn-defined fn-key !))
(on-conflict [fn-key] (fn-defined fn-key)
  ! "Conflicting definition for function" fn-key ". Previous definition:" ?prev)

(all [fn-key] (has-fn-sig fn-key :no))
(on-conflict [fn-key _f] (has-fn-sig fn-key _f)
  ! "Duplicate signature registration for" fn-key)

```
Built-in function lookup by `(string-name, arity)`.
```clojure
(all [s arity params ret cs]
     (builtin-fn-sig s arity params ret cs !))

```
Built-in constructors
```clojure
(fact (builtin-fn-sig "true" 0 [] [neutrino.builtin/bool] []))
(fact (builtin-fn-sig "false" 0 [] [neutrino.builtin/bool] []))
(fact (builtin-fn-sig "void" 0 [] [neutrino.builtin/void] []))
(all [t] (builtin-fn-sig "just" 1 [t] [neutrino.builtin/maybe t] []))
(all [t] (builtin-fn-sig "none" 0 [] [neutrino.builtin/maybe t] []))
(all [t] (builtin-fn-sig "ok" 1 [t] [neutrino.builtin/result t] []))
(all [t] (builtin-fn-sig "error" 1 [[neutrino.builtin/string]] [neutrino.builtin/result t] []))

```
Built-in primitives & library functions
```clojure
(fact (builtin-fn-sig "strlen" 1 [[neutrino.builtin/ref [neutrino.builtin/string]]] [neutrino.builtin/int64] []))
(fact (builtin-fn-sig "strcat" 2 [[neutrino.builtin/string] [neutrino.builtin/string]] [neutrino.builtin/string] []))
(fact (builtin-fn-sig "int64_eq" 2 [[neutrino.builtin/int64] [neutrino.builtin/int64]] [neutrino.builtin/bool] []))
(fact (builtin-fn-sig "float64_eq" 2 [[neutrino.builtin/float64] [neutrino.builtin/float64]] [neutrino.builtin/bool] []))
(fact (builtin-fn-sig "string_eq" 2 [[neutrino.builtin/ref [neutrino.builtin/string]] [neutrino.builtin/ref [neutrino.builtin/string]]] [neutrino.builtin/bool] []))
(fact (builtin-fn-sig "int64_plus" 2 [[neutrino.builtin/int64] [neutrino.builtin/int64]] [neutrino.builtin/int64] []))
(fact (builtin-fn-sig "float64_plus" 2 [[neutrino.builtin/float64] [neutrino.builtin/float64]] [neutrino.builtin/float64] []))
(fact (builtin-fn-sig "int64_minus" 2 [[neutrino.builtin/int64] [neutrino.builtin/int64]] [neutrino.builtin/int64] []))
(fact (builtin-fn-sig "float64_minus" 2 [[neutrino.builtin/float64] [neutrino.builtin/float64]] [neutrino.builtin/float64] []))
(fact (builtin-fn-sig "io_print" 2 [[neutrino.builtin/io] [neutrino.builtin/string]]
                      [neutrino.builtin/tuple [neutrino.builtin/io] [neutrino.builtin/result [neutrino.builtin/void]]] []))
(fact (builtin-fn-sig "io_write" 2 [[neutrino.builtin/io] [neutrino.builtin/string]]
                      [neutrino.builtin/tuple [neutrino.builtin/io] [neutrino.builtin/result [neutrino.builtin/void]]] []))
(fact (builtin-fn-sig "io_input" 1 [[neutrino.builtin/io]]
                      [neutrino.builtin/tuple [neutrino.builtin/io] [neutrino.builtin/result [neutrino.builtin/string]]] []))
(fact (builtin-fn-sig "int64_to_string" 1 [[neutrino.builtin/int64]] [neutrino.builtin/string] []))
(fact (builtin-fn-sig "float64_to_string" 1 [[neutrino.builtin/float64]] [neutrino.builtin/string] []))
(all [t]
     (builtin-fn-sig "eq_ref" 2 [[neutrino.builtin/ref t] [neutrino.builtin/ref t]]
                     [neutrino.builtin/bool] [[neutrino.cls/ref_eq t []]]))
(all [t1 t2 f]
     (builtin-fn-sig "let" 2 [t1 f] t2 [[neutrino.cls/fn-once f [t1 t2]]]))

```
Built-in linear array primitives
```clojure
(all [t f]
     (builtin-fn-sig "array" 2 [[neutrino.builtin/int64] f]
                     [neutrino.builtin/array t]
                     [[neutrino.cls/fn-many f [[neutrino.builtin/int64] t]]
                      [neutrino.cls/delete f []]
                      [neutrino.cls/owned t []]]))
(all [t]
     (builtin-fn-sig "array_fill" 2 [[neutrino.builtin/int64] t]
                     [neutrino.builtin/array t]
                     [[neutrino.cls/basic_type t []]]))
(all [t]
     (builtin-fn-sig "array_len" 1 [[neutrino.builtin/ref [neutrino.builtin/array t]]]
                     [neutrino.builtin/int64] []))
(all [t]
     (builtin-fn-sig "array_get" 2 [[neutrino.builtin/ref [neutrino.builtin/array t]] [neutrino.builtin/int64]]
                     [neutrino.builtin/ref t] []))
(all [t]
     (builtin-fn-sig "array_set" 3 [[neutrino.builtin/array t] [neutrino.builtin/int64] t]
                     [neutrino.builtin/array t]
                     [[neutrino.cls/delete t []]]))
(all [t]
     (builtin-fn-sig "array_swap" 3 [[neutrino.builtin/array t] [neutrino.builtin/int64] t]
                     [neutrino.builtin/tuple [neutrino.builtin/array t] t] []))
(all [t f]
     (builtin-fn-sig "array_update" 3 [[neutrino.builtin/array t] [neutrino.builtin/int64] f]
                     [neutrino.builtin/array t]
                     [[neutrino.cls/fn-once f [t t]]]))

```
Lookup function signature: user-defined (or imported) first, then built-in.
```clojure
(all [sym arity params ret cs]
     (lookup-fn-sig sym arity params ret cs) <-
     (exist [key found]
            (make-fn-key sym arity key)
            (has-fn-sig key found)
            (lookup-fn-sig-dispatch found key sym arity params ret cs)))

(all [found key sym arity params ret cs]
     (lookup-fn-sig-dispatch found key sym arity params ret cs ! "Invalid flag" found))
(all [key sym arity params ret cs]
     (lookup-fn-sig-dispatch :yes key sym arity params ret cs) <-
     (fn-sig key params ret cs))
(all [key sym arity params ret cs]
     (lookup-fn-sig-dispatch :no key sym arity params ret cs) <-
     (exist [s expected-arity]
            (symbol-name sym s)
            (builtin-fn-sig s expected-arity params ret cs
                            ! "Undefined function" sym "with arity" arity)
            (= arity expected-arity
               ! "Function" sym "expects" expected-arity "argument(s), got" arity)))

```
Export helper for `fn-sig` (works cleanly across arity-overloaded functions).
```clojure
(all [fname' fname arity
      key' key]
     (export-fn-sig fname' fname arity) =>
     (assert!
      (exist []
             (make-fn-key fname' arity key')
             (make-fn-key fname arity key)))
     (fact (has-fn-sig key' :yes))
     (fact (fn-defined key'))
     (all [ps ret cs]
          (fn-sig key' ps ret cs) <-
          (fn-sig key ps ret cs))
     (all [v]
          (d0-meta key' v) <-
          (d0-meta key v))
     (all [p]
          (fn-ref-policy key' p) <-
          (fn-ref-policy key p)))

```
## Top-Level `struct` and `union` Definitions

Validate `type_params` list: every element must be a distinct `[:type_var sym]`.
```clojure
(all [raw-params name tparams]
     (validate-type-params raw-params name tparams) <-
     (frame (validate-tparams-loop raw-params name tparams)))

(all [ps name out] (validate-tparams-loop ps name out ! "Invalid type params" ps))
(all [p ps name out]
     (validate-tparams-loop [p & ps] name out) <-
     (validate-one-tparam p ps name out))
(all [name] (validate-tparams-loop [] name []))

(all [p ps name out]
     (validate-one-tparam p ps name out
                          ! "Expected type variable in parameters of" name ", found" p))
(all [sym ps name rest]
     (validate-one-tparam [:type_var sym] ps name [sym & rest]) <-
     (type-var-ref ?)
     (given (fact (seen-tparam sym))
            (validate-tparams-loop ps name rest)))

```
Bind `tparams` into `tvar-map` (mapping each to its `neutrino.gen/<name>` template).
Uses a per-symbol helper rule so `y0`'s `find-definition` records `tp` as `:def`.
```clojure
(all [tp gtp]
     (bind-one-tvar-template tp gtp) =>
     (fact (tvar-map tp gtp)))
(all [tps] (bind-tvar-templates tps) =>)
(all [tp tps
      gtp]
     (bind-tvar-templates [tp & tps]) =>
     (assert! (tvar-template-sym tp gtp))
     (bind-one-tvar-template tp gtp)
     (bind-tvar-templates tps))

```
Resolve struct/union field types under `tparams` (rejecting any unintroduced type var).
```clojure
(all [raw-fields tparams type-name fields]
     (resolve-def-fields raw-fields tparams type-name fields) <-
     (frame
      (given (bind-tvar-templates tparams)
             (resolve-types raw-fields fields ! "in definition of" type-name))))

```
Extract optional `[:type_params ...]` and remaining fields from `[:struct_def ...]`.
```clojure
(all [rest name raw-tparams ctor-ident raw-fields]
     (parse-struct-rest rest name raw-tparams ctor-ident raw-fields
                        ! "Invalid struct definition for" name))
(all [first more name raw-tparams ctor-ident raw-fields]
     (parse-struct-rest [first & more] name raw-tparams ctor-ident raw-fields) <-
     (parse-struct-first first more name raw-tparams ctor-ident raw-fields))

(all [first more name raw-tparams ctor-ident raw-fields]
     (parse-struct-first first more name [] first raw-fields) <-
     (parse-struct-opt-fields more raw-fields))
(all [ps more name raw-tparams ctor-ident raw-fields]
     (parse-struct-first [:type_params & ps] more name ps ctor-ident raw-fields) <-
     (parse-struct-after-tparams more ctor-ident raw-fields))

(all [more ctor fs] (parse-struct-after-tparams more ctor fs ! "Invalid struct constructor" more))
(all [ctor rest-fs fs]
     (parse-struct-after-tparams [ctor & rest-fs] ctor fs) <-
     (parse-struct-opt-fields rest-fs fs))

(all [more fs] (parse-struct-opt-fields more fs ! "Invalid struct fields" more))
(all [fs] (parse-struct-opt-fields [[:type_list & fs]] fs))
(fact (parse-struct-opt-fields [] []))

(all [name-ident rest name arity sinfo]
     (analyze-struct-def name-ident rest name arity sinfo) <-
     (exist [raw-tparams ctor-ident ctor-sym raw-fields tparams gtparams]
            (= name-ident [:ident name])
            (parse-struct-rest rest name raw-tparams ctor-ident raw-fields)
            (= ctor-ident [:ident ctor-sym])
            (validate-type-params raw-tparams name tparams)
            (tvar-template-syms tparams gtparams)
            (length tparams arity)
            (type-ref name-ident arity)
            (finish-struct-def name arity ctor-sym tparams gtparams raw-fields sinfo)))

(all [name arity ctor-sym tparams gtparams raw-fields sinfo]
     (finish-struct-def name arity ctor-sym tparams gtparams raw-fields sinfo) <-
     (exist [field-arity fields ctor-key result-t del-res ref-res]
            (length raw-fields field-arity)
            (make-fn-key ctor-sym field-arity ctor-key)
            (frame
             (given (fact (type-ctor name name arity))
                    (resolve-def-fields raw-fields tparams name fields)))
            (= result-t [name & gtparams])
            (analyze-recursive-deletable name gtparams fields del-res)
            (analyze-recursive-ref name gtparams fields ref-res)
            (= sinfo [name arity ctor-sym gtparams field-arity fields ctor-key result-t del-res ref-res])))

(all [name arity]
     (register-type-ctor name arity) =>
     (fact (type-ctor name name arity))
     (export #{:global} [name' name]
             (fact (type-ctor name' name arity))))

(all [sinfo k]
     (register-struct-ctor sinfo) =>
     (assert! (inspect sinfo k))
     (register-struct-ctor-k k sinfo))
(all [k sinfo] (register-struct-ctor-k k sinfo) =>)
(all [name arity ctor-sym gtparams field-arity fields ctor-key result-t del-res ref-res]
     (register-struct-ctor-k :vector [name arity ctor-sym gtparams field-arity fields ctor-key result-t del-res ref-res]) =>
     (register-type-ctor name arity)
     (fact (has-user-struct-ctor ctor-key :yes))
     (fact (struct-ctor ctor-key name gtparams fields))
     (fact (d0-meta name [:struct gtparams fields]))
     (fact (has-fn-sig ctor-key :yes))
     (fact (fn-defined ctor-key))
     (register-sym-def-site ctor-sym)
     (with-meta [$vars gtparams $key ctor-key $fields fields $ret result-t]
       (all $vars (fn-sig $key $fields $ret [])))
     (maybe-register-struct-ctor0 field-arity ctor-sym)
     (emit-auto-delete del-res name gtparams)
     (emit-type-ref-info ref-res name)
     (export #{:global} [ctor' ctor-sym]
             (export-struct-ctor ctor' ctor-sym field-arity name gtparams fields)))

(all [name-ident rest name arity sinfo]
     [:struct_def name-ident & rest] =>
     (assert! (analyze-struct-def name-ident rest name arity sinfo))
     (register-struct-ctor sinfo))

(all [arity sym] (maybe-register-struct-ctor0 arity sym) =>)
(all [sym]
     (maybe-register-struct-ctor0 0 sym) =>
     (fact (is-ctor0 sym [:struct sym])))

(all [ctor' ctor-sym arity canon gtparams fields
      key']
     (export-struct-ctor ctor' ctor-sym arity canon gtparams fields) =>
     (assert! (make-fn-key ctor' arity key'))
     (fact (has-user-struct-ctor key' :yes))
     (fact (struct-ctor key' canon gtparams fields))
     (export-fn-sig ctor' ctor-sym arity)
     (maybe-register-struct-ctor0 arity ctor'))

```
### Union Definitions
```clojure
(all [rest name raw-tparams raw-opts]
     (parse-union-rest rest name raw-tparams raw-opts ! "Invalid union definition for" name))
(all [first more name raw-tparams raw-opts]
     (parse-union-rest [first & more] name raw-tparams raw-opts) <-
     (parse-union-first first more name raw-tparams raw-opts))

(all [first more name]
     (parse-union-first first more name [] [first & more]))
(all [ps more name]
     (parse-union-first [:type_params & ps] more name ps more))

```
Resolve all union options, returning `opts = [[opt-key opt-sym arity fields] ...]`
and `all-fields` (flat vector of all field types for deletability) and `all-zero` (`:yes`/`:no`).
```clojure
(all [raw-opts tparams name opts all-fields all-zero]
     (resolve-union-opts raw-opts tparams name opts all-fields all-zero
                         ! "Invalid union options" raw-opts))
(all [opt raw-opts tparams name entry rest-opts all-fields all-zero]
     (resolve-union-opts [opt & raw-opts] tparams name [entry & rest-opts] all-fields all-zero) <-
     (exist [fs this-zero rest-fields rest-zero]
            (resolve-one-union-opt opt tparams name entry fs this-zero)
            (resolve-union-opts raw-opts tparams name rest-opts rest-fields rest-zero)
            (vec-concat fs rest-fields all-fields)
            (and-flag this-zero rest-zero all-zero)))
(all [tparams name] (resolve-union-opts [] tparams name [] [] :yes))

(all [opt tparams name entry fs this-zero]
     (resolve-one-union-opt opt tparams name entry fs this-zero) <-
     (exist [opt-sym raw-fs arity key]
            (parse-union-opt opt opt-sym raw-fs)
            (length raw-fs arity)
            (make-fn-key opt-sym arity key)
            (resolve-def-fields raw-fs tparams name fs)
            (= entry [key opt-sym arity fs])
            (is-zero-arity arity this-zero)))

(all [opt sym fs] (parse-union-opt opt sym fs ! "Invalid union option" opt))
(all [sym] (parse-union-opt [:union_option [:ident sym]] sym []))
(all [sym fs] (parse-union-opt [:union_option [:ident sym] [:type_list & fs]] sym fs))

(all [n] (is-zero-arity n :no))
(fact (is-zero-arity 0 :yes))

(all [a b res] (and-flag a b res ! "Invalid flags" a b))
(all [b] (and-flag :no b :no))
(all [b] (and-flag :yes b b))

```
Register each union option as a constructor, `union-opt`, `fn-sig`, and export.
```clojure
(all [opts canon gtparams idx] (register-union-opts opts canon gtparams idx) =>)
(all [opt opts canon gtparams idx]
     (register-union-opts [opt & opts] canon gtparams idx) =>
     (register-one-union-opt opt canon gtparams idx)
     (register-union-opts opts canon gtparams [:s & idx]))

(all [opt canon gtparams idx] (register-one-union-opt opt canon gtparams idx) =>)
(all [key opt-sym arity fields canon gtparams idx result-t idx-num]
     (register-one-union-opt [key opt-sym arity fields] canon gtparams idx) =>
     (assert! (compute-union-opt-meta canon gtparams idx result-t idx-num))
     (fact (has-user-union-opt key :yes))
     (fact (union-opt key canon gtparams fields idx-num))
     (fact (has-fn-sig key :yes))
     (fact (fn-defined key))
     (register-sym-def-site opt-sym)
     (register-union-opt-sig key gtparams fields result-t)
     (register-union-opt-export opt-sym arity canon gtparams fields idx-num))

(all [canon gtparams idx result-t idx-num]
     (compute-union-opt-meta canon gtparams idx [canon & gtparams] idx-num) <-
     (length idx idx-num))

(all [key gtparams fields result-t]
     (register-union-opt-sig key gtparams fields result-t) =>
     (with-meta [$vars gtparams $key key $fields fields $ret result-t]
       (all $vars (fn-sig $key $fields $ret []))))

(all [opt-sym arity canon gtparams fields idx-num]
     (register-union-opt-export opt-sym arity canon gtparams fields idx-num) =>
     (maybe-register-union-ctor0 arity opt-sym)
     (export #{:global} [opt' opt-sym]
             (export-union-opt opt' opt-sym arity canon gtparams fields idx-num)))

(all [arity sym] (maybe-register-union-ctor0 arity sym) =>)
(all [sym]
     (maybe-register-union-ctor0 0 sym) =>
     (fact (is-ctor0 sym [:union sym])))

(all [opt' opt-sym arity canon gtparams fields idx-num
      key']
     (export-union-opt opt' opt-sym arity canon gtparams fields idx-num) =>
     (assert! (make-fn-key opt' arity key'))
     (fact (has-user-union-opt key' :yes))
     (fact (union-opt key' canon gtparams fields idx-num))
     (export-fn-sig opt' opt-sym arity)
     (maybe-register-union-ctor0 arity opt'))

```
Auto-derive `basic_type` for enum-like unions (all options have 0 fields).
```clojure
(all [all-zero canon gtparams] (emit-auto-basic all-zero canon gtparams) =>)
(all [canon gtparams
      head]
     (emit-auto-basic :yes canon gtparams) =>
     (assert! (= head [canon & gtparams]))
     (with-meta [$vars gtparams $head head]
       (all $vars
            (basic-type-kind $head :yes))))

(all [name-ident rest uinfo]
     (analyze-union-def name-ident rest uinfo) <-
     (exist [name raw-tparams raw-opts tparams gtparams arity opts all-fields all-zero del-res ref-res]
            (= name-ident [:ident name])
            (parse-union-rest rest name raw-tparams raw-opts)
            (validate-type-params raw-tparams name tparams)
            (tvar-template-syms tparams gtparams)
            (length tparams arity)
            (type-ref name-ident arity)
            (resolve-union-body name arity raw-opts tparams gtparams opts all-fields all-zero del-res ref-res)
            (= uinfo [name gtparams arity opts all-zero del-res ref-res])))

(all [name arity raw-opts tparams gtparams opts all-fields all-zero del-res ref-res]
     (resolve-union-body name arity raw-opts tparams gtparams opts all-fields all-zero del-res ref-res) <-
     (frame
      (given (fact (type-ctor name name arity))
             (resolve-union-opts raw-opts tparams name opts all-fields all-zero)))
     (analyze-recursive-deletable name gtparams all-fields del-res)
     (analyze-recursive-ref name gtparams all-fields ref-res))

(all [uinfo k]
     (register-union-def uinfo) =>
     (assert! (inspect uinfo k))
     (register-union-def-k k uinfo))
(all [k uinfo] (register-union-def-k k uinfo) =>)
(all [name gtparams arity opts all-zero del-res ref-res]
     (register-union-def-k :vector [name gtparams arity opts all-zero del-res ref-res]) =>
     (register-type-ctor name arity)
     (fact (union-def name gtparams opts))
     (register-union-opts opts name gtparams [])
     (emit-auto-basic all-zero name gtparams)
     (emit-auto-delete del-res name gtparams)
     (emit-type-ref-info ref-res name))

(all [name-ident rest uinfo]
     [:union_def name-ident & rest] =>
     (assert! (analyze-union-def name-ident rest uinfo))
     (register-union-def uinfo))

```
## Type Class Definitions (`class_def`)

Parse optional `where_clause` and trailing items (`method_decl*` or `method_def*`).
```clojure
(all [rest where-cs items] (split-where-and-items rest where-cs items ! "Invalid body" rest))
(all [first more where-cs items]
     (split-where-and-items [first & more] where-cs items) <-
     (split-where-first first more where-cs items))
(fact (split-where-and-items [] [] []))

(all [first more] (split-where-first first more [] [first & more]))
(all [cs more] (split-where-first [:where_clause & cs] more cs more))

```
Parse `method_decl` / `fn_decl` rest: optional `type_list`, required `ret-type`, optional `where_clause`.
```clojure
(all [rest param-nodes ret-node where-cs]
     (parse-decl-rest rest param-nodes ret-node where-cs ! "Invalid function declaration" rest))
(all [first more param-nodes ret-node where-cs]
     (parse-decl-rest [first & more] param-nodes ret-node where-cs) <-
     (parse-decl-first first more param-nodes ret-node where-cs))

(all [ret more where-cs]
     (parse-decl-first ret more [] ret where-cs) <-
     (parse-opt-where more where-cs))
(all [ps more ret-node where-cs]
     (parse-decl-first [:type_list & ps] more ps ret-node where-cs) <-
     (parse-decl-after-params more ret-node where-cs))

(all [more ret where-cs] (parse-decl-after-params more ret where-cs ! "Invalid function declaration" more))
(all [ret rest-w where-cs]
     (parse-decl-after-params [ret & rest-w] ret where-cs) <-
     (parse-opt-where rest-w where-cs))

(all [more where-cs] (parse-opt-where more where-cs ! "Invalid where clause" more))
(all [cs] (parse-opt-where [[:where_clause & cs]] cs))
(fact (parse-opt-where [] []))

```
Parse `method_def` / `fn_def` rest: optional `pat_list` and required `body`.
```clojure
(all [rest pat-nodes body]
     (parse-def-rest rest pat-nodes body ! "Invalid function definition" rest))
(all [first more pat-nodes body]
     (parse-def-rest [first & more] pat-nodes body) <-
     (parse-def-first first more pat-nodes body))

(all [body] (parse-def-first body [] [] body))
(all [ps body] (parse-def-first [:pat_list & ps] [body] ps body))

```
Validate class head: must be `[:named_class [:ident cname] ...]` with distinct type-var params.
```clojure
(all [head cname-node cname raw-cparams]
     (parse-class-head head cname-node cname raw-cparams
                       ! "Cannot redefine built-in callable type class" head))
(all [sym] (parse-class-head [:named_class [:ident sym]] [:ident sym] sym []))
(all [sym args] (parse-class-head [:named_class [:ident sym] [:type_list & args]] [:ident sym] sym args))

```
Compute `:in` / `:out` mode for each class param `cp`:
`:in` if `cp` appears in ANY method's parameter types; `:out` otherwise.
```clojure
(all [cparams mdecls modes] (compute-class-param-modes cparams mdecls modes ! "Invalid cparams" cparams))
(all [cp cps mdecls m rest]
     (compute-class-param-modes [cp & cps] mdecls [m & rest]) <-
     (param-in-any-method-args mdecls cp m)
     (compute-class-param-modes cps mdecls rest))
(all [mdecls] (compute-class-param-modes [] mdecls []))

(all [mdecls cp mode] (param-in-any-method-args mdecls cp mode ! "Invalid method decls" mdecls))
(all [mname mrest mdecls cp mode]
     (param-in-any-method-args [[:method_decl mname & mrest] & mdecls] cp mode) <-
     (exist [pnodes _ret _wcs pvars found]
            (parse-decl-rest mrest pnodes _ret _wcs)
            (frame (collect-tvars-list pnodes [] pvars))
            (sym-in-vec pvars cp found)
            (param-mode-or found cp mdecls mode)))
(all [cp] (param-in-any-method-args [] cp :out))

(all [found cp mdecls mode] (param-mode-or found cp mdecls mode ! "Invalid flag" found))
(all [cp mdecls] (param-mode-or :yes cp mdecls :in))
(all [cp mdecls mode]
     (param-mode-or :no cp mdecls mode) <-
     (param-in-any-method-args mdecls cp mode))

```
Validate all method declarations in a class, producing canonical method
templates `[[mname mnode arity ptypes ret mcs all-mvars extra-mvars] ...]`.
```clojure
(all [mdecls cls-ctx out]
     (validate-class-methods mdecls cls-ctx out ! "Invalid class methods" mdecls))
(all [mdecl mdecls cls-ctx entry rest]
     (validate-class-methods [mdecl & mdecls] cls-ctx [entry & rest]) <-
     (validate-one-class-method mdecl cls-ctx entry)
     (validate-class-methods mdecls cls-ctx rest))
(all [cls-ctx] (validate-class-methods [] cls-ctx []))

(all [mdecl cls-ctx entry] (validate-one-class-method mdecl cls-ctx entry ! "Invalid class method" mdecl))
(all [mname-node mrest self-var cparams class-where entry]
     (validate-one-class-method [:method_decl mname-node & mrest] [self-var cparams class-where] entry) <-
     (exist [mname pnodes ret-node mwhere arity]
            (fn-name-sym mname-node mname)
            (parse-decl-rest mrest pnodes ret-node mwhere)
            (length pnodes arity)
            (check-class-method-flow pnodes ret-node mwhere self-var cparams class-where)
            (resolve-class-method-sig [mname mname-node arity] [:mdecl pnodes ret-node mwhere]
                                      [self-var cparams class-where] entry)))

(all [pnodes ret-node mwhere self-var cparams class-where]
     (check-class-method-flow pnodes ret-node mwhere self-var cparams class-where) <-
     (frame
      (exist [pvars-raw]
             (frame (collect-tvars-list pnodes [] pvars-raw))
             (given (mark-known-tvars pvars-raw)
                    (check-all-known-tvars [self-var])
                    (given (mark-known-tvars cparams)
                           (check-type-flow-constraints class-where [])
                           (check-type-flow-constraints mwhere [ret-node]))))))

(all [mhdr mdecl cctx entry]
     (resolve-class-method-sig mhdr mdecl cctx entry ! "Invalid method decl" mhdr))
(all [mname mname-node arity mdecl cctx entry]
     (resolve-class-method-sig [mname mname-node arity] mdecl cctx entry) <-
     (exist [ptypes ret mcs all-vars extra-vars ref-policy]
            (resolve-class-method-body mdecl cctx ptypes ret mcs all-vars extra-vars)
            (check-ref-return-sig mname-node ptypes ret ref-policy)
            (= entry [mname mname-node arity ptypes ret mcs all-vars extra-vars])))

(all [mdecl cctx ptypes ret mcs all-vars extra-vars]
     (resolve-class-method-body mdecl cctx ptypes ret mcs all-vars extra-vars ! "Invalid method body" mdecl))
(all [pnodes ret-node mwhere self-var cparams class-where ptypes ret mcs all-vars extra-vars]
     (resolve-class-method-body [:mdecl pnodes ret-node mwhere] [self-var cparams class-where]
                                ptypes ret mcs all-vars extra-vars) <-
     (exist [all-ast-vars]
            (collect-class-method-tvars self-var cparams pnodes ret-node class-where mwhere all-ast-vars)
            (tvar-template-syms all-ast-vars all-vars)
            (compute-extra-mvars all-ast-vars self-var cparams extra-vars)
            (resolve-method-types-in-scope all-ast-vars pnodes ret-node mwhere ptypes ret mcs)))

(all [all-ast-vars pnodes ret-node mwhere ptypes ret mcs]
     (resolve-method-types-in-scope all-ast-vars pnodes ret-node mwhere ptypes ret mcs) <-
     (frame
      (given (bind-tvar-templates all-ast-vars)
             (resolve-types pnodes ptypes)
             (resolve-type ret-node ret)
             (resolve-constraints mwhere mcs))))

(all [self-var cparams pnodes ret-node class-where mwhere out]
     (collect-class-method-tvars self-var cparams pnodes ret-node class-where mwhere out) <-
     (exist [v1 v2 v3 v4]
            (collect-tvars-list [[:type_var self-var]] [] v1)
            (collect-tvars-in-tparams cparams v1 v2)
            (collect-tvars-list [ret-node & pnodes] v2 v3)
            (collect-tvars-in-constraints class-where v3 v4)
            (collect-tvars-in-constraints mwhere v4 out)))

(all [all-ast-vars self-var cparams extra-vars]
     (compute-extra-mvars all-ast-vars self-var cparams extra-vars) <-
     (exist [raw]
            (diff-sym-vecs all-ast-vars [self-var & cparams] raw)
            (tvar-template-syms raw extra-vars)))

(all [cps acc out] (collect-tvars-in-tparams cps acc out ! "Invalid tparams" cps))
(all [cp cps acc out]
     (collect-tvars-in-tparams [cp & cps] acc out) <-
     (exist [mid]
            (collect-tvars-list [[:type_var cp]] acc mid)
            (collect-tvars-in-tparams cps mid out)))
(all [acc] (collect-tvars-in-tparams [] acc acc))

(all [xs excl out] (diff-sym-vecs xs excl out ! "Invalid vec" xs))
(all [x xs excl out]
     (diff-sym-vecs [x & xs] excl out) <-
     (exist [in]
            (sym-in-vec excl x in)
            (diff-sym-cont in x xs excl out)))
(all [excl] (diff-sym-vecs [] excl []))

(all [in x xs excl out] (diff-sym-cont in x xs excl out ! "Invalid flag" in))
(all [x xs excl out]
     (diff-sym-cont :yes x xs excl out) <-
     (diff-sym-vecs xs excl out))
(all [x xs excl rest]
     (diff-sym-cont :no x xs excl [x & rest]) <-
     (diff-sym-vecs xs excl rest))

```
Extract stored method signatures `[mname arity ptypes ret mcs extra-vars]` for `class-info`.
```clojure
(all [ms out] (strip-method-nodes ms out ! "Invalid methods" ms))
(all [mname _mnode arity ptypes ret mcs _all extra ms rest]
     (strip-method-nodes [[mname _mnode arity ptypes ret mcs _all extra] & ms]
                         [[mname arity ptypes ret mcs extra] & rest]) <-
     (strip-method-nodes ms rest))
(fact (strip-method-nodes [] []))

```
Register each method of a class as a polymorphic `fn-sig` (and export if ident).
```clojure
(all [methods head-cs] (register-class-methods methods head-cs) =>)
(all [m ms head-cs]
     (register-class-methods [m & ms] head-cs) =>
     (register-one-class-method m head-cs)
     (register-class-methods ms head-cs))

(all [m head-cs] (register-one-class-method m head-cs) =>)
(all [mname mnode arity ptypes ret mcs all-vars extra head-cs mkey full-cs is-id ref-policy]
     (register-one-class-method [mname mnode arity ptypes ret mcs all-vars extra] head-cs) =>
     (assert!
      (exist []
             (make-fn-key mname arity mkey)
             (vec-concat head-cs mcs full-cs)
             (is-ident-fn-name mnode is-id)
             (ret-type-policy ret ref-policy)))
     (fact (has-fn-sig mkey :yes))
     (fact (fn-defined mkey))
     (maybe-register-fn-ref-policy ref-policy mkey)
     (maybe-register-sym-def-site is-id mname)
     (with-meta [$vars all-vars $key mkey $ptypes ptypes $ret ret $cs full-cs]
       (all $vars (fn-sig $key $ptypes $ret $cs)))
     (register-d0-class-method head-cs mkey mname arity ptypes ret extra)
     (maybe-export-method is-id mname arity))

(all [is-id mname arity] (maybe-export-method is-id mname arity) =>)
(all [mname arity]
     (maybe-export-method :yes mname arity) =>
     (export #{:global} [m' mname]
             (export-fn-sig m' mname arity)))

(all [self-node class-head rest cname-node cname cinfo]
     (analyze-class-def self-node class-head rest cname-node cname cinfo) <-
     (exist [self-var cparams class-where raw-mdecls]
            (parse-class-header self-node class-head rest self-var cname-node cname cparams class-where raw-mdecls)
            (finish-class-def self-var cname cparams class-where raw-mdecls cinfo)))

(all [self-node class-head rest self-var cname-node cname cparams class-where raw-mdecls]
     (parse-class-header self-node class-head rest self-var cname-node cname cparams class-where raw-mdecls) <-
     (exist [raw-cparams arity]
            (parse-class-head class-head cname-node cname raw-cparams)
            (= self-node [:type_var self-var]
               ! "Expected instance type to be a free type variable in declaration of class"
               cname ", found" self-node)
            (type-var-ref self-node)
            (validate-type-params raw-cparams cname cparams)
            (length cparams arity)
            (class-ref-decor cname-node arity)
            (frame
             (given (fact (seen-tparam self-var))
                    (check-disjoint-tparams cparams cname)))
            (split-where-and-items rest class-where raw-mdecls)))

(all [self-var cname cparams class-where raw-mdecls cinfo]
     (finish-class-def self-var cname cparams class-where raw-mdecls cinfo) <-
     (exist [cpred gself gcparams modes super-cs]
            (build-class-meta self-var cname cparams class-where raw-mdecls
                              cpred gself gcparams modes super-cs)
            (finish-class-methods self-var cparams class-where raw-mdecls
                                  [cpred modes gself gcparams super-cs] cinfo)))

(all [self-var cname cparams class-where raw-mdecls cpred gself gcparams modes super-cs]
     (build-class-meta self-var cname cparams class-where raw-mdecls
                       cpred gself gcparams modes super-cs) <-
     (symbolize "neutrino.cls" [cname] cpred)
     (tvar-template-sym self-var gself)
     (tvar-template-syms cparams gcparams)
     (compute-class-param-modes cparams raw-mdecls modes)
     (frame
      (given (bind-tvar-templates [self-var & cparams])
             (resolve-constraints class-where super-cs))))

(all [self-var cparams class-where raw-mdecls hdr cinfo]
     (finish-class-methods self-var cparams class-where raw-mdecls hdr cinfo) <-
     (exist [full-methods stored-methods]
            (validate-class-methods raw-mdecls [self-var cparams class-where] full-methods)
            (strip-method-nodes full-methods stored-methods)
            (pack-class-info hdr full-methods stored-methods cinfo)))

(all [hdr fm sm cinfo] (pack-class-info hdr fm sm cinfo ! "Invalid class hdr" hdr))
(all [cpred modes gself gcparams super-cs fm sm]
     (pack-class-info [cpred modes gself gcparams super-cs] fm sm
                      [cpred modes gself gcparams super-cs fm sm]))

(all [cname cname-node cinfo k]
     (register-class-def cname cname-node cinfo) =>
     (assert! (inspect cinfo k))
     (register-class-def-k k cname cname-node cinfo))
(all [k cname cname-node cinfo] (register-class-def-k k cname cname-node cinfo) =>)
(all [cname cname-node cpred modes gself gcparams super-cs full-methods stored-methods]
     (register-class-def-k :vector cname cname-node [cpred modes gself gcparams super-cs full-methods stored-methods]) =>
     (fact (class-info cname cpred modes gself gcparams stored-methods :yes))
     (fact (class-super-cs cpred gself gcparams super-cs))
     (with-meta [$cpred cpred $cname cname]
       (all [t aux]
            ($cpred t aux) <-
            (exist [ts]
                   (fmt-type t ts)
                   (= :no :yes ! "Type" ts "is not an instance of class" $cname))))
     (with-meta [$cpred cpred $cname cname]
       (on-conflict [t _aux] ($cpred t _aux)
         ! "Conflicting instance for type" t "of class" $cname ". Previous instance:" ?prev))
     (register-class-methods full-methods [[cpred gself gcparams] & super-cs])
     (export #{:global} [cname' cname]
             (fact (class-info cname' cpred modes gself gcparams stored-methods :yes))))

```
Top-level `class_def` translation rule.
```clojure
(all [self-node class-head rest cname-node cname cinfo]
     [:class_def self-node class-head & rest] =>
     (assert! (analyze-class-def self-node class-head rest cname-node cname cinfo))
     (register-class-def cname cname-node cinfo))

(all [cps cname] (check-disjoint-tparams cps cname ! "Invalid cparams" cps))
(all [cp cps cname]
     (check-disjoint-tparams [cp & cps] cname) <-
     (given (fact (seen-tparam cp))
            (check-disjoint-tparams cps cname)))
(all [cname] (check-disjoint-tparams [] cname))

```
## Fully-Parametric Instance Definitions (`instance_def`)
Every `instance H : C(aux...) where ...` MUST have a **fully-parametric**
head `H`:
- A concrete 0-arity type constructor (`int64`, `print`, `mock_world`, ...)
- A type constructor applied to **distinct type variables** (`list(T)`, `map(S, F)`)
- A reference to a type variable (`&T`)
- A tuple of **distinct type variables** (`(A, B)`)
Non-parametric heads (`list(int64)`, `pair(T, T)`, `&string`, bare `T`) are
rejected with clear diagnostics.

```clojure
(all [head-node head-vars canon-head]
     (validate-parametric-head head-node head-vars canon-head
                               ! "Invalid instance head" head-node))

(all [inner head-vars canon-head]
     (validate-parametric-head [:paren_type inner] head-vars canon-head) <-
     (validate-parametric-head inner head-vars canon-head))

(all [sym head-vars canon-head]
     (validate-parametric-head [:type_var sym] head-vars canon-head
                               ! "Instance head cannot be a bare type variable" sym))

(all [ident-node sym canon arity head-t]
     (validate-parametric-head [:type_name ident-node] [] head-t) <-
     (= ident-node [:ident sym])
     (type-ctor sym canon arity)
     (= arity 0 ! "Type" ident-node "expects" arity "type arguments, got 0")
     (zero-type-vec canon head-t)
     (type-ref ident-node 0))

(all [ident-node sym raw-args head-vars canon arity actual gvars]
     (validate-parametric-head [:type_app ident-node [:type_list & raw-args]]
                               head-vars [canon & gvars]) <-
     (= ident-node [:ident sym])
     (type-ctor sym canon arity)
     (length raw-args actual)
     (= actual arity ! "Type" ident-node "expects" arity "type arguments, got" actual)
     (type-ref ident-node arity)
     (frame (validate-distinct-head-tvars raw-args ? head-vars))
     (tvar-template-syms head-vars gvars))

(all [inner head-vars canon-head]
     (validate-parametric-head [:ref_type inner] head-vars canon-head) <-
     (validate-ref-head-inner inner ? head-vars canon-head))

(all [inner head-node head-vars canon-head]
     (validate-ref-head-inner inner head-node head-vars canon-head
                              ! "Instance head" head-node
                              "must be fully parametric: reference target" inner
                              "must be a type variable"))
(all [sym head-node gsym]
     (validate-ref-head-inner [:type_var sym] head-node [sym] [neutrino.builtin/ref gsym]) <-
     (type-var-ref ?)
     (tvar-template-sym sym gsym))

(all [elems head-vars gvars]
     (validate-parametric-head [:tuple_type & elems] head-vars [neutrino.builtin/tuple & gvars]) <-
     (frame (validate-distinct-head-tvars elems ? head-vars))
     (tvar-template-syms head-vars gvars))

(all [args head-node vars]
     (validate-distinct-head-tvars args head-node vars ! "Invalid type args" args))
(all [a as head-node vars]
     (validate-distinct-head-tvars [a & as] head-node vars) <-
     (validate-one-head-tvar a as head-node vars))
(all [head-node] (validate-distinct-head-tvars [] head-node []))

(all [a as head-node vars]
     (validate-one-head-tvar a as head-node vars
                             ! "Instance head" head-node
                             "must be fully parametric: type argument" a
                             "must be a type variable"))
(all [sym as head-node rest]
     (validate-one-head-tvar [:type_var sym] as head-node [sym & rest]) <-
     (type-var-ref ?)
     (given (fact (seen-tparam sym))
            (validate-distinct-head-tvars as head-node rest)))

```
Direct 1-hop checker for trailing parametric constraints in instance rules.
```clojure
(all [cs] (check-param-seq cs ! "Invalid parametric constraints" cs))
(all [cpred t aux cs]
     (check-param-seq [[cpred t aux] & cs]) <-
     (cpred t aux)
     (check-param-seq cs))
(fact (check-param-seq []))

```
Emit the instance rule on `$cpred`, dispatching 0 or 1 parametric premise
directly and using 1-hop `check-param-seq` for 2+ parametric premises,
followed by `check-nonparam-seq` for non-parametric constraints.
```clojure
(all [cpred inst-vars head aux cs
      param-cs nonparam-cs]
     (emit-instance-rule cpred inst-vars head aux cs) =>
     (assert! (partition-constraints cs param-cs nonparam-cs))
     (emit-instance-param param-cs nonparam-cs [cpred inst-vars head aux]))

(all [pcs nps ih] (emit-instance-param pcs nps ih) =>)
(all [nps ih]
     (emit-instance-param [] nps ih) =>
     (emit-instance-nonparam nps ih))
(all [p1 x1 y1 nps cpred inst-vars head aux]
     (emit-instance-param [[p1 x1 y1]] nps [cpred inst-vars head aux]) =>
     (emit-instance-param-one aux [cpred inst-vars head p1 x1 y1 nps]))
(all [g1 g2 rest nps cpred inst-vars head aux]
     (emit-instance-param [g1 g2 & rest] nps [cpred inst-vars head aux]) =>
     (emit-instance-param-many aux [cpred inst-vars head [g1 g2 & rest] nps]))

(all [aux info] (emit-instance-param-one aux info) =>)
(all [a as cpred inst-vars head p1 x1 y1 nps
      all-vars]
     (emit-instance-param-one [a & as] [cpred inst-vars head p1 x1 y1 nps]) =>
     (assert! (vec-concat inst-vars [neutrino.gen/req-aux] all-vars))
     (with-meta [$cpred cpred $vars all-vars $head head $aux [a & as] $nps nps
                 $p1 p1 $x1 x1 $y1 y1]
       (all $vars ($cpred $head neutrino.gen/req-aux) <-
            (unify-constraint-aux $cpred $head $aux neutrino.gen/req-aux)
            ($p1 $x1 $y1)
            (check-nonparam-seq $nps))))
(all [cpred inst-vars head p1 x1 y1 nps]
     (emit-instance-param-one [] [cpred inst-vars head p1 x1 y1 nps]) =>
     (with-meta [$cpred cpred $vars inst-vars $head head $nps nps
                 $p1 p1 $x1 x1 $y1 y1]
       (all $vars ($cpred $head []) <- ($p1 $x1 $y1) (check-nonparam-seq $nps))))

(all [aux info] (emit-instance-param-many aux info) =>)
(all [a as cpred inst-vars head pcs nps
      all-vars]
     (emit-instance-param-many [a & as] [cpred inst-vars head pcs nps]) =>
     (assert! (vec-concat inst-vars [neutrino.gen/req-aux] all-vars))
     (with-meta [$cpred cpred $vars all-vars $head head $aux [a & as]
                 $pcs pcs $nps nps]
       (all $vars ($cpred $head neutrino.gen/req-aux) <-
            (unify-constraint-aux $cpred $head $aux neutrino.gen/req-aux)
            (check-param-seq $pcs)
            (check-nonparam-seq $nps))))
(all [cpred inst-vars head pcs nps]
     (emit-instance-param-many [] [cpred inst-vars head pcs nps]) =>
     (with-meta [$cpred cpred $vars inst-vars $head head
                 $pcs pcs $nps nps]
       (all $vars ($cpred $head []) <-
            (check-param-seq $pcs) (check-nonparam-seq $nps))))

(all [nps ih] (emit-instance-nonparam nps ih) =>)
(all [cpred inst-vars head aux]
     (emit-instance-nonparam [] [cpred inst-vars head aux]) =>
     (emit-instance-nonparam-empty aux [cpred inst-vars head]))
(all [c cs cpred inst-vars head aux]
     (emit-instance-nonparam [c & cs] [cpred inst-vars head aux]) =>
     (emit-instance-nonparam-some aux [cpred inst-vars head [c & cs]]))

(all [aux info] (emit-instance-nonparam-empty aux info) =>)
(all [a as cpred inst-vars head
      all-vars]
     (emit-instance-nonparam-empty [a & as] [cpred inst-vars head]) =>
     (assert! (vec-concat inst-vars [neutrino.gen/req-aux] all-vars))
     (with-meta [$cpred cpred $vars all-vars $head head $aux [a & as]]
       (all $vars ($cpred $head neutrino.gen/req-aux) <-
            (unify-constraint-aux $cpred $head $aux neutrino.gen/req-aux))))
(all [cpred inst-vars head]
     (emit-instance-nonparam-empty [] [cpred inst-vars head]) =>
     (with-meta [$cpred cpred $vars inst-vars $head head]
       (all $vars ($cpred $head []))))

(all [aux info] (emit-instance-nonparam-some aux info) =>)
(all [a as cpred inst-vars head nps
      all-vars]
     (emit-instance-nonparam-some [a & as] [cpred inst-vars head nps]) =>
     (assert! (vec-concat inst-vars [neutrino.gen/req-aux] all-vars))
     (with-meta [$cpred cpred $vars all-vars $head head $aux [a & as] $nps nps]
       (all $vars ($cpred $head neutrino.gen/req-aux) <-
            (unify-constraint-aux $cpred $head $aux neutrino.gen/req-aux)
            (check-nonparam-seq $nps))))
(all [cpred inst-vars head nps]
     (emit-instance-nonparam-some [] [cpred inst-vars head nps]) =>
     (with-meta [$cpred cpred $vars inst-vars $head head $nps nps]
       (all $vars ($cpred $head []) <- (check-nonparam-seq $nps))))

```
Convert template symbols `neutrino.gen/<X>` into rigid symbols `neutrino.rigid/<X>`
for type-checking polymorphic function bodies and instance method bodies.
```clojure
(all [gvars rigids] (gen-to-rigid-syms gvars rigids ! "Expected vector of symbols, got" gvars))
(all [g gs r rs]
     (gen-to-rigid-syms [g & gs] [r & rs]) <-
     (rigid-sym g r)
     (gen-to-rigid-syms gs rs))
(fact (gen-to-rigid-syms [] []))

```
Convert method-local extra polymorphic type variables to `neutrino.mrigid/<X>`
so they never collide with the enclosing instance's `neutrino.rigid/<X>`.
```clojure
(all [gvars rigids] (gen-to-mrigid-syms gvars rigids ! "Expected vector of symbols, got" gvars))
(all [g gs r rs]
     (gen-to-mrigid-syms [g & gs] [r & rs]) <-
     (method-rigid-sym g r)
     (gen-to-mrigid-syms gs rs))
(fact (gen-to-mrigid-syms [] []))

```
Check that an instance's `method_def*` list matches the class's `method_decl*`
list in exact count, order, name, arity, types, constraints, and linearity.
```clojure
(all [mdefs decls head-node cref ictx]
     (check-instance-methods mdefs decls head-node cref ictx
                             ! "Invalid method definitions" mdefs))
(all [mdef mdefs decls head-node cref ictx]
     (check-instance-methods [mdef & mdefs] decls head-node cref ictx) <-
     (exist [decl rest-decls]
            (= decls [decl & rest-decls]
               ! "Instance" head-node "of class" cref "defines more methods than required by the class")
            (check-one-instance-method mdef decl head-node cref ictx)
            (check-instance-methods mdefs rest-decls head-node cref ictx)))
(all [decls head-node cref ictx]
     (check-instance-methods [] decls head-node cref ictx) <-
     (check-no-missing-methods decls head-node cref))

(all [decls head-node cref]
     (check-no-missing-methods decls head-node cref ! "Invalid method decls" decls))
(all [decl-name decl-arity _p _r _m _e rest-decls head-node cref]
     (check-no-missing-methods [[decl-name decl-arity _p _r _m _e] & rest-decls] head-node cref) <-
     (report-missing-method head-node cref decl-name decl-arity))
(all [head-node cref]
     (check-no-missing-methods [] head-node cref))

(all [head-node cref decl-name decl-arity]
     (report-missing-method head-node cref decl-name decl-arity
                            ! "Instance" head-node "of class" cref
                            "is missing method" decl-name "with arity" decl-arity))

(all [mdef decl head-node cref ictx]
     (check-one-instance-method mdef decl head-node cref ictx
                                ! "Invalid method definition" mdef))
(all [def-name-node mrest decl head-node cref ictx]
     (check-one-instance-method [:method_def def-name-node & mrest] decl head-node cref ictx) <-
     (exist [def-name pat-nodes body def-arity]
            (fn-name-sym def-name-node def-name)
            (parse-def-rest mrest pat-nodes body)
            (length pat-nodes def-arity)
            (verify-instance-method-hdr decl def-name def-arity head-node cref)
            (check-instance-method-body decl pat-nodes body ictx)))

(all [decl def-name def-arity head-node cref]
     (verify-instance-method-hdr decl def-name def-arity head-node cref ! "Invalid method decl" decl))
(all [decl-name decl-arity _p _r _m _e def-name def-arity head-node cref]
     (verify-instance-method-hdr [decl-name decl-arity _p _r _m _e]
                                 def-name def-arity head-node cref) <-
     (exist [s1 s2]
            (symbol-name decl-name s1)
            (symbol-name def-name s2)
            (= s1 s2
               ! "Expected method" decl-name "in instance" head-node "of class" cref
               ", found" def-name)
            (= def-arity decl-arity
               ! "Expected method" decl-name "with arity" decl-arity
               "in instance" head-node "of class" cref ", found arity" def-arity)))

(all [decl pat-nodes body ictx]
     (check-instance-method-body decl pat-nodes body ictx ! "Invalid method context" decl))
(all [_dn _da decl-ptypes decl-ret decl-mcs extra-vars pat-nodes body ictx]
     (check-instance-method-body [_dn _da decl-ptypes decl-ret decl-mcs extra-vars]
                                 pat-nodes body ictx) <-
     (exist [m-ptypes m-ret full-cs decl-policy]
            (inst-method-sig [:msig decl-ptypes decl-ret decl-mcs extra-vars] ictx m-ptypes m-ret full-cs)
            (ret-type-policy decl-ret decl-policy)
            (check-fn-body-with-sig pat-nodes body m-ptypes m-ret full-cs decl-policy)))

(all [msig ictx m-ptypes m-ret full-cs]
     (inst-method-sig msig ictx m-ptypes m-ret full-cs ! "Invalid method sig" msig))
(all [decl-ptypes decl-ret decl-mcs extra-vars ictx m-ptypes m-ret full-cs]
     (inst-method-sig [:msig decl-ptypes decl-ret decl-mcs extra-vars] ictx m-ptypes m-ret full-cs) <-
     (exist [all-templ-vars all-repls r-cs m-mcs]
            (build-method-subst ictx extra-vars all-templ-vars all-repls r-cs)
            (replace-meta all-templ-vars
                          [all-templ-vars decl-ptypes decl-ret decl-mcs]
                          [all-repls m-ptypes m-ret m-mcs])
            (vec-concat r-cs m-mcs full-cs)))

(all [ictx extra-vars all-templ-vars all-repls r-cs]
     (build-method-subst ictx extra-vars all-templ-vars all-repls r-cs ! "Invalid ictx" ictx))
(all [self-v cparams r-head r-aux r-cs extra-vars all-templ-vars all-repls]
     (build-method-subst [self-v cparams r-head r-aux r-cs] extra-vars all-templ-vars all-repls r-cs) <-
     (exist [extra-rigids]
            (gen-to-mrigid-syms extra-vars extra-rigids)
            (vec-concat [self-v & cparams] extra-vars all-templ-vars)
            (vec-concat [r-head & r-aux] extra-rigids all-repls)))

(all [head-node class-ref rest inst-info method-info]
     (analyze-instance-def head-node class-ref rest inst-info method-info) <-
     (exist [head-vars canon-head where-cs mdefs arg-nodes all-ast-vars]
            (validate-parametric-head head-node head-vars canon-head)
            (split-where-and-items rest where-cs mdefs)
            (collect-instance-tvars head-node class-ref where-cs arg-nodes all-ast-vars)
            (resolve-instance-parts [:ctx head-vars canon-head class-ref where-cs mdefs arg-nodes all-ast-vars]
                                    inst-info method-info)))

(all [head-node class-ref where-cs arg-nodes all-ast-vars]
     (collect-instance-tvars head-node class-ref where-cs arg-nodes all-ast-vars) <-
     (exist [v1 v2]
            (collect-tvars-list [head-node] [] v1)
            (class-ref-arg-types class-ref arg-nodes)
            (collect-tvars-list arg-nodes v1 v2)
            (collect-tvars-in-constraints where-cs v2 all-ast-vars)))

(all [in-ctx inst-info method-info]
     (resolve-instance-parts in-ctx inst-info method-info ! "Invalid instance context" in-ctx))
(all [head-vars canon-head class-ref where-cs mdefs arg-nodes all-ast-vars inst-info method-info]
     (resolve-instance-parts [:ctx head-vars canon-head class-ref where-cs mdefs arg-nodes all-ast-vars]
                             inst-info method-info) <-
     (exist [cls-res canon-aux canon-cs]
            (resolve-instance-class all-ast-vars canon-head class-ref where-cs cls-res canon-aux canon-cs)
            (finish-instance-parts cls-res [:flow head-vars arg-nodes where-cs]
                                   [:body all-ast-vars canon-head canon-aux canon-cs mdefs]
                                   inst-info method-info)))

(all [head cpred class-ref] (check-no-builtin-tuple-conflict head cpred class-ref))
(all [elems cpred class-ref]
     (check-no-builtin-tuple-conflict [neutrino.builtin/tuple & elems] cpred class-ref) <-
     (exist [is-bt]
            (builtin-tuple-cls cpred is-bt)
            (= is-bt :no ! "Conflicting instance for tuple type of built-in class" class-ref)))

(all [all-ast-vars canon-head class-ref where-cs cls-res canon-aux canon-cs]
     (resolve-instance-class all-ast-vars canon-head class-ref where-cs cls-res canon-aux canon-cs) <-
     (exist [cpred modes self-v cparams methods inst-ok]
            (frame
             (given (bind-tvar-templates all-ast-vars)
                    (resolve-class-ref class-ref cpred canon-aux modes self-v cparams methods inst-ok)
                    (= inst-ok :yes ! "Cannot define custom instance for built-in class" class-ref)
                    (check-no-builtin-tuple-conflict canon-head cpred class-ref)
                    (resolve-constraints where-cs canon-cs)))
            (= cls-res [cpred modes self-v cparams methods])))

(all [cls-res flow-ctx body-ctx inst-info method-info]
     (finish-instance-parts cls-res flow-ctx body-ctx inst-info method-info ! "Invalid instance cls" cls-res))
(all [cpred modes self-v cparams methods flow-ctx body-ctx inst-info method-info]
     (finish-instance-parts [cpred modes self-v cparams methods] flow-ctx body-ctx inst-info method-info) <-
     (check-instance-flow-packed flow-ctx modes)
     (rigidify-instance-parts body-ctx [cpred self-v cparams methods] inst-info method-info))

(all [flow-ctx modes] (check-instance-flow-packed flow-ctx modes ! "Invalid flow ctx" flow-ctx))
(all [head-vars arg-nodes where-cs modes]
     (check-instance-flow-packed [:flow head-vars arg-nodes where-cs] modes) <-
     (check-instance-flow head-vars modes arg-nodes where-cs))

(all [body-ctx cls-pack inst-info method-info]
     (rigidify-instance-parts body-ctx cls-pack inst-info method-info ! "Invalid body ctx" body-ctx))
(all [all-ast-vars canon-head canon-aux canon-cs mdefs cls-pack inst-info method-info]
     (rigidify-instance-parts [:body all-ast-vars canon-head canon-aux canon-cs mdefs]
                              cls-pack inst-info method-info) <-
     (exist [inst-gvars r-head r-aux r-cs]
            (rigidify-inst-terms all-ast-vars canon-head canon-aux canon-cs inst-gvars r-head r-aux r-cs)
            (pack-inst-infos cls-pack [inst-gvars canon-head canon-aux canon-cs]
                             [:rpack mdefs r-head r-aux r-cs] inst-info method-info)))

(all [all-ast-vars canon-head canon-aux canon-cs inst-gvars r-head r-aux r-cs]
     (rigidify-inst-terms all-ast-vars canon-head canon-aux canon-cs inst-gvars r-head r-aux r-cs) <-
     (exist [inst-rigids]
            (tvar-template-syms all-ast-vars inst-gvars)
            (gen-to-rigid-syms inst-gvars inst-rigids)
            (replace-meta inst-gvars
                          [inst-gvars canon-head canon-aux canon-cs]
                          [inst-rigids r-head r-aux r-cs])))

(all [cls-pack gpack rpack inst-info method-info]
     (pack-inst-infos cls-pack gpack rpack inst-info method-info ! "Invalid cls pack" cls-pack))
(all [cpred self-v cparams methods gpack rpack inst-info method-info]
     (pack-inst-infos [cpred self-v cparams methods] gpack rpack inst-info method-info) <-
     (= inst-info [cpred & gpack])
     (pack-method-info rpack cpred methods self-v cparams method-info))

(all [rpack cpred methods self-v cparams method-info]
     (pack-method-info rpack cpred methods self-v cparams method-info ! "Invalid rpack" rpack))
(all [mdefs r-head r-aux r-cs cpred methods self-v cparams]
     (pack-method-info [:rpack mdefs r-head r-aux r-cs] cpred methods self-v cparams
                       [:minfo cpred mdefs methods [self-v cparams r-head r-aux r-cs]]))

(all [head-vars modes arg-nodes where-cs]
     (check-instance-flow head-vars modes arg-nodes where-cs) <-
     (exist [in-nodes out-nodes in-vars]
            (split-by-modes modes arg-nodes in-nodes out-nodes)
            (frame (collect-tvars-list in-nodes [] in-vars))
            (frame
             (given (mark-known-tvars head-vars)
                    (given (mark-known-tvars in-vars)
                           (check-type-flow-constraints where-cs out-nodes))))))

(all [method-info head-node class-ref]
     (check-instance-methods-packed method-info head-node class-ref ! "Invalid method info" method-info))
(all [cpred mdefs methods ictx head-node class-ref]
     (check-instance-methods-packed [:minfo cpred mdefs methods ictx] head-node class-ref) <-
     (exist [ictx-all]
            (verify-and-extend-inst-super ictx cpred ictx-all)
            (check-instance-methods mdefs methods head-node class-ref ictx-all)))

(all [ictx cpred ictx-all]
     (verify-and-extend-inst-super ictx cpred ictx-all ! "Invalid ictx" ictx))
(all [self-v cparams r-head r-aux r-cs cpred r-all-cs]
     (verify-and-extend-inst-super [self-v cparams r-head r-aux r-cs] cpred
                                   [self-v cparams r-head r-aux r-all-cs]) <-
     (exist [r-super-cs]
            (inst-super-constraints cpred r-head r-aux r-super-cs)
            (frame
             (given (assume-constraints-stmt r-cs)
                    (check-constraints r-super-cs)))
            (vec-concat r-cs r-super-cs r-all-cs)))

```
Top-level `instance_def` translation rule.
Notice we register the instance rule BEFORE checking method bodies so
recursive instances (like `list(T) : named_type`, `list(T) : eq`, `filter(S, F) : seq(T)`)
can invoke themselves recursively!
```clojure
(all [inst-info method-info head-node class-ref k]
     (emit-and-check-instance inst-info method-info head-node class-ref) =>
     (assert! (inspect inst-info k))
     (emit-and-check-instance-k k inst-info method-info head-node class-ref))
(all [k inst-info method-info head-node class-ref]
     (emit-and-check-instance-k k inst-info method-info head-node class-ref) =>)
(all [cpred inst-gvars canon-head canon-aux canon-cs method-info head-node class-ref]
     (emit-and-check-instance-k :vector [cpred inst-gvars canon-head canon-aux canon-cs]
                                method-info head-node class-ref) =>
     (emit-instance-rule cpred inst-gvars canon-head canon-aux canon-cs)
     (assert
      (check-instance-methods-packed method-info head-node class-ref))
     (register-d0-inst-methods method-info cpred inst-gvars canon-head canon-aux canon-cs))

(all [head-node class-ref rest inst-info method-info]
     [:instance_def head-node class-ref & rest] =>
     (assert!
      (analyze-instance-def head-node class-ref rest inst-info method-info))
     (emit-and-check-instance inst-info method-info head-node class-ref))

```
## Function Declarations (`fn_decl`) and Definitions (`fn_def`)

Store original declared signature templates (preserving user type-variable
names like `T`, `A`, `B` for crisp diagnostics when checking `fn_def`).
```clojure
(all [fn-key gvars ptypes ret cs]
     (fn-decl-template fn-key gvars ptypes ret cs ! "No declaration template for" fn-key))
(on-conflict [fn-key _gv _ps _r _cs] (fn-decl-template fn-key _gv _ps _r _cs)
  ! "Conflicting declaration for function" fn-key ". Previous declaration:" ?prev)

(all [fname-node rest dinfo]
     (analyze-fn-decl fname-node rest dinfo) <-
     (exist [fname arity fn-key gvars ptypes ret cs is-id pnodes ret-node where-cs ref-policy]
            (fn-name-sym fname-node fname)
            (parse-decl-rest rest pnodes ret-node where-cs)
            (length pnodes arity)
            (make-fn-key fname arity fn-key)
            (is-ident-fn-name fname-node is-id)
            (resolve-fn-decl-types pnodes ret-node where-cs gvars ptypes ret cs)
            (check-ref-return-sig fname-node ptypes ret ref-policy)
            (decorate-fn-ref fname-node ptypes ret)
            (= dinfo [fname arity fn-key gvars ptypes ret cs is-id ref-policy])))

(all [pnodes ret-node where-cs gvars ptypes ret cs]
     (resolve-fn-decl-types pnodes ret-node where-cs gvars ptypes ret cs) <-
     (exist [pvars v1 all-ast-vars]
            (frame
             (collect-tvars-list pnodes [] pvars)
             (given (mark-known-tvars pvars)
                    (check-type-flow-constraints where-cs [ret-node])))
            (collect-tvars-list [ret-node & pnodes] [] v1)
            (collect-tvars-in-constraints where-cs v1 all-ast-vars)
            (tvar-template-syms all-ast-vars gvars)
            (frame
             (given (bind-tvar-templates all-ast-vars)
                    (resolve-types pnodes ptypes)
                    (resolve-type ret-node ret)
                    (resolve-constraints where-cs cs)))))

```
Module-level completeness checks: every top-level `declare` in a module
registers a check that runs at `[:module_end mod]` and verifies a matching
`fn` definition was supplied in the same module.
```clojure
(all [mod] (module-ended mod :no))
(on-conflict [mod _v] (module-ended mod _v)
  ! "Internal error: duplicate module-ended entry for" mod)
(all [fn-key] (fn-decl-checked fn-key :no))
(on-conflict [fn-key _v] (fn-decl-checked fn-key _v)
  ! "Internal error: duplicate fn-decl-checked entry for" fn-key)

(all [mod]
     [:module_end mod] =>
     (run-module-end-checks mod)
     (fact (module-ended mod :yes)))

(all [mod] (run-module-end-checks mod) =>)

(all [mod fn-key fname arity ended checked]
     (check-decl-at-module-end mod fn-key fname arity) =>
     (assert!
      (exist []
             (module-ended mod ended)
             (fn-decl-checked fn-key checked)))
     (check-fn-decl-if-active ended checked fn-key fname arity))

(all [fn-key fname arity]
     (require-fn-defined fn-key fname arity) <-
     (fn-defined fn-key ! "Declared function" fname "with arity" arity "has no definition"))

(all [ended checked fn-key fname arity]
     (check-fn-decl-if-active ended checked fn-key fname arity) =>)
(all [fn-key fname arity]
     (check-fn-decl-if-active :no :no fn-key fname arity) =>
     (fact (fn-decl-checked fn-key :yes))
     (assert (require-fn-defined fn-key fname arity)))

(all [dinfo k]
     (register-fn-decl dinfo) =>
     (assert! (inspect dinfo k))
     (register-fn-decl-k k dinfo))
(all [k dinfo] (register-fn-decl-k k dinfo) =>)
(all [fname arity fn-key gvars ptypes ret cs is-id ref-policy]
     (register-fn-decl-k :vector [fname arity fn-key gvars ptypes ret cs is-id ref-policy]) =>
     (fact (has-fn-sig fn-key :yes))
     (fact (fn-decl-template fn-key gvars ptypes ret cs))
     (maybe-register-fn-ref-policy ref-policy fn-key)
     (maybe-register-sym-def-site is-id fname)
     (with-meta [$vars gvars
                 $key fn-key
                 $ptypes ptypes
                 $ret ret
                 $cs cs]
       (all $vars
            (fn-sig $key $ptypes $ret $cs)))
     (with-meta [$key fn-key $fname fname $arity arity]
       (all [mod]
            (run-module-end-checks mod) =>
            (check-decl-at-module-end mod $key $fname $arity)))
     (maybe-export-method is-id fname arity))

(all [fname-node rest dinfo]
     [:fn_decl fname-node & rest] =>
     (assert! (analyze-fn-decl fname-node rest dinfo))
     (register-fn-decl dinfo))

```
Helper: check a function/method body against a known (rigidified) signature.
```clojure
(all [pat-nodes body ptypes ret assumed-cs ret-policy]
     (check-fn-body-with-sig pat-nodes body ptypes ret assumed-cs ret-policy) <-
     (frame
      (given (assume-constraints-stmt assumed-cs)
             (exist [pvars pat-cs body-t body-cs body-lin all-cs]
                    (check-fn-params pat-nodes ptypes pvars pat-cs body body-t body-cs body-lin)
                    (expect-type body-t ret body)
                    (vec-concat pat-cs body-cs all-cs)
                    (check-constraints all-cs)
                    (lin-check-fn-scope pat-nodes pvars ret ret-policy body body-lin)))))

```
Helper: bind `pat-nodes` against `ptypes` in a fresh scope, then infer `body`.
Checking patterns in a separate `frame` first pops the pattern-checking stack
completely before `infer-expr body` runs, keeping JVM stack usage minimal even
in deeply nested `let << { ... }` + `case` expressions.
```clojure
(all [pat-nodes ptypes pvars pat-cs body body-t body-cs body-lin]
     (check-fn-params pat-nodes ptypes pvars pat-cs body body-t body-cs body-lin) <-
     (frame
      (check-pats-collect pat-nodes ptypes [] pvars [] pat-cs))
     (frame
      (given (bind-local-vars pvars)
             (infer-expr body body-t body-cs body-lin))))

```
Top-level `fn_def`: either checks against an existing `declare` or infers a
monomorphic (possibly return-polymorphic) signature.
```clojure
(all [fname-node rest
      fname pat-nodes body arity fn-key has-sig is-id]
     [:fn_def fname-node & rest] =>
     (assert
      (fn-name-sym fname-node fname)
      (parse-def-rest rest pat-nodes body)
      (length pat-nodes arity)
      (make-fn-key fname arity fn-key)
      (has-fn-sig fn-key has-sig)
      (is-ident-fn-name fname-node is-id))
     (fact (fn-defined fn-key))
     (handle-fn-def has-sig fname-node fname fn-key arity is-id pat-nodes body))

(all [has-sig fname-node fname fn-key arity is-id pat-nodes body]
     (handle-fn-def has-sig fname-node fname fn-key arity is-id pat-nodes body) =>)

```
Case 1: Function was already declared with `declare`.
Fetch its declared template (preserving original type-variable names),
rigidify all type vars, assume its constraints, and check the body!
```clojure
(all [fname-node fn-key pat-nodes body]
     (check-declared-fn fname-node fn-key pat-nodes body) <-
     (exist [gvars ptypes ret cs rigids r-ptypes r-ret r-cs ret-policy]
            (fn-decl-template fn-key gvars ptypes ret cs)
            (ret-type-policy ret ret-policy)
            (gen-to-rigid-syms gvars rigids)
            (replace-meta gvars
                          [gvars ptypes ret cs]
                          [rigids r-ptypes r-ret r-cs])
            (decorate-fn-ref fname-node r-ptypes r-ret)
            (check-fn-body-with-sig pat-nodes body r-ptypes r-ret r-cs ret-policy)))

(all [fname-node fname fn-key arity is-id pat-nodes body]
     (handle-fn-def :yes fname-node fname fn-key arity is-id pat-nodes body) =>
     (assert (check-declared-fn fname-node fn-key pat-nodes body))
     (register-d0-declared-fn fn-key pat-nodes body))

```
Case 2: Undeclared function — infer parameter types and return type!
```clojure
(all [fname-node pat-nodes body finfo]
     (infer-undeclared-fn fname-node pat-nodes body finfo) <-
     (exist [ptypes ret-t gen-vars pvars pat-cs body-cs body-lin all-cs n-out ref-policy]
            (fresh-type-vec pat-nodes ptypes)
            (check-fn-params pat-nodes ptypes pvars pat-cs body ret-t body-cs body-lin)
            (vec-concat pat-cs body-cs all-cs)
            (check-params-ground pvars)
            (check-ptypes-ground ptypes pat-nodes)
            (check-constraints all-cs)
            (check-ref-return-sig fname-node ptypes ret-t ref-policy)
            (lin-check-fn-scope pat-nodes pvars ret-t ref-policy body body-lin)
            (decorate-fn-ref fname-node ptypes ret-t)
            (generalize-type ret-t [] n-out [] gen-vars)
            (= finfo [ptypes ret-t gen-vars ref-policy])))

(all [finfo fname fn-key arity is-id pat-nodes body k]
     (register-inferred-fn finfo fname fn-key arity is-id pat-nodes body) =>
     (assert! (inspect finfo k))
     (register-inferred-fn-k k finfo fname fn-key arity is-id pat-nodes body))
(all [k finfo fname fn-key arity is-id pat-nodes body]
     (register-inferred-fn-k k finfo fname fn-key arity is-id pat-nodes body) =>)
(all [ptypes ret-t gen-vars ref-policy fname fn-key arity is-id pat-nodes body]
     (register-inferred-fn-k :vector [ptypes ret-t gen-vars ref-policy] fname fn-key arity is-id pat-nodes body) =>
     (fact (has-fn-sig fn-key :yes))
     (maybe-register-fn-ref-policy ref-policy fn-key)
     (fact (d0-meta fn-key [:user-fn gen-vars ptypes ret-t pat-nodes body]))
     (maybe-register-sym-def-site is-id fname)
     (with-meta [$vars gen-vars $key fn-key $ptypes ptypes $ret ret-t]
       (all $vars (fn-sig $key $ptypes $ret [])))
     (maybe-export-method is-id fname arity))

(all [fname-node fname fn-key arity is-id pat-nodes body finfo]
     (handle-fn-def :no fname-node fname fn-key arity is-id pat-nodes body) =>
     (assert (infer-undeclared-fn fname-node pat-nodes body finfo))
     (register-inferred-fn finfo fname fn-key arity is-id pat-nodes body))

(all [xs ts] (fresh-type-vec xs ts ! "Invalid pattern list" xs))
(all [x xs t ts]
     (fresh-type-vec [x & xs] [t & ts]) <-
     (fresh-type-vec xs ts))
(fact (fresh-type-vec [] []))

```
Verify every parameter variable in an undeclared function has a ground type.
```clojure
(all [pvars] (check-params-ground pvars ! "Invalid param vars" pvars))
(all [v t def-node rest]
     (check-params-ground [[v t def-node] & rest]) <-
     (check-ground-type t def-node)
     (check-params-ground rest))
(fact (check-params-ground []))

```
Also verify every full parameter type in `ptypes` is ground (catches
unannotated wildcards `_` inside undeclared `fn` parameter patterns).
```clojure
(all [ts ps] (check-ptypes-ground ts ps ! "Invalid parameter types" ts))
(all [t ts p ps]
     (check-ptypes-ground [t & ts] [p & ps]) <-
     (check-ground-type t p)
     (check-ptypes-ground ts ps))
(fact (check-ptypes-ground [] []))

```
## Top-Level `assert` and `import` Statements

```clojure
(all [expr]
     [:assert_stmt expr] =>
     (assert
      (exist [t cs lin ft]
             (infer-expr expr t cs lin)
             (fmt-type t ft)
             (= t [neutrino.builtin/bool]
                ! "Type mismatch: expression" expr "expected to be bool, inferred" ft)
             (check-constraints cs)
             (lin-check-assert-scope lin))))

(all [dep]
     [:import_stmt [:dep dep]] =>
     (import dep :global))

```
## Local Variables & Pattern Checking

```clojure
(all [sym] (is-local-var sym :no))
(on-conflict [sym _v] (is-local-var sym _v)
  ! "Duplicate local variable" sym ". Previous binding:" ?prev)

(all [sym t]
     (bind-one-local-var sym t) =>
     (fact (is-local-var sym [:yes t])))
(all [vars] (bind-local-vars vars) =>)
(all [sym t _node rest]
     (bind-local-vars [[sym t _node] & rest]) =>
     (bind-one-local-var sym t)
     (bind-local-vars rest))

```
`pat-bound` rejects duplicate variable names within a single pattern/header
(even when shadowing an outer scope inside a `frame`).
```clojure
(all [sym] (pat-bound sym !))
(on-conflict [sym] (pat-bound sym)
  ! "Variable" sym "has already been introduced in this context. Previous binding:" ?prev)

```
Check a list of patterns against `ptypes`, accumulating bound `[sym t node]`
entries and wildcard `delete` constraints (without holding `body` on the stack).
```clojure
(all [pats ts vars-in vars-out cs-in cs-out]
     (check-pats-collect pats ts vars-in vars-out cs-in cs-out
                         ! "Invalid pattern list" pats))

(all [p ps t ts vars-in vars-out cs-in cs-out]
     (check-pats-collect [p & ps] [t & ts] vars-in vars-out cs-in cs-out) <-
     (check-one-pat-collect p t ps ts vars-in vars-out cs-in cs-out))

(all [vars cs]
     (check-pats-collect [] [] vars vars cs cs))

```
Check a single pattern `p` against `expected-t`, then continue with `ps` / `ts`.
```clojure
(all [p t ps ts vars-in vars-out cs-in cs-out]
     (check-one-pat-collect p t ps ts vars-in vars-out cs-in cs-out
                            ! "Invalid pattern" p))

```
Type-annotated pattern `pat : type`: resolve `type`, unify with expected `t`,
then check the inner pattern.
```clojure
(all [inner type-node t ps ts vars-in vars-out cs-in cs-out]
     (check-one-pat-collect [:typed_pat inner type-node] t ps ts vars-in vars-out cs-in cs-out) <-
     (exist [ann-t ft fa]
            (resolve-type type-node ann-t)
            (fmt-type t ft)
            (fmt-type ann-t fa)
            (= t ann-t ! "Type mismatch in pattern" inner ": expected" ft ", annotated as" fa)
            (check-one-pat-collect inner t ps ts vars-in vars-out cs-in cs-out)))

```
Literals are NEVER valid l-value patterns in Neutrino!
```clojure
(all [n t ps ts vars-in vars-out cs-in cs-out]
     (check-one-pat-collect [:int n] t ps ts vars-in vars-out cs-in cs-out) <-
     (exist [ft]
            (fmt-type t ft)
            (= :no :yes ! "Expected l-value of type" ft ", found literal" ?)))
(all [f t ps ts vars-in vars-out cs-in cs-out]
     (check-one-pat-collect [:float f] t ps ts vars-in vars-out cs-in cs-out) <-
     (exist [ft]
            (fmt-type t ft)
            (= :no :yes ! "Expected l-value of type" ft ", found literal" ?)))
(all [s t ps ts vars-in vars-out cs-in cs-out]
     (check-one-pat-collect [:string s] t ps ts vars-in vars-out cs-in cs-out) <-
     (exist [ft]
            (fmt-type t ft)
            (= :no :yes ! "Expected l-value of type" ft ", found literal" ?)))

```
List patterns outside `case` branch heads are refutable and disallowed.
```clojure
(all [t ps ts vars-in vars-out cs-in cs-out]
     (check-one-pat-collect [:list_empty_pat] t ps ts vars-in vars-out cs-in cs-out
                            ! "Cannot use refutable list pattern [] outside case expression"))
(all [p1 p2 t ps ts vars-in vars-out cs-in cs-out]
     (check-one-pat-collect [:list_cons_pat p1 p2] t ps ts vars-in vars-out cs-in cs-out
                            ! "Cannot use refutable list pattern" ? "outside case expression"))

```
Wildcard `_`: does not bind a variable, requires `t : delete`!
```clojure
(all [w t ps ts vars-in vars-out cs-in cs-out]
     (check-one-pat-collect [:wildcard w] t ps ts vars-in vars-out cs-in cs-out) <-
     (check-pats-collect ps ts vars-in vars-out [[neutrino.cls/delete t []] & cs-in] cs-out))

```
Identifier: either a 0-arity struct constructor (e.g. `void`, `input`) or a new variable!
```clojure
(all [sym t ps ts vars-in vars-out cs-in cs-out]
     (check-one-pat-collect [:ident sym] t ps ts vars-in vars-out cs-in cs-out) <-
     (exist [c0]
            (is-ctor0 sym c0)
            (check-ident-pat c0 ? sym t ps ts vars-in vars-out cs-in cs-out)))

(all [c0 node sym t ps ts vars-in vars-out cs-in cs-out]
     (check-ident-pat c0 node sym t ps ts vars-in vars-out cs-in cs-out
                      ! "Invalid constructor classification" c0))
(all [node sym t ps ts vars-in vars-out cs-in cs-out]
     (check-ident-pat :no node sym t ps ts vars-in vars-out cs-in cs-out) <-
     (bind-pat-var node sym t ps ts vars-in vars-out cs-in cs-out))

```
Bind `sym` with `node` as `*subject*` so duplicate-binding `?prev` points to `node`!
```clojure
(all [node sym t ps ts vars-in vars-out cs-in cs-out]
     (bind-pat-var node sym t ps ts vars-in vars-out cs-in cs-out) <-
     (given (fact (pat-bound sym))
            (check-pats-collect ps ts [[sym t node] & vars-in] vars-out cs-in cs-out)))
(all [sym node t]
     (check-struct0-pat sym node t) <-
     (exist [canon tparams fields fresh-tp struct-t ft fst]
            (lookup-struct-ctor sym 0 canon tparams fields)
            (replace-meta tparams [tparams [canon & tparams]] [fresh-tp struct-t])
            (fmt-type t ft)
            (fmt-type struct-t fst)
            (= t struct-t ! "Type mismatch in pattern" node ": expected" ft ", got" fst)
            (ctor-ref node fst)))

(all [csym node sym t ps ts vars-in vars-out cs-in cs-out]
     (check-ident-pat [:struct csym] node sym t ps ts vars-in vars-out cs-in cs-out) <-
     (check-struct0-pat sym node t)
     (check-pats-collect ps ts vars-in vars-out cs-in cs-out))
(all [usym node sym t ps ts vars-in vars-out cs-in cs-out]
     (check-ident-pat [:union usym] node sym t ps ts vars-in vars-out cs-in cs-out
                      ! "Cannot use refutable union option" node "outside case expression"))

```
Tuple pattern `(p1, p2, ...)`:
```clojure
(all [elems t ps ts vars-in vars-out cs-in cs-out]
     (check-one-pat-collect [:tuple_pat & elems] t ps ts vars-in vars-out cs-in cs-out) <-
     (exist [elem-ts all-ps all-ts]
            (fresh-type-vec elems elem-ts)
            (= t [neutrino.builtin/tuple & elem-ts]
               ! "Type mismatch in tuple pattern" ? ": expected" t)
            (vec-concat elems ps all-ps)
            (vec-concat elem-ts ts all-ts)
            (check-pats-collect all-ps all-ts vars-in vars-out cs-in cs-out)))

```
Helper: resolve and instantiate a struct constructor pattern `id(p1, ...)`.
```clojure
(all [id-node rest-ctor sub-pats inst-fields struct-t]
     (inst-struct-ctor-pat id-node rest-ctor sub-pats inst-fields struct-t) <-
     (exist [sym arity]
            (= id-node [:ident sym])
            (unwrap-opt-pat-list rest-ctor sub-pats)
            (length sub-pats arity)
            (inst-struct-ctor-by-sym sym arity id-node inst-fields struct-t)))

(all [sym arity id-node inst-fields struct-t]
     (inst-struct-ctor-by-sym sym arity id-node inst-fields struct-t) <-
     (exist [canon tparams fields fresh-tp fst]
            (lookup-struct-ctor sym arity canon tparams fields
                                ! "Cannot destructure" id-node "in pattern (not a struct constructor of arity" arity ")")
            (replace-meta tparams [tparams fields [canon & tparams]] [fresh-tp inst-fields struct-t])
            (fmt-type struct-t fst)
            (ctor-ref id-node fst)))

(all [id-node rest-ctor t pat-node sub-pats inst-fields]
     (match-struct-pat id-node rest-ctor t pat-node sub-pats inst-fields) <-
     (exist [struct-t ft fst]
            (inst-struct-ctor-pat id-node rest-ctor sub-pats inst-fields struct-t)
            (fmt-type t ft)
            (fmt-type struct-t fst)
            (= t struct-t ! "Type mismatch in struct pattern" pat-node ": expected" ft ", got" fst)))

```
Struct constructor pattern `foo(p1, p2, ...)`:
```clojure
(all [id-node rest-ctor t ps ts vars-in vars-out cs-in cs-out]
     (check-one-pat-collect [:ctor_pat id-node & rest-ctor] t ps ts vars-in vars-out cs-in cs-out) <-
     (exist [sub-pats inst-fields all-ps all-ts]
            (match-struct-pat id-node rest-ctor t ? sub-pats inst-fields)
            (vec-concat sub-pats ps all-ps)
            (vec-concat inst-fields ts all-ts)
            (check-pats-collect all-ps all-ts vars-in vars-out cs-in cs-out)))

(all [rest pats] (unwrap-opt-pat-list rest pats ! "Invalid pattern list" rest))
(fact (unwrap-opt-pat-list [] []))
(all [ps] (unwrap-opt-pat-list [[:pat_list & ps]] ps))

```
Reference pattern `&inner`: unifies `t = [& inner-t]` and checks `inner`'s
sub-patterns against `&field-t`!
```clojure
(all [inner t ps ts vars-in vars-out cs-in cs-out]
     (check-one-pat-collect [:ref_pat inner] t ps ts vars-in vars-out cs-in cs-out) <-
     (exist [inner-t]
            (= t [neutrino.builtin/ref inner-t]
               ! "Reference pattern" ? "requires a reference type, expected" t)
            (check-ref-inner-pat inner inner-t ps ts vars-in vars-out cs-in cs-out)))

(all [inner inner-t ps ts vars-in vars-out cs-in cs-out]
     (check-ref-inner-pat inner inner-t ps ts vars-in vars-out cs-in cs-out
                          ! "Invalid reference pattern" inner))

(all [elems inner-t ps ts vars-in vars-out cs-in cs-out]
     (check-ref-inner-pat [:tuple_pat & elems] inner-t ps ts vars-in vars-out cs-in cs-out) <-
     (exist [elem-ts ref-elem-ts all-ps all-ts]
            (fresh-type-vec elems elem-ts)
            (= inner-t [neutrino.builtin/tuple & elem-ts]
               ! "Type mismatch in reference tuple pattern: expected" [neutrino.builtin/ref inner-t])
            (wrap-ref-types elem-ts ref-elem-ts)
            (vec-concat elems ps all-ps)
            (vec-concat ref-elem-ts ts all-ts)
            (check-pats-collect all-ps all-ts vars-in vars-out cs-in cs-out)))

(all [id-node rest-ctor inner-t sub-pats ref-fields]
     (inst-ref-struct-pat id-node rest-ctor inner-t sub-pats ref-fields) <-
     (exist [inst-fields struct-t]
            (inst-struct-ctor-pat id-node rest-ctor sub-pats inst-fields struct-t)
            (= inner-t struct-t
               ! "Type mismatch in reference struct pattern: expected" [neutrino.builtin/ref inner-t]
               ", got" [neutrino.builtin/ref struct-t])
            (wrap-ref-types inst-fields ref-fields)))

(all [id-node rest-ctor inner-t ps ts vars-in vars-out cs-in cs-out]
     (check-ref-inner-pat [:ctor_pat id-node & rest-ctor] inner-t ps ts vars-in vars-out cs-in cs-out) <-
     (exist [sub-pats ref-fields all-ps all-ts]
            (inst-ref-struct-pat id-node rest-ctor inner-t sub-pats ref-fields)
            (vec-concat sub-pats ps all-ps)
            (vec-concat ref-fields ts all-ts)
            (check-pats-collect all-ps all-ts vars-in vars-out cs-in cs-out)))

(all [sym inner-t node]
     (check-ref-struct0-pat sym inner-t node) <-
     (exist [canon tparams fields fresh-tp struct-t fi fs]
            (lookup-struct-ctor sym 0 canon tparams fields
                                ! "Invalid reference pattern &" sym)
            (replace-meta tparams [tparams [canon & tparams]] [fresh-tp struct-t])
            (fmt-type [neutrino.builtin/ref inner-t] fi)
            (fmt-type [neutrino.builtin/ref struct-t] fs)
            (= inner-t struct-t ! "Type mismatch in reference pattern: expected" fi ", got" fs)
            (ctor-ref node fs)))

(all [sym inner-t ps ts vars-in vars-out cs-in cs-out]
     (check-ref-inner-pat [:ident sym] inner-t ps ts vars-in vars-out cs-in cs-out) <-
     (check-ref-struct0-pat sym inner-t ?)
     (check-pats-collect ps ts vars-in vars-out cs-in cs-out))

(all [ts rts] (wrap-ref-types ts rts ! "Invalid type list" ts))
(all [t ts rest]
     (wrap-ref-types [t & ts] [[neutrino.builtin/ref t] & rest]) <-
     (wrap-ref-types ts rest))
(fact (wrap-ref-types [] []))

```
## Lambda Free-Variable Capture Analysis
Collects all outer local variables referenced inside a lambda body that are
not shadowed by the lambda's parameter pattern or inner bindings.

```clojure
(all [sym] (bound-in-lambda sym :no))
(on-conflict [sym _v] (bound-in-lambda sym _v)
  ! "Duplicate bound-in-lambda for" sym)

(all [pat body caps]
     (collect-lambda-captures pat body caps) <-
     (frame
      (exist [pnames]
             (extract-pat-var-names [pat] [] pnames)
             (given (mark-bound-in-lambda pnames)
                    (collect-free body [] caps)))))

(all [vs] (mark-bound-in-lambda vs) =>)
(all [v vs]
     (mark-bound-in-lambda [v & vs]) =>
     (mark-bound-if-new v)
     (mark-bound-in-lambda vs))

(all [v flag]
     (mark-bound-if-new v) =>
     (assert! (bound-in-lambda v flag))
     (mark-bound-add flag v))
(all [flag v] (mark-bound-add flag v) =>)
(all [v]
     (mark-bound-add :no v) =>
     (fact (bound-in-lambda v :yes)))

```
Check whether `sym` is already in `[[w _t] ...]` (`:yes` / `:no`).
```clojure
(all [pairs sym res] (var-in-pairs pairs sym res ! "Invalid capture list" pairs))
(all [w _t rest sym res]
     (var-in-pairs [[w _t] & rest] sym res) <-
     (exist [same]
            (eq-sym w sym same)
            (var-in-pairs-step same rest sym res)))
(all [sym] (var-in-pairs [] sym :no))

(all [same rest sym res] (var-in-pairs-step same rest sym res ! "Invalid flag" same))
(all [rest sym] (var-in-pairs-step :yes rest sym :yes))
(all [rest sym res]
     (var-in-pairs-step :no rest sym res) <-
     (var-in-pairs rest sym res))

```
Extract variable symbol names bound by a pattern vector (ignoring wildcards,
literals, and 0-arity constructors).
```clojure
(all [pats acc out] (extract-pat-var-names pats acc out ! "Invalid pat list" pats))
(all [p ps acc out]
     (extract-pat-var-names [p & ps] acc out) <-
     (exist [mid]
            (extract-pat-vars p acc mid)
            (extract-pat-var-names ps mid out)))
(all [acc] (extract-pat-var-names [] acc acc))

(all [p acc out] (extract-pat-vars p acc acc))
(all [sym acc out]
     (extract-pat-vars [:ident sym] acc out) <-
     (exist [c0]
            (is-ctor0 sym c0)
            (extract-ident-pat-var c0 sym acc out)))
(all [inner _t acc out]
     (extract-pat-vars [:typed_pat inner _t] acc out) <-
     (extract-pat-vars inner acc out))
(all [inner acc out]
     (extract-pat-vars [:ref_pat inner] acc out) <-
     (extract-pat-vars inner acc out))
(all [elems acc out]
     (extract-pat-vars [:tuple_pat & elems] acc out) <-
     (extract-pat-var-names elems acc out))
(all [id rest-ctor acc out]
     (extract-pat-vars [:ctor_pat id & rest-ctor] acc out) <-
     (exist [sub]
            (unwrap-opt-pat-list rest-ctor sub)
            (extract-pat-var-names sub acc out)))
(all [p1 p2 acc out]
     (extract-pat-vars [:list_cons_pat p1 p2] acc out) <-
     (exist [mid]
            (extract-pat-vars p1 acc mid)
            (extract-pat-vars p2 mid out)))

(all [c0 sym acc out] (extract-ident-pat-var c0 sym acc acc))
(all [sym acc] (extract-ident-pat-var :no sym acc [sym & acc]))

```
Walk expressions directly (O(tree height) stack depth) collecting free outer
local variables `[sym t]` into `out`.
```clojure
(all [es acc out] (collect-free-list es acc out ! "Invalid expr list" es))
(all [e es acc out]
     (collect-free-list [e & es] acc out) <-
     (exist [mid]
            (collect-free e acc mid)
            (collect-free-list es mid out)))
(all [acc] (collect-free-list [] acc acc))

(all [e acc out] (collect-free e acc acc))

(all [inner acc out]
     (collect-free [:expr inner] acc out) <-
     (collect-free inner acc out))
(all [inner acc out]
     (collect-free [:paren_expr inner] acc out) <-
     (collect-free inner acc out))
(all [sym acc out]
     (collect-free [:ident sym] acc out) <-
     (exist [is-b]
            (bound-in-lambda sym is-b)
            (collect-free-ident is-b sym acc out)))

(all [is-b sym acc out] (collect-free-ident is-b sym acc out ! "Invalid flag" is-b))
(all [sym acc] (collect-free-ident :yes sym acc acc))
(all [sym acc out]
     (collect-free-ident :no sym acc out) <-
     (exist [loc]
            (is-local-var sym loc)
            (collect-free-if-local loc sym acc out)))

(all [loc sym acc out] (collect-free-if-local loc sym acc out ! "Invalid loc" loc))
(all [sym acc] (collect-free-if-local :no sym acc acc))
(all [t sym acc out]
     (collect-free-if-local [:yes t] sym acc out) <-
     (exist [seen]
            (var-in-pairs acc sym seen)
            (collect-free-add seen sym t acc out)))

(all [seen sym t acc out] (collect-free-add seen sym t acc out ! "Invalid flag" seen))
(all [sym t acc] (collect-free-add :yes sym t acc acc))
(all [sym t acc] (collect-free-add :no sym t acc [[sym t] & acc]))

```
Helper for binary expressions: visits `a` then `b` (popping `a`'s stack before `b`).
```clojure
(all [a b acc out]
     (collect-free-bin a b acc out) <-
     (exist [mid]
            (collect-free a acc mid)
            (collect-free b mid out)))

```
Binary & unary expressions in free-var collector
```clojure
(all [a b acc out] (collect-free [:del_op a b] acc out) <- (collect-free-bin a b acc out))
(all [a b acc out] (collect-free [:log_or a b] acc out) <- (collect-free-bin a b acc out))
(all [a b acc out] (collect-free [:log_and a b] acc out) <- (collect-free-bin a b acc out))
(all [a b acc out] (collect-free [:eq a b] acc out) <- (collect-free-bin a b acc out))
(all [a b acc out] (collect-free [:neq a b] acc out) <- (collect-free-bin a b acc out))
(all [a b acc out] (collect-free [:lt a b] acc out) <- (collect-free-bin a b acc out))
(all [a b acc out] (collect-free [:le a b] acc out) <- (collect-free-bin a b acc out))
(all [a b acc out] (collect-free [:gt a b] acc out) <- (collect-free-bin a b acc out))
(all [a b acc out] (collect-free [:ge a b] acc out) <- (collect-free-bin a b acc out))
(all [a b acc out]
     (collect-free [:pipe a b] acc out) <-
     (exist [mid]
            (collect-free a acc mid)
            (collect-free-pipe-rhs b mid out)))

(all [b acc out] (collect-free-pipe-rhs b acc out) <- (collect-free b acc out))
(all [sym acc] (collect-free-pipe-rhs [:ident sym] acc acc))
(all [inner acc out] (collect-free-pipe-rhs [:expr inner] acc out) <- (collect-free-pipe-rhs inner acc out))
(all [inner acc out] (collect-free-pipe-rhs [:paren_expr inner] acc out) <- (collect-free-pipe-rhs inner acc out))
(all [a b acc out] (collect-free [:add a b] acc out) <- (collect-free-bin a b acc out))
(all [a b acc out] (collect-free [:sub a b] acc out) <- (collect-free-bin a b acc out))
(all [a b acc out] (collect-free [:mul a b] acc out) <- (collect-free-bin a b acc out))
(all [a b acc out] (collect-free [:div a b] acc out) <- (collect-free-bin a b acc out))
(all [a b acc out] (collect-free [:mod a b] acc out) <- (collect-free-bin a b acc out))
(all [a b acc out] (collect-free [:invoke_once a b] acc out) <- (collect-free-bin a b acc out))
(all [a b acc out] (collect-free [:invoke_many a b] acc out) <- (collect-free-bin a b acc out))
(all [a b acc out] (collect-free [:list_cons a b] acc out) <- (collect-free-bin a b acc out))
(all [a acc out] (collect-free [:ref_expr a] acc out) <- (collect-free a acc out))
(all [a acc out] (collect-free [:deref_expr a] acc out) <- (collect-free a acc out))
(all [a acc out] (collect-free [:neg_expr a] acc out) <- (collect-free a acc out))
(all [a acc out] (collect-free [:not_expr a] acc out) <- (collect-free a acc out))
(all [c th el acc out]
     (collect-free [:if_expr c th el] acc out) <-
     (exist [m1 m2]
            (collect-free c acc m1)
            (collect-free th m1 m2)
            (collect-free el m2 out)))
(all [elems acc out]
     (collect-free [:list_lit & elems] acc out) <-
     (collect-free-list elems acc out))
(all [elems acc out]
     (collect-free [:tuple_expr & elems] acc out) <-
     (collect-free-list elems acc out))
(all [fn-id rest-call acc out]
     (collect-free [:call_expr fn-id & rest-call] acc out) <-
     (exist [args]
            (unwrap-opt-arg-list rest-call args)
            (collect-free-list args acc out)))

```
Scoped sub-expressions in free-var collector (`lambda`, `case`, `bind_expr`)
```clojure
(all [pat body acc out]
     (collect-free [:lambda_once pat body] acc out) <-
     (exist [pnames]
            (extract-pat-var-names [pat] [] pnames)
            (frame
             (given (mark-bound-in-lambda pnames)
                    (collect-free body acc out)))))
(all [pat body acc out]
     (collect-free [:lambda_many pat body] acc out) <-
     (exist [pnames]
            (extract-pat-var-names [pat] [] pnames)
            (frame
             (given (mark-bound-in-lambda pnames)
                    (collect-free body acc out)))))
(all [scrut branches acc out]
     (collect-free [:case_expr scrut & branches] acc out) <-
     (exist [mid]
            (collect-free scrut acc mid)
            (collect-free-branches branches mid out)))
(all [binder stmts acc out]
     (collect-free [:bind_expr binder & stmts] acc out) <-
     (collect-free-bind-stmts stmts acc out))

(all [bs acc out] (collect-free-branches bs acc out ! "Invalid branches" bs))
(all [pat body bs acc out]
     (collect-free-branches [[:case_branch pat body] & bs] acc out) <-
     (exist [pnames mid]
            (extract-case-pat-vars pat pnames)
            (frame
             (given (mark-bound-in-lambda pnames)
                    (collect-free body acc mid)))
            (collect-free-branches bs mid out)))
(all [acc] (collect-free-branches [] acc acc))

(all [pat pnames]
     (extract-case-pat-vars pat pnames) <-
     (extract-case-pat-vars-inner pat pnames))
(all [pat pnames]
     (extract-case-pat-vars-inner pat pnames) <-
     (extract-pat-var-names [pat] [] pnames))
(all [id rest-ctor pnames]
     (extract-case-pat-vars-inner [:ctor_pat id & rest-ctor] pnames) <-
     (exist [sub] (unwrap-opt-pat-list rest-ctor sub) (extract-pat-var-names sub [] pnames)))
(all [inner pnames]
     (extract-case-pat-vars-inner [:ref_pat inner] pnames) <-
     (extract-case-pat-vars-inner inner pnames))

(all [stmts acc out] (collect-free-bind-stmts stmts acc out ! "Invalid bind" stmts))
(all [first rest acc out]
     (collect-free-bind-stmts [first & rest] acc out) <-
     (collect-free-bind-first first rest acc out))

(all [final rest acc out]
     (collect-free-bind-first final rest acc out) <-
     (collect-free final acc out))
(all [pat rhs rest acc out]
     (collect-free-bind-first [:bind_stmt pat rhs] rest acc out) <-
     (exist [mid pnames]
            (collect-free rhs acc mid)
            (extract-pat-var-names [pat] [] pnames)
            (frame
             (given (mark-bound-in-lambda pnames)
                    (collect-free-bind-stmts rest mid out)))))

(all [pat rest caps]
     (collect-bind-rest-captures pat rest caps) <-
     (frame
      (exist [pnames]
             (extract-pat-var-names [pat] [] pnames)
             (given (mark-bound-in-lambda pnames)
                    (collect-free-bind-stmts rest [] caps)))))

(all [caps ts] (extract-cap-types caps ts ! "Invalid captures" caps))
(all [v t caps rest]
     (extract-cap-types [[v t] & caps] [t & rest]) <-
     (extract-cap-types caps rest))
(fact (extract-cap-types [] []))

(all [caps syms] (extract-cap-syms caps syms ! "Invalid captures" caps))
(all [v _t caps rest]
     (extract-cap-syms [[v _t] & caps] [v & rest]) <-
     (extract-cap-syms caps rest))
(fact (extract-cap-syms [] []))

```
## Expressions & Type Inference (`infer-expr`)

```clojure
(all [expr t cs lin]
     (infer-expr expr t cs lin) <-
     (infer-expr-impl expr t cs lin)
     (d0-expr-t expr t))

(all [expr t cs lin] (infer-expr-impl expr t cs lin ! "Invalid expression" expr))

(all [inner t cs lin]
     (infer-expr-impl [:expr inner] t cs lin) <-
     (exist [ft]
            (infer-expr inner t cs lin)
            (fmt-type t ft)
            (expr-type ? ft)))

(all [inner t cs lin]
     (infer-expr-impl [:paren_expr inner] t cs lin) <-
     (infer-expr inner t cs lin))

```
Literals
```clojure
(all [n] (infer-expr-impl [:int n] [neutrino.builtin/int64] [] [:lin-lit]))
(all [f] (infer-expr-impl [:float f] [neutrino.builtin/float64] [] [:lin-lit]))
(all [s] (infer-expr-impl [:string s] [neutrino.builtin/string] [] [:lin-lit]))

```
Identifier: local variable or 0-arity function / constructor.
```clojure
(all [sym t cs lin]
     (infer-expr-impl [:ident sym] t cs lin) <-
     (exist [loc]
            (is-local-var sym loc)
            (infer-ident loc ? sym t cs lin)))

(all [loc node sym t cs lin] (infer-ident loc node sym t cs lin ! "Invalid loc" loc))
(all [vt node sym]
     (infer-ident [:yes vt] node sym vt [] [:lin-var node sym vt]) <-
     (d0-ident-kind node :local))
(all [node sym t cs]
     (infer-ident :no node sym t cs [:lin-lit]) <-
     (lookup-fn-sig sym 0 [] t cs)
     (decorate-fn-ref node [] t)
     (d0-ident-kind node :call0))

```
Function / Constructor call `f(e1, e2, ...)`
```clojure
(all [fn-id rest-call t cs lin]
     (infer-expr-impl [:call_expr fn-id & rest-call] t cs lin) <-
     (exist [args]
            (unwrap-opt-arg-list rest-call args)
            (infer-call-common ? fn-id args t cs lin)))

(all [site fn-id args t cs lin]
     (infer-call-common site fn-id args t cs lin) <-
     (exist [sym arity sig-ps call-cs arg-cs arg-lins ref-policy]
            (= fn-id [:ident sym])
            (length args arity)
            (lookup-fn-sig sym arity sig-ps t call-cs)
            (lookup-fn-ref-policy sym arity ref-policy)
            (infer-and-unify-args args sig-ps fn-id arg-cs arg-lins)
            (decorate-fn-ref fn-id sig-ps t)
            (d0-call-types site [sig-ps t])
            ;; Put `call-cs` BEFORE `arg-cs` so call-level functional dependencies
            ;; (like `let(1, x -> x + x)`) resolve lambda arg types before checking
            ;; constraints inside lambda bodies!
            (vec-concat call-cs arg-cs cs)
            (= lin [:lin-step site ref-policy t arg-lins])))

(all [args sig-ps fn-id arg-cs arg-lins]
     (infer-and-unify-args args sig-ps fn-id arg-cs arg-lins) <-
     (exist [arg-ts]
            (infer-expr-list args arg-ts arg-cs arg-lins)
            (unify-arg-types args arg-ts sig-ps fn-id)))

(all [rest args] (unwrap-opt-arg-list rest args ! "Invalid argument list" rest))
(fact (unwrap-opt-arg-list [] []))
(all [args] (unwrap-opt-arg-list [[:arg_list & args]] args))

(all [es ts cs lins] (infer-expr-list es ts cs lins ! "Invalid expression list" es))
(all [e es t ts cs l ls]
     (infer-expr-list [e & es] [t & ts] cs [l & ls]) <-
     (exist [cs1 cs2]
            (infer-expr e t cs1 l)
            (infer-expr-list es ts cs2 ls)
            (vec-concat cs1 cs2 cs)))
(fact (infer-expr-list [] [] [] []))

(all [args actuals expecteds callee]
     (unify-arg-types args actuals expecteds callee ! "Argument count mismatch in call to" callee))
(all [a as t ts e es callee]
     (unify-arg-types [a & as] [t & ts] [e & es] callee) <-
     (expect-type t e a)
     (unify-arg-types as ts es callee))
(all [callee] (unify-arg-types [] [] [] callee))

```
References `&x` and Dereferencing `*e`
```clojure
(all [target t cs lin]
     (infer-expr-impl [:ref_expr target] [neutrino.builtin/ref t] cs lin) <-
     (infer-ref-target target ? t cs lin))

(all [target whole t cs lin]
     (infer-ref-target target whole t cs lin
                       ! "Can only take a reference to a variable, found" target))
(all [inner whole t cs lin]
     (infer-ref-target [:paren_expr inner] whole t cs lin) <-
     (infer-ref-target inner whole t cs lin))
(all [inner whole t cs lin]
     (infer-ref-target [:expr inner] whole t cs lin) <-
     (infer-ref-target inner whole t cs lin))
(all [sym whole t lin]
     (infer-ref-target [:ident sym] whole t [] lin) <-
     (exist [loc]
            (is-local-var sym loc)
            (= loc [:yes t] ! "Undefined variable" sym "in reference expression" whole)
            (= lin [:lin-ref ? sym t])))

(all [e t ecs elin]
     (infer-expr-impl [:deref_expr e] t [[neutrino.cls/basic_type t []] & ecs] [:lin-deref elin t]) <-
     (exist [et fet]
            (infer-expr e et ecs elin)
            (fmt-type et fet)
            (= et [neutrino.builtin/ref t]
               ! "Cannot dereference non-reference expression" e "of type" fet)))

```
Unary `-` and `not`
```clojure
(all [e t ecs lin]
     (infer-expr-impl [:neg_expr e] t [[neutrino.cls/minus t []] & ecs] lin) <-
     (exist [elin]
            (infer-expr e t ecs elin)
            (= lin [:lin-step ? :union t [elin]])))

(all [e ecs lin]
     (infer-expr-impl [:not_expr e] [neutrino.builtin/bool] ecs lin) <-
     (exist [et elin]
            (infer-expr e et ecs elin)
            (expect-bool et e)
            (= lin [:lin-step ? :union [neutrino.builtin/bool] [elin]])))

```
Explicit deletion `e1 del e2`
```clojure
(all [a b ta tb rest-cs lin]
     (infer-expr-impl [:del_op a b] ta [[neutrino.cls/delete tb []] & rest-cs] lin) <-
     (exist [csa csb la lb]
            (infer-expr a ta csa la)
            (infer-expr b tb csb lb)
            (vec-concat csa csb rest-cs)
            (= lin [:lin-step ? :arg0 ta [la lb]])))

```
Logical operators `||` and `&&`
```clojure
(all [a b cs lin]
     (infer-expr-impl [:log_or a b] [neutrino.builtin/bool] cs lin) <-
     (exist [ta tb csa csb la lb]
            (infer-expr a ta csa la)
            (expect-bool ta a)
            (infer-expr b tb csb lb)
            (expect-bool tb b)
            (vec-concat csa csb cs)
            (= lin [:lin-step ? :union [neutrino.builtin/bool] [la lb]])))

(all [a b cs lin]
     (infer-expr-impl [:log_and a b] [neutrino.builtin/bool] cs lin) <-
     (exist [ta tb csa csb la lb]
            (infer-expr a ta csa la)
            (expect-bool ta a)
            (infer-expr b tb csb lb)
            (expect-bool tb b)
            (vec-concat csa csb cs)
            (= lin [:lin-step ? :union [neutrino.builtin/bool] [la lb]])))

```
Equality & Relational operators (`==`, `!=`, `<`, `<=`, `>`, `>=`)
```clojure
(all [site a b cpred ta rest-cs la lb]
     (infer-rel-op site a b cpred [[cpred ta []] & rest-cs] [:lin-step site :union [neutrino.builtin/bool] [la lb]]) <-
     (exist [tb csa csb]
            (infer-expr a ta csa la)
            (infer-expr b tb csb lb)
            (expect-type tb ta b)
            (vec-concat csa csb rest-cs)))

(all [a b cs lin] (infer-expr-impl [:eq a b] [neutrino.builtin/bool] cs lin) <- (infer-rel-op ? a b neutrino.cls/eq cs lin))
(all [a b cs lin] (infer-expr-impl [:neq a b] [neutrino.builtin/bool] cs lin) <- (infer-rel-op ? a b neutrino.cls/eq cs lin))
(all [a b cs lin] (infer-expr-impl [:lt a b] [neutrino.builtin/bool] cs lin) <- (infer-rel-op ? a b neutrino.cls/ord cs lin))
(all [a b cs lin] (infer-expr-impl [:le a b] [neutrino.builtin/bool] cs lin) <- (infer-rel-op ? a b neutrino.cls/ord cs lin))
(all [a b cs lin] (infer-expr-impl [:gt a b] [neutrino.builtin/bool] cs lin) <- (infer-rel-op ? a b neutrino.cls/ord cs lin))
(all [a b cs lin] (infer-expr-impl [:ge a b] [neutrino.builtin/bool] cs lin) <- (infer-rel-op ? a b neutrino.cls/ord cs lin))

```
Arithmetic operators (`+`, `-`, `*`, `/`)
```clojure
(all [site a b cpred ta rest-cs la lb]
     (infer-arith-op site a b cpred ta [[cpred ta []] & rest-cs] [:lin-step site :union ta [la lb]]) <-
     (exist [tb csa csb]
            (infer-expr a ta csa la)
            (infer-expr b tb csb lb)
            (expect-type tb ta b)
            (vec-concat csa csb rest-cs)))

(all [a b ta cs lin] (infer-expr-impl [:add a b] ta cs lin) <- (infer-arith-op ? a b neutrino.cls/plus ta cs lin))
(all [a b ta cs lin] (infer-expr-impl [:sub a b] ta cs lin) <- (infer-arith-op ? a b neutrino.cls/minus ta cs lin))
(all [a b ta cs lin] (infer-expr-impl [:mul a b] ta cs lin) <- (infer-arith-op ? a b neutrino.cls/times ta cs lin))
(all [a b ta cs lin] (infer-expr-impl [:div a b] ta cs lin) <- (infer-arith-op ? a b neutrino.cls/div ta cs lin))
(all [a b ta cs lin] (infer-expr-impl [:mod a b] ta cs lin) <- (infer-arith-op ? a b neutrino.cls/mod ta cs lin))

```
Lambda invocation: `f![arg]` (invoke-once) and `f[arg]` (invoke-many)
```clojure
(all [f-expr arg-expr ret ft arg-t rest-cs lin]
     (infer-expr-impl [:invoke_once f-expr arg-expr] ret
                      [[neutrino.cls/fn-once ft [arg-t ret]] & rest-cs]
                      lin) <-
     (exist [fcs acs flin alin]
            (infer-expr f-expr ft fcs flin)
            (infer-expr arg-expr arg-t acs alin)
            (vec-concat fcs acs rest-cs)
            (= lin [:lin-step ? :union ret [flin alin]])))

(all [ft f-inner f-expr]
     (expect-ref-callable ft f-inner f-expr) <-
     (exist [fft]
            (fmt-type ft fft)
            (= ft [neutrino.builtin/ref f-inner]
               ! "Invoke-many [] requires a reference to a callable, found" f-expr "of type" fft)))

(all [f-expr arg-expr ret f-inner arg-t rest-cs lin]
     (infer-expr-impl [:invoke_many f-expr arg-expr] ret
                      [[neutrino.cls/fn-many f-inner [arg-t ret]] & rest-cs]
                      lin) <-
     (exist [ft fcs acs flin alin]
            (infer-expr f-expr ft fcs flin)
            (expect-ref-callable ft f-inner f-expr)
            (infer-expr arg-expr arg-t acs alin)
            (vec-concat fcs acs rest-cs)
            (= lin [:lin-step ? :union ret [flin alin]])))

```
Lists (`[]`, `[h | t]`, `[e1, e2, ...]`) and Tuples `(e1, e2, ...)`
```clojure
(all [t] (infer-expr-impl [:list_empty] [neutrino.builtin/list t] [] [:lin-lit]))

(all [h t-expr elem-t cs lin]
     (infer-expr-impl [:list_cons h t-expr] [neutrino.builtin/list elem-t] cs lin) <-
     (exist [tail-t fe ft csh cst lh lt]
            (infer-expr h elem-t csh lh)
            (infer-expr t-expr tail-t cst lt)
            (fmt-type [neutrino.builtin/list elem-t] fe)
            (fmt-type tail-t ft)
            (= tail-t [neutrino.builtin/list elem-t]
               ! "Type mismatch in list cons: tail" t-expr
               "expected to have type" fe ", inferred" ft)
            (vec-concat csh cst cs)
            (= lin [:lin-step ? :union [neutrino.builtin/list elem-t] [lh lt]])))

(all [elems t cs lin]
     (infer-expr-impl [:list_lit & elems] t cs lin) <-
     (exist [desugared]
            (desugar-list-lit elems desugared)
            (infer-expr desugared t cs lin)))

(all [es out] (desugar-list-lit es out ! "Invalid list literal" es))
(all [e es rest]
     (desugar-list-lit [e & es] [:list_cons e rest]) <-
     (desugar-list-lit es rest))
(fact (desugar-list-lit [] [:list_empty]))

(all [elems ts cs lin]
     (infer-expr-impl [:tuple_expr & elems] [neutrino.builtin/tuple & ts] cs lin) <-
     (exist [lins]
            (infer-expr-list elems ts cs lins)
            (= lin [:lin-step ? :union [neutrino.builtin/tuple & ts] lins])))

```
Pipeline syntactic sugar `a.f(b)` and `a.f`
```clojure
(all [lhs rhs t cs lin]
     (infer-expr-impl [:pipe lhs rhs] t cs lin) <-
     (exist [fn-id args]
            (desugar-pipe-parts rhs lhs fn-id args)
            (infer-call-common ? fn-id args t cs lin)
            (d0-pipe-desug ? [fn-id [:arg_list & args]])))

(all [rhs lhs fn-id args]
     (desugar-pipe-parts rhs lhs fn-id args
                         ! "Right-hand side of . pipe must be a function call or identifier, found" rhs))
(all [inner lhs fn-id args]
     (desugar-pipe-parts [:expr inner] lhs fn-id args) <-
     (desugar-pipe-parts inner lhs fn-id args))
(all [inner lhs fn-id args]
     (desugar-pipe-parts [:paren_expr inner] lhs fn-id args) <-
     (desugar-pipe-parts inner lhs fn-id args))
(all [fn-id lhs]
     (desugar-pipe-parts [:call_expr fn-id] lhs fn-id [lhs]))
(all [fn-id args lhs]
     (desugar-pipe-parts [:call_expr fn-id [:arg_list & args]] lhs fn-id [lhs & args]))
(all [sym lhs]
     (desugar-pipe-parts [:ident sym] lhs [:ident sym] [lhs]))

```
Bind syntactic sugar `binder << { p1 = e1; p2 = e2; body }`
Inferred directly (one recursion predicate per bind statement) so sequential
`<<` blocks stay compact on the JVM stack and validate the binder even when
there are zero bind statements.
```clojure
(all [binder-id first rest t cs lin]
     (infer-expr-impl [:bind_expr binder-id first & rest] t cs lin) <-
     (exist [binder-sym _p _r _c]
            (= binder-id [:ident binder-sym])
            (lookup-fn-sig binder-sym 2 _p _r _c)
            (infer-bind-loop first rest [binder-id binder-sym] t cs lin)))

(all [final rest bctx t cs lin]
     (infer-bind-loop final rest bctx t cs lin) <-
     (infer-expr final t cs lin))

(all [pat rhs next more bctx t cs lin]
     (infer-bind-loop [:bind_stmt pat rhs] [next & more] bctx t cs lin) <-
     (exist [step-pack pvars body-t body-cs body-lin]
            (prepare-bind-step bctx pat rhs [next & more] t step-pack pvars)
            (frame
             (given (bind-local-vars pvars)
                    (infer-bind-loop next more bctx body-t body-cs body-lin)))
            (finish-bind-step step-pack ? bctx pvars [t body-t body-cs body-lin] cs lin)
            (d0-expr-t ? t)))

(all [bctx pat rhs rest t step-pack pvars]
     (prepare-bind-step bctx pat rhs rest t step-pack pvars ! "Invalid bind ctx" bctx))
(all [_bid binder-sym pat rhs rest t step-pack pvars]
     (prepare-bind-step [_bid binder-sym] pat rhs rest t step-pack pvars) <-
     (exist [p1 p2 call-cs rhs-t rhs-cs rhs-lin]
            (lookup-fn-sig binder-sym 2 [p1 p2] t call-cs)
            (infer-expr rhs rhs-t rhs-cs rhs-lin)
            (expect-type rhs-t p1 rhs)
            (prepare-bind-pat pat rest [p1 p2 call-cs rhs-cs rhs-lin] step-pack pvars)))

(all [pat rest call-pack step-pack pvars]
     (prepare-bind-pat pat rest call-pack step-pack pvars) <-
     (exist [pat-t caps cap-ts cap-syms pat-cs]
            (collect-bind-rest-captures pat rest caps)
            (extract-cap-types caps cap-ts)
            (extract-cap-syms caps cap-syms)
            (frame
             (check-pats-collect [pat] [pat-t] [] pvars [] pat-cs))
            (= step-pack [call-pack pat-t caps cap-ts [:bind-lam pat rest cap-syms] pat-cs])))

(all [step-pack site bctx pvars body-pack cs lin]
     (finish-bind-step step-pack site bctx pvars body-pack cs lin ! "Invalid bind step" step-pack))
(all [call-pack pat-t caps cap-ts blam pat-cs site bctx pvars body-pack cs lin]
     (finish-bind-step [call-pack pat-t caps cap-ts blam pat-cs]
                       site bctx pvars body-pack cs lin) <-
     (finish-bind-call call-pack [pat-t cap-ts blam] site bctx body-pack pat-cs cs)
     (finish-bind-lin call-pack site caps pvars body-pack lin))

(all [call-pack lam-pack site bctx body-pack pat-cs cs]
     (finish-bind-call call-pack lam-pack site bctx body-pack pat-cs cs ! "Invalid bind call" call-pack))
(all [p1 p2 call-cs rhs-cs _rl lam-pack site bctx body-pack pat-cs cs]
     (finish-bind-call [p1 p2 call-cs rhs-cs _rl] lam-pack site bctx body-pack pat-cs cs) <-
     (exist [body-cs]
            (unify-bind-lambda lam-pack p1 p2 site bctx body-pack body-cs)
            (concat-four-cs call-cs rhs-cs pat-cs body-cs cs)))

(all [p1 p2 lam-pack site bctx body-pack body-cs]
     (unify-bind-lambda lam-pack p1 p2 site bctx body-pack body-cs ! "Invalid bind lambda" lam-pack))
(all [pat-t cap-ts blam p1 p2 site binder-id _bs t body-t body-cs _bl]
     (unify-bind-lambda [pat-t cap-ts blam] p1 p2 site [binder-id _bs] [t body-t body-cs _bl] body-cs) <-
     (= p2 [neutrino.builtin/fn-once pat-t body-t cap-ts [blam binder-id]]
        ! "Type mismatch in bind expression: binder" binder-id "does not accept a continuation lambda")
     (decorate-fn-ref binder-id [p1 p2] t)
     (d0-call-types site [[p1 p2] t]))

(all [c1 c2 c3 c4 cs]
     (concat-four-cs c1 c2 c3 c4 cs) <-
     (exist [a b]
            (vec-concat c1 c2 a)
            (vec-concat c3 c4 b)
            (vec-concat a b cs)))

(all [call-pack site caps pvars body-pack lin]
     (finish-bind-lin call-pack site caps pvars body-pack lin ! "Invalid bind lin" call-pack))
(all [_p1 _p2 _ccs _rcs rhs-lin site caps pvars body-pack lin]
     (finish-bind-lin [_p1 _p2 _ccs _rcs rhs-lin] site caps pvars body-pack lin) <-
     (exist [res-t body-lin]
            (extract-body-lin body-pack res-t body-lin)
            (= lin [:lin-bind site rhs-lin caps pvars body-lin res-t])))

(all [body-pack res-t body-lin] (extract-body-lin body-pack res-t body-lin ! "Invalid body pack" body-pack))
(all [t _bt _bcs body-lin] (extract-body-lin [t _bt _bcs body-lin] t body-lin))

```
`if cond { then } else { else }`
```clojure
(all [cond-e then-e else-e t cs clin tlin elin]
     (infer-expr-impl [:if_expr cond-e then-e else-e] t cs
                      [:lin-case clin [[then-e [] tlin] [else-e [] elin]] t]) <-
     (exist [ct et csc cst cse cs1]
            (infer-expr cond-e ct csc clin)
            (expect-if-bool ct cond-e)
            (infer-expr then-e t cst tlin)
            (infer-expr else-e et cse elin)
            (expect-else-type et t else-e)
            (vec-concat csc cst cs1)
            (vec-concat cs1 cse cs)))

(all [ct cond-e]
     (expect-if-bool ct cond-e) <-
     (exist [fct]
            (fmt-type ct fct)
            (= ct [neutrino.builtin/bool]
               ! "Type mismatch: if condition" cond-e "expected to be bool, inferred" fct)))

(all [et t else-e]
     (expect-else-type et t else-e) <-
     (exist [fet ft]
            (fmt-type t ft)
            (fmt-type et fet)
            (= et t
               ! "Type mismatch in else branch:" else-e "expected to have type" ft ", inferred" fet)))

```
Lambdas: `pat -> body` (invoke-once) and `pat ~> body` (invoke-many)
```clojure
(all [pat body pat-t body-t cap-ts cap-syms cs lin]
     (infer-expr-impl [:lambda_once pat body]
                      [neutrino.builtin/fn-once pat-t body-t cap-ts [:lam-once pat body cap-syms]]
                      cs lin) <-
     (exist [caps pvars pat-cs body-cs body-lin]
            (collect-lambda-captures pat body caps)
            (extract-cap-types caps cap-ts)
            (extract-cap-syms caps cap-syms)
            (check-fn-params [pat] [pat-t] pvars pat-cs body body-t body-cs body-lin)
            (vec-concat pat-cs body-cs cs)
            (= lin [:lin-lambda-once ? caps pvars body-lin body-t])))

(all [pat body pat-t body-t cap-ts cap-syms cs lin]
     (infer-expr-impl [:lambda_many pat body]
                      [neutrino.builtin/fn-many pat-t body-t cap-ts [:lam-many pat body cap-syms]]
                      cs lin) <-
     (exist [caps pvars pat-cs body-cs body-lin]
            (collect-lambda-captures pat body caps)
            (extract-cap-types caps cap-ts)
            (extract-cap-syms caps cap-syms)
            (check-fn-params [pat] [pat-t] pvars pat-cs body body-t body-cs body-lin)
            (vec-concat pat-cs body-cs cs)
            (= lin [:lin-lambda-many ? caps pvars body-lin body-t])))

```
`case scrut { pat1 => body1; pat2 => body2; ... }`
```clojure
(all [scrut branches res-t cs slin branch-lins]
     (infer-expr-impl [:case_expr scrut & branches] res-t cs [:lin-case slin branch-lins res-t]) <-
     (exist [scrut-t scrut-cs is-ref inst-u inst-opts bcs]
            (infer-expr scrut scrut-t scrut-cs slin)
            (resolve-case-union branches scrut scrut-t is-ref inst-u inst-opts)
            (check-case-branches branches inst-opts [is-ref inst-u res-t ?] bcs branch-lins)
            (vec-concat scrut-cs bcs cs)))

(all [branches scrut scrut-t is-ref inst-u inst-opts]
     (resolve-case-union branches scrut scrut-t is-ref inst-u inst-opts) <-
     (exist [union-canon u-tparams u-opts u-fresh fst]
            (infer-case-union branches scrut scrut-t is-ref union-canon)
            (fmt-type scrut-t fst)
            (union-def union-canon u-tparams u-opts
                       ! "Expected union type expression, found" scrut "of non-union type" fst)
            (replace-meta u-tparams
                          [u-tparams [union-canon & u-tparams] u-opts]
                          [u-fresh inst-u inst-opts])
            (unify-scrut-type is-ref scrut scrut-t inst-u)))

```
Determine `is-ref` (`:yes`/`:no`) and `union-canon` from `scrut-t` or (when
`scrut-t` is still an unbound logic variable) from the first branch pattern.
```clojure
(all [branches scrut scrut-t is-ref canon]
     (infer-case-union branches scrut scrut-t is-ref canon ! "Case expression must have at least one branch"))
(all [first-pat first-body rest-bs scrut scrut-t is-ref canon]
     (infer-case-union [[:case_branch first-pat first-body] & rest-bs] scrut scrut-t is-ref canon) <-
     (exist [k]
            (inspect scrut-t k)
            (infer-case-union-kind k first-pat scrut scrut-t is-ref canon)))

(all [k first-pat scrut scrut-t is-ref canon]
     (infer-case-union-kind k first-pat scrut scrut-t is-ref canon
                            ! "Expected union type expression, found" scrut "of non-union type" scrut-t))
(all [first-pat scrut scrut-t is-ref canon]
     (infer-case-union-kind :unknown first-pat scrut scrut-t is-ref canon) <-
     (case-pat-union first-pat is-ref canon))
(all [first-pat scrut head args is-ref canon]
     (infer-case-union-kind :vector first-pat scrut [head & args] is-ref canon) <-
     (case-scrut-head head args first-pat scrut is-ref canon))

(all [head args first-pat scrut is-ref canon]
     (case-scrut-head head args first-pat scrut :no head))
(all [inner first-pat scrut is-ref canon]
     (case-scrut-head neutrino.builtin/ref [inner] first-pat scrut :yes canon) <-
     (exist [k]
            (inspect inner k)
            (case-scrut-ref-inner k inner first-pat scrut canon)))

(all [k inner first-pat scrut canon]
     (case-scrut-ref-inner k inner first-pat scrut canon
                           ! "Expected union type expression, found" scrut "of non-union type" [neutrino.builtin/ref inner]))
(all [inner first-pat scrut canon]
     (case-scrut-ref-inner :unknown inner first-pat scrut canon) <-
     (exist [_r] (case-pat-union first-pat _r canon)))
(all [head args first-pat scrut canon]
     (case-scrut-ref-inner :vector [head & args] first-pat scrut head))

```
Determine union constructor from a case branch pattern (used when scrutinee
type is still unbound).
```clojure
(all [pat canon]
     (case-pat-union pat :no canon) <-
     (case-pat-union-nonref pat canon))
(all [inner canon]
     (case-pat-union [:ref_pat inner] :yes canon) <-
     (case-pat-union-nonref inner canon))

(all [pat canon] (case-pat-union-nonref pat canon ! "Expected union option pattern, found" pat))
(fact (case-pat-union-nonref [:list_empty_pat] neutrino.builtin/list))
(all [h t] (case-pat-union-nonref [:list_cons_pat h t] neutrino.builtin/list))
(all [sym canon]
     (case-pat-union-nonref [:ident sym] canon) <-
     (exist [_tp _fs _idx]
            (lookup-union-opt sym 0 canon _tp _fs _idx)))
(all [id rest-ctor canon]
     (case-pat-union-nonref [:ctor_pat id & rest-ctor] canon) <-
     (exist [sym sub arity _tp _fs _idx]
            (= id [:ident sym])
            (unwrap-opt-pat-list rest-ctor sub)
            (length sub arity)
            (lookup-union-opt sym arity canon _tp _fs _idx)))

(all [is-ref scrut scrut-t inst-u]
     (unify-scrut-type is-ref scrut scrut-t inst-u ! "Invalid ref flag" is-ref))
(all [scrut scrut-t inst-u]
     (unify-scrut-type :no scrut scrut-t inst-u) <-
     (= scrut-t inst-u ! "Type mismatch in case scrutinee" scrut ": expected" inst-u ", inferred" scrut-t))
(all [scrut scrut-t inst-u]
     (unify-scrut-type :yes scrut scrut-t inst-u) <-
     (= scrut-t [neutrino.builtin/ref inst-u]
        ! "Type mismatch in case scrutinee" scrut ": expected" [neutrino.builtin/ref inst-u] ", inferred" scrut-t))

```
Walk `branches` and `inst-opts` in exact declaration order.
```clojure
(all [bs opts ctx cs lins]
     (check-case-branches bs opts ctx cs lins ! "Invalid case branches" bs))
(all [br bs opts ctx cs blin blins]
     (check-case-branches [br & bs] opts ctx cs [blin & blins]) <-
     (exist [pat body opt rest-opts cs1 cs2]
            (= br [:case_branch pat body] ! "Expected case branch, found" br)
            (pop-case-opt ctx opts pat opt rest-opts)
            (check-one-case-branch opt br pat body ctx cs1 blin)
            (check-case-branches bs rest-opts ctx cs2 blins)
            (vec-concat cs1 cs2 cs)))
(all [opts is-ref u-type res-t case-node]
     (check-case-branches [] opts [is-ref u-type res-t case-node] [] []) <-
     (check-no-missing-cases opts u-type case-node))

(all [ctx opts pat opt rest-opts]
     (pop-case-opt ctx opts pat opt rest-opts ! "Invalid case context" ctx))
(all [is-ref u-type res-t case-node opts pat opt rest-opts]
     (pop-case-opt [is-ref u-type res-t case-node] opts pat opt rest-opts) <-
     (exist [fu]
            (fmt-type u-type fu)
            (= opts [opt & rest-opts]
               ! "Extra branch in case expression for type" fu ":" pat)))

(all [opts u-type case-node] (check-no-missing-cases opts u-type case-node ! "Invalid options" opts))
(all [k opt-sym a fs rest u-type case-node]
     (check-no-missing-cases [[k opt-sym a fs] & rest] u-type case-node) <-
     (exist [us s2 fs2]
            (fmt-type u-type us)
            (symbol-name opt-sym s2)
            (symbolize "neutrino.fmt" [s2] fs2)
            (= :no :yes ! "Incomplete case expression" case-node "for type" us ". Missing case:" fs2)))
(all [u-type case-node] (check-no-missing-cases [] u-type case-node))

(all [opt br-node pat body ctx cs blin]
     (check-one-case-branch opt br-node pat body ctx cs blin ! "Invalid case branch" opt))
(all [_k opt-sym opt-arity opt-fields br-node pat body is-ref u-type res-t _case-node cs blin]
     (check-one-case-branch [_k opt-sym opt-arity opt-fields]
                            br-node pat body [is-ref u-type res-t _case-node] cs blin) <-
     (exist [sub-pats sub-ts]
            (extract-case-branch-pats pat opt-sym opt-arity opt-fields is-ref u-type sub-pats sub-ts)
            (check-case-branch-body br-node sub-pats sub-ts body res-t cs blin)))

(all [pat opt-sym opt-arity opt-fields is-ref u-type sub-pats sub-ts]
     (extract-case-branch-pats pat opt-sym opt-arity opt-fields is-ref u-type sub-pats sub-ts) <-
     (exist [inner-pat]
            (unwrap-case-ref-pat is-ref pat inner-pat)
            (match-case-opt-pat inner-pat opt-sym opt-arity u-type sub-pats)
            (maybe-wrap-ref-types is-ref opt-fields sub-ts)))

(all [br-node sub-pats sub-ts body res-t cs bvars body-lin]
     (check-case-branch-body br-node sub-pats sub-ts body res-t cs [br-node bvars body-lin]) <-
     (exist [pat-cs body-t fbt frt body-cs]
            (check-fn-params sub-pats sub-ts bvars pat-cs body body-t body-cs body-lin)
            (fmt-type body-t fbt)
            (fmt-type res-t frt)
            (= body-t res-t
               ! "Type mismatch in case branch:" body "expected to have type" frt ", inferred" fbt)
            (vec-concat pat-cs body-cs cs)))

(all [is-ref pat inner] (unwrap-case-ref-pat is-ref pat inner ! "Invalid ref flag" is-ref))
(all [pat inner]
     (unwrap-case-ref-pat :yes pat inner) <-
     (= pat [:ref_pat inner] ! "Expected reference pattern (&...) in case over reference, found" pat))
(all [pat]
     (unwrap-case-ref-pat :no pat pat) <-
     (reject-ref-pat pat))

(all [pat] (reject-ref-pat pat))
(all [inner]
     (reject-ref-pat [:ref_pat inner]
                     ! "Cannot use reference pattern &" inner "in case over owned value"))

(all [is-ref ts out] (maybe-wrap-ref-types is-ref ts out ! "Invalid ref flag" is-ref))
(all [ts] (maybe-wrap-ref-types :no ts ts))
(all [ts rts]
     (maybe-wrap-ref-types :yes ts rts) <-
     (wrap-ref-types ts rts))

```
Match `inner-pat` against expected union option `(opt-sym, opt-arity)`,
returning its `sub-pats`.
Note: use metadata-free symbol `fs2` for `opt-sym` so diagnostics anchor to
the offending branch pattern in the user's code rather than the union
definition (or built-in `neutrino.y0` line).
```clojure
(all [pat opt-sym opt-arity u-type sub-pats]
     (match-case-opt-pat pat opt-sym opt-arity u-type sub-pats) <-
     (exist [s2 fs2]
            (symbol-name opt-sym s2)
            (symbolize "neutrino.fmt" [s2] fs2)
            (= :no :yes ! "Expected case" fs2 ", found" pat)))

(all [opt-sym opt-arity u-type]
     (match-case-opt-pat [:list_empty_pat] opt-sym opt-arity u-type []) <-
     (exist [eq s2 fs2]
            (eq-sym opt-sym neutrino.builtin/nil eq)
            (symbol-name opt-sym s2)
            (symbolize "neutrino.fmt" [s2] fs2)
            (= eq :yes ! "Expected case" fs2 ", found" ?)))

(all [h t opt-sym opt-arity u-type]
     (match-case-opt-pat [:list_cons_pat h t] opt-sym opt-arity u-type [h t]) <-
     (exist [eq s2 fs2]
            (eq-sym opt-sym neutrino.builtin/cons eq)
            (symbol-name opt-sym s2)
            (symbolize "neutrino.fmt" [s2] fs2)
            (= eq :yes ! "Expected case" fs2 ", found" ?)))

(all [sym opt-sym opt-arity u-type]
     (match-case-opt-pat [:ident sym] opt-sym opt-arity u-type []) <-
     (exist [s1 s2 fs2 fu]
            (symbol-name sym s1)
            (symbol-name opt-sym s2)
            (symbolize "neutrino.fmt" [s2] fs2)
            (= s1 s2 ! "Expected case" fs2 ", found" sym)
            (= opt-arity 0 ! "Expected" sym "to have arity" opt-arity ", found 0")
            (fmt-type u-type fu)
            (ctor-ref ? fu)))

(all [id rest-ctor opt-sym opt-arity u-type sub-pats]
     (match-case-opt-pat [:ctor_pat id & rest-ctor] opt-sym opt-arity u-type sub-pats) <-
     (exist [sym s1 s2 fs2 actual fu]
            (= id [:ident sym])
            (unwrap-opt-pat-list rest-ctor sub-pats)
            (symbol-name sym s1)
            (symbol-name opt-sym s2)
            (symbolize "neutrino.fmt" [s2] fs2)
            (= s1 s2 ! "Expected case" fs2 ", found" sym)
            (length sub-pats actual)
            (= actual opt-arity ! "Expected" sym "to have arity" opt-arity ", found" actual)
            (fmt-type u-type fu)
            (ctor-ref id fu)))

```
## Linear Type and Borrow Checker
Runs AFTER type inference and constraint resolution so every variable's type
is known. Threads a flat consumed-variable log `c = [[v t site] ...]` from
left to right (avoiding CPS `given` stack growth), while still invoking
`var-consumed`'s `on-conflict` handler with `?prev` whenever a linear variable
is consumed more than once.

Marks a non-basic variable as consumed; inserting a second fact for the same
variable triggers `on-conflict` with `?prev` pointing to the previous use site.
```clojure
(all [v t]
     (var-consumed v t ! "Variable" v "of non-basic type" t "is not used in this context"))
(on-conflict [v t] (var-consumed v t)
  ! "Variable" v "of non-basic type" t "is used more than once; previous use:" ?prev)

```
Marks outer non-basic variables captured inside an invoke-many (`~>`) lambda
so attempting to consume them is rejected.
```clojure
(all [v] (captured-readonly v :no))
(on-conflict [v _flag] (captured-readonly v _flag)
  ! "Duplicate captured-readonly for" v)

```
Fire `var-consumed`'s `on-conflict` with `?prev = prev-site` and error
location `site` (via `*subject*` = first argument of each helper).
```clojure
(all [prev-site site v t]
     (trigger-double-use prev-site site v t) <-
     (exist [ts]
            (fmt-type t ts)
            (frame
             (record-first-use prev-site v ts site))))

(all [prev-site v t site]
     (record-first-use prev-site v t site) <-
     (given (fact (var-consumed v t))
            (record-second-use site v t)))

(all [site v t]
     (record-second-use site v t) <-
     (given (fact (var-consumed v t))
            (= 1 1)))

```
Look up variable `v` in consumed list `[[w tw site] ...]`, returning
`[:yes site]` or `:no`.
```clojure
(all [c v res] (lookup-consumed c v res ! "Invalid consumed list" c))
(all [w _tw site rest v res]
     (lookup-consumed [[w _tw site] & rest] v res) <-
     (exist [same]
            (eq-sym w v same)
            (lookup-consumed-step same site rest v res)))
(all [v] (lookup-consumed [] v :no))

(all [same site rest v res]
     (lookup-consumed-step same site rest v res ! "Invalid flag" same))
(all [site rest v] (lookup-consumed-step :yes site rest v [:yes site]))
(all [site rest v res]
     (lookup-consumed-step :no site rest v res) <-
     (lookup-consumed rest v res))

```
Check whether `v` appears in a `[[w _t _s] ...]` variable list (`:yes` / `:no`).
```clojure
(all [vs v res] (var-in-triples vs v res ! "Invalid variable list" vs))
(all [w _t _s rest v res]
     (var-in-triples [[w _t _s] & rest] v res) <-
     (exist [same]
            (eq-sym w v same)
            (var-in-triples-step same rest v res)))
(all [v] (var-in-triples [] v :no))

(all [same rest v res] (var-in-triples-step same rest v res ! "Invalid flag" same))
(all [rest v] (var-in-triples-step :yes rest v :yes))
(all [rest v res]
     (var-in-triples-step :no rest v res) <-
     (var-in-triples rest v res))

```
Split consumed list `c` into entries shadowed by `bvars` and entries still
visible inside the branch, so shadowing an outer variable neither leaks the
inner binding nor erases the outer variable's consumption state.
```clojure
(all [c bvars shadowed visible]
     (split-consumed-by-vars c bvars shadowed visible ! "Invalid consumed list" c))
(all [v t site rest bvars shadowed visible]
     (split-consumed-by-vars [[v t site] & rest] bvars shadowed visible) <-
     (exist [in-b]
            (var-in-triples bvars v in-b)
            (split-consumed-one in-b [v t site] rest bvars shadowed visible)))
(all [bvars] (split-consumed-by-vars [] bvars [] []))

(all [in-b entry rest bvars shadowed visible]
     (split-consumed-one in-b entry rest bvars shadowed visible ! "Invalid flag" in-b))
(all [entry rest bvars shadowed visible]
     (split-consumed-one :yes entry rest bvars [entry & shadowed] visible) <-
     (split-consumed-by-vars rest bvars shadowed visible))
(all [entry rest bvars shadowed visible]
     (split-consumed-one :no entry rest bvars shadowed [entry & visible]) <-
     (split-consumed-by-vars rest bvars shadowed visible))

```
Decorate a variable ident node with its final resolved formatted type.
```clojure
(all [node t]
     (decorate-var-ref node t) <-
     (exist [ft]
            (fmt-type t ft)
            (var-ref node ft)))

```
Remove entries for branch-local `bvars` from a branch's consumed list `c`.
```clojure
(all [c bvars out] (strip-bound-vars c bvars out ! "Invalid consumed list" c))
(all [v t site rest bvars out]
     (strip-bound-vars [[v t site] & rest] bvars out) <-
     (exist [in-b]
            (var-in-triples bvars v in-b)
            (strip-bound-one in-b [v t site] rest bvars out)))
(all [bvars] (strip-bound-vars [] bvars []))

(all [in-b entry rest bvars out]
     (strip-bound-one in-b entry rest bvars out ! "Invalid flag" in-b))
(all [entry rest bvars out]
     (strip-bound-one :yes entry rest bvars out) <-
     (strip-bound-vars rest bvars out))
(all [entry rest bvars out]
     (strip-bound-one :no entry rest bvars [entry & out]) <-
     (strip-bound-vars rest bvars out))

```
Verify every entry in `c1` is also consumed in `c2` (used to enforce that all
branches of `case`/`if` consume the exact same set of outer linear variables).
Reports missing variables at `missing-branch` (as arg 0 so error location and
LSP squiggles point directly to the branch that failed to consume `v`).
```clojure
(all [c1 c2 missing-branch] (check-consumed-subset c1 c2 missing-branch ! "Invalid consumed list" c1))
(all [v t used-site rest c2 missing-branch]
     (check-consumed-subset [[v t used-site] & rest] c2 missing-branch) <-
     (exist [found]
            (lookup-consumed c2 v found)
            (require-branch-var-used found missing-branch v t used-site))
     (check-consumed-subset rest c2 missing-branch))
(all [c2 missing-branch] (check-consumed-subset [] c2 missing-branch))

(all [found missing-branch v t used-site]
     (require-branch-var-used found missing-branch v t used-site ! "Invalid lookup result" found))
(all [site missing-branch v t used-site]
     (require-branch-var-used [:yes site] missing-branch v t used-site))
(all [missing-branch v t used-site]
     (require-branch-var-used :no missing-branch v t used-site) <-
     (report-branch-var-unused missing-branch v t used-site))

(all [missing-branch v t used-site]
     (report-branch-var-unused missing-branch v t used-site) <-
     (exist [ts]
            (fmt-type t ts)
            (fail-branch-var-unused missing-branch v ts used-site)))

(all [missing-branch v ts used-site]
     (fail-branch-var-unused missing-branch v ts used-site
                             ! "In branch" missing-branch ": variable" v "of non-basic type" ts
                             "is not used; consumed in another branch at" used-site))

(all [found v t] (require-var-used found v t ! "Invalid lookup result" found))
(all [site v t] (require-var-used [:yes site] v t))
(all [v t]
     (require-var-used :no v t) <-
     (exist [ts]
            (fmt-type t ts)
            (= :no :yes ! "Variable" v "of non-basic type" ts "is not used in this context")))

```
### Borrow-Origin Environment & Helpers
Tracks for each reference-bearing variable `v` the set of owner tokens it
borrows from (`o-env = [[v [o1 o2 ...]] ...]`). Synthetic tokens:
- `neutrino.origin/param0`      — borrowed from parameter 0 of enclosing fn/method
- `neutrino.origin/param-other` — borrowed from parameter >= 1 of enclosing fn/method
- `neutrino.origin/lam-param`   — borrowed from an enclosing lambda's parameter
Any other symbol in an origin set is a local variable in the current scope.

```clojure
(all [o os out]
     (origin-add o os out) <-
     (exist [seen]
            (sym-in-vec os o seen)
            (origin-add-step seen o os out)))
(all [seen o os out] (origin-add-step seen o os out ! "Invalid flag" seen))
(all [o os] (origin-add-step :yes o os os))
(all [o os] (origin-add-step :no o os [o & os]))

(all [xs ys out] (origin-union xs ys out ! "Invalid origin list" xs))
(all [x xs ys out]
     (origin-union [x & xs] ys out) <-
     (exist [mid]
            (origin-add x ys mid)
            (origin-union xs mid out)))
(all [ys] (origin-union [] ys ys))

(all [o-env v res] (lookup-origins o-env v res ! "Invalid origin env" o-env))
(all [w os rest v res]
     (lookup-origins [[w os] & rest] v res) <-
     (exist [same]
            (eq-sym w v same)
            (lookup-origins-step same os rest v res)))
(all [v] (lookup-origins [] v []))

(all [same os rest v res] (lookup-origins-step same os rest v res ! "Invalid flag" same))
(all [os rest v] (lookup-origins-step :yes os rest v os))
(all [os rest v res]
     (lookup-origins-step :no os rest v res) <-
     (lookup-origins rest v res))

(all [o-env v res] (has-origin-entry o-env v res ! "Invalid origin env" o-env))
(all [w _os rest v res]
     (has-origin-entry [[w _os] & rest] v res) <-
     (exist [same]
            (eq-sym w v same)
            (has-origin-entry-step same rest v res)))
(all [v] (has-origin-entry [] v :no))

(all [same rest v res] (has-origin-entry-step same rest v res ! "Invalid flag" same))
(all [rest v] (has-origin-entry-step :yes rest v :yes))
(all [rest v res]
     (has-origin-entry-step :no rest v res) <-
     (has-origin-entry rest v res))

```
Bind `v -> os` in `o-env` (skipping no-op empty entries when `v` isn't shadowing).
```clojure
(all [v os o-in o-out]
     (bind-var-origin v os o-in o-out) <-
     (bind-var-origin-nonempty os v o-in o-out))
(all [os v o-in o-out] (bind-var-origin-nonempty os v o-in o-out ! "Invalid origins" os))
(all [o os v o-in] (bind-var-origin-nonempty [o & os] v o-in [[v [o & os]] & o-in]))
(all [v o-in o-out]
     (bind-var-origin-nonempty [] v o-in o-out) <-
     (exist [has]
            (has-origin-entry o-in v has)
            (bind-var-origin-shadow has v o-in o-out)))

(all [has v o-in o-out] (bind-var-origin-shadow has v o-in o-out ! "Invalid flag" has))
(all [v o-in] (bind-var-origin-shadow :yes v o-in [[v []] & o-in]))
(all [v o-in] (bind-var-origin-shadow :no v o-in o-in))

```
Bind every variable in `vars` (`[[v t _node] ...]`) to `os` if `t` may contain a ref, else `[]`.
```clojure
(all [vars os o-in o-out] (bind-vars-origins vars os o-in o-out ! "Invalid vars" vars))
(all [v t _n rest os o-in o-out]
     (bind-vars-origins [[v t _n] & rest] os o-in o-out) <-
     (exist [st eff-os o-mid]
            (type-ref-status t st)
            (select-origins-by-status st os eff-os)
            (bind-var-origin v eff-os o-in o-mid)
            (bind-vars-origins rest os o-mid o-out)))
(all [os o-in] (bind-vars-origins [] os o-in o-in))

(all [st os out] (select-origins-by-status st os out ! "Invalid ref status" st))
(all [os] (select-origins-by-status :no-ref os []))
(all [os] (select-origins-by-status :concrete-ref os os))
(all [os] (select-origins-by-status :poly-ref os os))

```
Build initial `o-env` for a function/method: vars inside parameter 0 get
`[neutrino.origin/param0]`, vars in other parameters get `[neutrino.origin/param-other]`.
```clojure
(all [pat-nodes pvars o-env]
     (build-fn-origin-env pat-nodes pvars o-env) <-
     (exist [p0-names]
            (extract-first-pat-names pat-nodes p0-names)
            (bind-fn-param-origins pvars p0-names [] o-env)))

(all [pat-nodes names] (extract-first-pat-names pat-nodes names ! "Invalid pat nodes" pat-nodes))
(all [p0 _ps names]
     (extract-first-pat-names [p0 & _ps] names) <-
     (extract-pat-var-names [p0] [] names))
(fact (extract-first-pat-names [] []))

(all [pvars p0-names o-in o-out]
     (bind-fn-param-origins pvars p0-names o-in o-out ! "Invalid pvars" pvars))
(all [v t _n rest p0-names o-in o-out]
     (bind-fn-param-origins [[v t _n] & rest] p0-names o-in o-out) <-
     (exist [st in-p0 tok-os o-mid]
            (type-ref-status t st)
            (sym-in-vec p0-names v in-p0)
            (fn-param-origin-list st in-p0 tok-os)
            (bind-var-origin v tok-os o-in o-mid)
            (bind-fn-param-origins rest p0-names o-mid o-out)))
(all [p0-names o-in] (bind-fn-param-origins [] p0-names o-in o-in))

(all [st in-p0 out] (fn-param-origin-list st in-p0 out ! "Invalid ref status" st))
(all [in-p0] (fn-param-origin-list :no-ref in-p0 []))
(all [in-p0 out] (fn-param-origin-list :concrete-ref in-p0 out) <- (param-origin-tok in-p0 out))
(all [in-p0 out] (fn-param-origin-list :poly-ref in-p0 out) <- (param-origin-tok in-p0 out))

(all [in-p0 out] (param-origin-tok in-p0 out ! "Invalid flag" in-p0))
(fact (param-origin-tok :yes [neutrino.origin/param0]))
(fact (param-origin-tok :no [neutrino.origin/param-other]))

```
Check whether an origin symbol is a synthetic parameter token (`:yes`/`:no`).
```clojure
(all [o res]
     (is-synthetic-origin o res) <-
     (exist [is-p0 is-po is-lp]
            (eq-sym o neutrino.origin/param0 is-p0)
            (eq-sym o neutrino.origin/param-other is-po)
            (eq-sym o neutrino.origin/lam-param is-lp)
            (or3-flag is-p0 is-po is-lp res)))

(all [a b c res] (or3-flag a b c res ! "Invalid flags" a b c))
(all [b c] (or3-flag :yes b c :yes))
(all [b c res] (or3-flag :no b c res) <- (or2-flag b c res))

(all [b c res] (or2-flag b c res ! "Invalid flags" b c))
(all [c] (or2-flag :yes c :yes))
(all [c] (or2-flag :no c c))

```
Verify every owner variable in `os` is still live (not in `c-in`).
```clojure
(all [os site ref-var c-in]
     (check-origins-live os site ref-var c-in ! "Invalid origins" os))
(all [o os site ref-var c-in]
     (check-origins-live [o & os] site ref-var c-in) <-
     (exist [is-syn]
            (is-synthetic-origin o is-syn)
            (check-one-origin-live is-syn o site ref-var c-in))
     (check-origins-live os site ref-var c-in))
(all [site ref-var c-in] (check-origins-live [] site ref-var c-in))

(all [is-syn o site ref-var c-in]
     (check-one-origin-live is-syn o site ref-var c-in ! "Invalid flag" is-syn))
(all [o site ref-var c-in] (check-one-origin-live :yes o site ref-var c-in))
(all [o site ref-var c-in]
     (check-one-origin-live :no o site ref-var c-in) <-
     (exist [prev]
            (lookup-consumed c-in o prev)
            (require-origin-not-consumed prev site ref-var o)))

(all [prev site ref-var o]
     (require-origin-not-consumed prev site ref-var o ! "Invalid lookup" prev))
(all [site ref-var o] (require-origin-not-consumed :no site ref-var o))
(all [prev-site site ref-var o]
     (require-origin-not-consumed [:yes prev-site] site ref-var o) <-
     (fail-dangling-ref site ref-var o prev-site))

(all [site ref-var o prev-site]
     (fail-dangling-ref site ref-var o prev-site
                        ! "Reference" ref-var "cannot be used after" o
                        "was consumed; previous use:" prev-site))

```
Verify every captured variable's borrow origins are still live in `c`.
```clojure
(all [caps o-env site c] (check-caps-origins-live caps o-env site c ! "Invalid caps" caps))
(all [v _t rest o-env site c]
     (check-caps-origins-live [[v _t] & rest] o-env site c) <-
     (exist [vo]
            (lookup-origins o-env v vo)
            (check-origins-live vo site v c))
     (check-caps-origins-live rest o-env site c))
(all [o-env site c] (check-caps-origins-live [] o-env site c))

```
Collect union of outer `origins` for all captured variables of a lambda.
```clojure
(all [caps o-env acc out] (collect-caps-origins caps o-env acc out ! "Invalid caps" caps))
(all [v _t rest o-env acc out]
     (collect-caps-origins [[v _t] & rest] o-env acc out) <-
     (exist [vo mid]
            (lookup-origins o-env v vo)
            (origin-union vo acc mid)
            (collect-caps-origins rest o-env mid out)))
(all [o-env acc] (collect-caps-origins [] o-env acc acc))

```
Verify none of the locally bound variables in `vars` (`[[v _t _n] ...]`)
appear in `os` (prevents returning a reference to a local variable).
```clojure
(all [vars os site] (check-no-var-in-origins vars os site ! "Invalid vars" vars))
(all [v _t _n rest os site]
     (check-no-var-in-origins [[v _t _n] & rest] os site) <-
     (exist [in]
            (sym-in-vec os v in)
            (require-local-not-escaped in site v))
     (check-no-var-in-origins rest os site))
(all [os site] (check-no-var-in-origins [] os site))

(all [in site v] (require-local-not-escaped in site v ! "Invalid flag" in))
(all [site v] (require-local-not-escaped :no site v))
(all [site v]
     (require-local-not-escaped :yes site v) <-
     (fail-local-ref-escape site v))

(all [site v]
     (fail-local-ref-escape site v
                            ! "Cannot return reference to local variable" v))

```
Verify returned origins at function/method exit according to `ret-policy`.
```clojure
(all [ret-policy ret-t body-o body-node]
     (check-fn-return-origins ret-policy ret-t body-o body-node) <-
     (exist [st]
            (type-ref-status ret-t st)
            (check-fn-ret-o-by-status st ret-policy body-o body-node)))

(all [st ret-policy body-o body-node]
     (check-fn-ret-o-by-status st ret-policy body-o body-node ! "Invalid ref status" st))
(all [ret-policy body-o body-node] (check-fn-ret-o-by-status :no-ref ret-policy body-o body-node))
(all [ret-policy body-o body-node]
     (check-fn-ret-o-by-status :concrete-ref ret-policy body-o body-node) <-
     (check-fn-ret-o-by-policy ret-policy body-o body-node))
(all [ret-policy body-o body-node]
     (check-fn-ret-o-by-status :poly-ref ret-policy body-o body-node) <-
     (check-fn-ret-o-by-policy ret-policy body-o body-node))

(all [policy body-o body-node]
     (check-fn-ret-o-by-policy policy body-o body-node ! "Invalid policy" policy))
(all [body-o body-node]
     (check-fn-ret-o-by-policy :arg0 body-o body-node) <-
     (check-all-origins-param0 body-o body-node))
(all [body-o body-node]
     (check-fn-ret-o-by-policy :union body-o body-node) <-
     (check-all-origins-any-param body-o body-node))

(all [os body-node] (check-all-origins-param0 os body-node ! "Invalid origins" os))
(all [o os body-node]
     (check-all-origins-param0 [o & os] body-node) <-
     (exist [is-p0 is-po]
            (eq-sym o neutrino.origin/param0 is-p0)
            (eq-sym o neutrino.origin/param-other is-po)
            (require-origin-is-param0 is-p0 is-po body-node o))
     (check-all-origins-param0 os body-node))
(all [body-node] (check-all-origins-param0 [] body-node))

(all [is-p0 is-po body-node o]
     (require-origin-is-param0 is-p0 is-po body-node o ! "Invalid flags" is-p0 is-po))
(all [is-po body-node o] (require-origin-is-param0 :yes is-po body-node o))
(all [is-po body-node o]
     (require-origin-is-param0 :no is-po body-node o) <-
     (fail-non-param0-kind is-po body-node o))

(all [is-po body-node o] (fail-non-param0-kind is-po body-node o ! "Invalid flag" is-po))
(all [body-node o]
     (fail-non-param0-kind :yes body-node o) <-
     (fail-ret-non-param0 body-node))
(all [body-node o]
     (fail-non-param0-kind :no body-node o) <-
     (fail-local-ref-escape body-node o))

(all [body-node]
     (fail-ret-non-param0 body-node
                          ! "Returned reference in" body-node
                          "must originate from the first parameter, not another parameter"))

(all [os body-node] (check-all-origins-any-param os body-node ! "Invalid origins" os))
(all [o os body-node]
     (check-all-origins-any-param [o & os] body-node) <-
     (exist [is-syn]
            (is-synthetic-origin o is-syn)
            (require-origin-is-param is-syn body-node o))
     (check-all-origins-any-param os body-node))
(all [body-node] (check-all-origins-any-param [] body-node))

(all [is-syn body-node o] (require-origin-is-param is-syn body-node o ! "Invalid flag" is-syn))
(all [body-node o] (require-origin-is-param :yes body-node o))
(all [body-node o]
     (require-origin-is-param :no body-node o) <-
     (fail-local-ref-escape body-node o))

```
Entry point for checking a function / method body (linearity + borrow origins).
```clojure
(all [pat-nodes pvars ret-t ret-policy body-node body-lin]
     (lin-check-fn-scope pat-nodes pvars ret-t ret-policy body-node body-lin) <-
     (exist [o-env c-out body-o]
            (build-fn-origin-env pat-nodes pvars o-env)
            (lin-check body-lin o-env [] c-out body-o)
            (lin-check-all-used pvars c-out)
            (check-fn-return-origins ret-policy ret-t body-o body-node)))

```
Entry point for checking a top-level `assert` expression.
```clojure
(all [body-lin]
     (lin-check-assert-scope body-lin) <-
     (exist [c-out _body-o]
            (lin-check body-lin [] [] c-out _body-o)))

```
Verify every non-basic variable in `vars` was consumed in `c-out`, and attach
resolved LSP `var-ref` decorations to every binding site ident node.
```clojure
(all [vars c-out] (lin-check-all-used vars c-out ! "Invalid scope vars" vars))
(all [v t node vs c-out]
     (lin-check-all-used [[v t node] & vs] c-out) <-
     (decorate-var-ref node t)
     (exist [is-b]
            (basic-type-kind t is-b)
            (lin-check-used-one is-b v t c-out))
     (lin-check-all-used vs c-out))
(all [c-out] (lin-check-all-used [] c-out))

(all [is-b v t c-out] (lin-check-used-one is-b v t c-out ! "Invalid flag" is-b))
(all [v t c-out] (lin-check-used-one :yes v t c-out))
(all [v t c-out]
     (lin-check-used-one :no v t c-out) <-
     (exist [found]
            (lookup-consumed c-out v found)
            (require-var-used found v t)))

```
Direct state-threading evaluator: `(lin-check lin-node o-env c-in c-out expr-origins)`.
```clojure
(all [node o-env c-in c-out out-o] (lin-check node o-env c-in c-out out-o ! "Invalid lin-node" node))

(all [o-env c] (lin-check [:lin-lit] o-env c c []))

(all [inner res-t o-env c-in c-out out-o]
     (lin-check [:lin-deref inner res-t] o-env c-in c-out out-o) <-
     (exist [inner-o st]
            (lin-check inner o-env c-in c-out inner-o)
            (type-ref-status res-t st)
            (select-origins-by-status st inner-o out-o)))

```
Consume a single variable `v` of type `t` at `site`.
```clojure
(all [site v t c-in c-out]
     (lin-consume-var site v t c-in c-out) <-
     (exist [is-b]
            (basic-type-kind t is-b)
            (lin-consume-if-linear is-b site v t c-in c-out)))

(all [is-b site v t c-in c-out]
     (lin-consume-if-linear is-b site v t c-in c-out ! "Invalid flag" is-b))
(all [site v t c] (lin-consume-if-linear :yes site v t c c))
(all [site v t c-in c-out]
     (lin-consume-if-linear :no site v t c-in c-out) <-
     (exist [ro prev]
            (captured-readonly v ro)
            (check-not-readonly ro v t)
            (lookup-consumed c-in v prev)
            (lin-record-consume prev site v t c-in c-out)))

(all [ro v t] (check-not-readonly ro v t ! "Invalid readonly flag" ro))
(all [v t] (check-not-readonly :no v t))
(all [v t]
     (check-not-readonly :yes v t) <-
     (exist [ts]
            (fmt-type t ts)
            (= :no :yes ! "Cannot consume captured variable" v "of non-basic type" ts
               "inside invoke-many (~>) lambda")))

(all [prev site v t c-in c-out]
     (lin-record-consume prev site v t c-in c-out ! "Invalid lookup result" prev))
(all [site v t c-in]
     (lin-record-consume :no site v t c-in [[v t site] & c-in]))
(all [prev-site site v t c-in c-out]
     (lin-record-consume [:yes prev-site] site v t c-in c-out) <-
     (trigger-double-use prev-site site v t))

```
Direct variable use/consumption `[:lin-var site v t]`:
```clojure
(all [site v t o-env c-in c-out out-o]
     (lin-check [:lin-var site v t] o-env c-in c-out out-o) <-
     (decorate-var-ref site t)
     (exist [vo st]
            (lookup-origins o-env v vo)
            (check-origins-live vo site v c-in)
            (lin-consume-var site v t c-in c-out)
            (type-ref-status t st)
            (select-origins-by-status st vo out-o)))

```
Standalone reference expression `[:lin-ref site v t]`:
```clojure
(all [site v t o-env c out-o]
     (lin-check [:lin-ref site v t] o-env c c out-o) <-
     (decorate-var-ref site t)
     (lin-check-borrow-ok v t c)
     (exist [vo]
            (lookup-origins o-env v vo)
            (check-origins-live vo site v c)
            (origin-add v vo out-o)))

(all [v t c]
     (lin-check-borrow-ok v t c) <-
     (exist [is-b]
            (basic-type-kind t is-b)
            (lin-check-borrow-if-linear is-b v t c)))

(all [is-b v t c] (lin-check-borrow-if-linear is-b v t c ! "Invalid flag" is-b))
(all [v t c] (lin-check-borrow-if-linear :yes v t c))
(all [v t c]
     (lin-check-borrow-if-linear :no v t c) <-
     (exist [prev]
            (lookup-consumed c v prev)
            (check-not-consumed-for-borrow prev v t)))

(all [prev v t] (check-not-consumed-for-borrow prev v t ! "Invalid prev state" prev))
(all [v t] (check-not-consumed-for-borrow :no v t))
(all [site v t]
     (check-not-consumed-for-borrow [:yes site] v t) <-
     (exist [ts]
            (fmt-type t ts)
            (= :no :yes ! "Variable" v "of non-basic type" ts
               "cannot be borrowed after being consumed; previous use:" site)))

```
Three-phase call/operator step `[:lin-step step-site policy ret-t args]`:
1. Evaluate all nested sub-expressions left-to-right, collecting direct
   borrows, direct consumes, step-borrowed origins, `arg0-o`, and `all-o`.
2. Check all direct borrows and step-borrowed origins are live in `c-mid`,
   and no directly consumed variable is also borrowed in this step.
3. Consume all direct `v` arguments with `site = step-site`, and compute
   the result's `out-o` from `policy` and `ret-t`.
```clojure
(all [step-site policy ret-t args o-env c-in c-out out-o]
     (lin-check [:lin-step step-site policy ret-t args] o-env c-in c-out out-o) <-
     (exist [c-mid borrows consumes step-bo arg0-o all-o st]
            (eval-step-args args :yes o-env c-in c-mid borrows consumes step-bo arg0-o all-o)
            (check-step-borrows borrows o-env c-mid)
            (check-origins-live step-bo step-site step-site c-mid)
            (check-consumes-not-borrowed consumes borrows step-bo)
            (lin-consume-step-list consumes step-site c-mid c-out)
            (type-ref-status ret-t st)
            (compute-step-out-origins st policy arg0-o all-o out-o)))

(all [st policy arg0-o all-o out-o]
     (compute-step-out-origins st policy arg0-o all-o out-o ! "Invalid ref status" st))
(all [policy arg0-o all-o] (compute-step-out-origins :no-ref policy arg0-o all-o []))
(all [policy arg0-o all-o out-o]
     (compute-step-out-origins :concrete-ref policy arg0-o all-o out-o) <-
     (pick-policy-origins policy arg0-o all-o out-o))
(all [policy arg0-o all-o out-o]
     (compute-step-out-origins :poly-ref policy arg0-o all-o out-o) <-
     (pick-policy-origins policy arg0-o all-o out-o))

(all [policy arg0-o all-o out-o] (pick-policy-origins policy arg0-o all-o out-o ! "Invalid policy" policy))
(all [arg0-o all-o] (pick-policy-origins :arg0 arg0-o all-o arg0-o))
(all [arg0-o all-o] (pick-policy-origins :union arg0-o all-o all-o))

(all [args is-first o-env c-in c-out borrows consumes step-bo arg0-o all-o]
     (eval-step-args args is-first o-env c-in c-out borrows consumes step-bo arg0-o all-o
                     ! "Invalid step args" args))
(all [a as is-first o-env c-in c-out borrows consumes step-bo arg0-o all-o]
     (eval-step-args [a & as] is-first o-env c-in c-out borrows consumes step-bo arg0-o all-o) <-
     (exist [c-mid a-o r-bor r-con r-bo r-arg0 r-all]
            (eval-one-step-arg a o-env c-in c-mid a-o borrows r-bor consumes r-con)
            (eval-step-args as :no o-env c-mid c-out r-bor r-con r-bo r-arg0 r-all)
            (origin-union a-o r-bo step-bo)
            (origin-union a-o r-all all-o)
            (pick-first-arg-o is-first a-o r-arg0 arg0-o)))
(all [is-first o-env c] (eval-step-args [] is-first o-env c c [] [] [] [] []))

(all [is-first a-o r-arg0 out] (pick-first-arg-o is-first a-o r-arg0 out ! "Invalid flag" is-first))
(all [a-o r-arg0] (pick-first-arg-o :yes a-o r-arg0 a-o))
(all [a-o r-arg0] (pick-first-arg-o :no a-o r-arg0 r-arg0))

(all [a o-env c-in c-out a-o bor-out bor-rest con-out con-rest]
     (eval-one-step-arg a o-env c-in c-out a-o bor-rest bor-rest con-rest con-rest) <-
     (lin-check a o-env c-in c-out a-o))
(all [o-env c bor-rest con-rest]
     (eval-one-step-arg [:lin-lit] o-env c c [] bor-rest bor-rest con-rest con-rest))
(all [site v t o-env c a-o bor-rest con-rest]
     (eval-one-step-arg [:lin-ref site v t] o-env c c a-o [[v t site] & bor-rest] bor-rest con-rest con-rest) <-
     (exist [vo]
            (lookup-origins o-env v vo)
            (origin-add v vo a-o)))
(all [site v t o-env c a-o bor-rest con-rest]
     (eval-one-step-arg [:lin-var site v t] o-env c c a-o bor-rest bor-rest [[v t site] & con-rest] con-rest) <-
     (exist [vo st]
            (lookup-origins o-env v vo)
            (type-ref-status t st)
            (select-origins-by-status st vo a-o)))

(all [borrows o-env c] (check-step-borrows borrows o-env c ! "Invalid borrows" borrows))
(all [v t site bs o-env c]
     (check-step-borrows [[v t site] & bs] o-env c) <-
     (decorate-var-ref site t)
     (lin-check-borrow-ok v t c)
     (exist [vo]
            (lookup-origins o-env v vo)
            (check-origins-live vo site v c))
     (check-step-borrows bs o-env c))
(all [o-env c] (check-step-borrows [] o-env c))

(all [consumes borrows step-bo]
     (check-consumes-not-borrowed consumes borrows step-bo ! "Invalid consumes" consumes))
(all [v t _site cs borrows step-bo]
     (check-consumes-not-borrowed [[v t _site] & cs] borrows step-bo) <-
     (exist [is-b]
            (basic-type-kind t is-b)
            (check-consume-clash is-b v borrows step-bo))
     (check-consumes-not-borrowed cs borrows step-bo))
(all [borrows step-bo] (check-consumes-not-borrowed [] borrows step-bo))

(all [is-b v borrows step-bo] (check-consume-clash is-b v borrows step-bo ! "Invalid flag" is-b))
(all [v borrows step-bo] (check-consume-clash :yes v borrows step-bo))
(all [v borrows step-bo]
     (check-consume-clash :no v borrows step-bo) <-
     (exist [b1 b2]
            (var-in-triples borrows v b1)
            (sym-in-vec step-bo v b2)
            (= b1 :no ! "Attempt to both consume and lend variable" v "in a single step")
            (= b2 :no ! "Attempt to both consume and lend variable" v "in a single step")))

(all [consumes step-site c-in c-out]
     (lin-consume-step-list consumes step-site c-in c-out ! "Invalid consumes" consumes))
(all [v t vs cs step-site c-in c-out]
     (lin-consume-step-list [[v t vs] & cs] step-site c-in c-out) <-
     (decorate-var-ref vs t)
     (exist [c-mid]
            (lin-consume-var step-site v t c-in c-mid)
            (lin-consume-step-list cs step-site c-mid c-out)))
(all [step-site c] (lin-consume-step-list [] step-site c c))

(all [consumes step-site c-in c-out]
     (lin-consume-list consumes step-site c-in c-out ! "Invalid consumes" consumes))
(all [v t _vs cs step-site c-in c-out]
     (lin-consume-list [[v t _vs] & cs] step-site c-in c-out) <-
     (exist [c-mid]
            (lin-consume-var step-site v t c-in c-mid)
            (lin-consume-list cs step-site c-mid c-out)))
(all [step-site c] (lin-consume-list [] step-site c c))

```
Branching (`case` and `if`): evaluate scrutinee once, check every branch
independently against `c-mid`, verify branch-local linear vars are used,
verify no branch-local var escapes in returned origins, and verify all
branches consume the exact same set of outer linear variables.
```clojure
(all [scrut-lin branches res-t o-env c-in c-out out-o]
     (lin-check [:lin-case scrut-lin branches res-t] o-env c-in c-out out-o) <-
     (exist [c-mid scrut-o br-o st]
            (lin-check scrut-lin o-env c-in c-mid scrut-o)
            (lin-check-branches branches o-env scrut-o c-mid c-out br-o)
            (type-ref-status res-t st)
            (select-origins-by-status st br-o out-o)))

(all [bs o-env scrut-o c-mid c-out out-o]
     (lin-check-branches bs o-env scrut-o c-mid c-out out-o ! "Invalid branches" bs))
(all [ref-site bvars body-lin bs o-env scrut-o c-mid c-out out-o]
     (lin-check-branches [[ref-site bvars body-lin] & bs] o-env scrut-o c-mid c-out out-o) <-
     (exist [o1 o-rest]
            (lin-check-one-branch ref-site bvars body-lin o-env scrut-o c-mid c-out o1)
            (lin-check-rest-branches bs o-env scrut-o c-mid ref-site c-out o1 out-o)))
(all [o-env scrut-o c-mid] (lin-check-branches [] o-env scrut-o c-mid c-mid []))

(all [br-site bvars body-lin o-env scrut-o c-mid c-outer br-o]
     (lin-check-one-branch br-site bvars body-lin o-env scrut-o c-mid c-outer br-o) <-
     (exist [c-shadowed c-visible br-o-env c-br c-br-outer]
            (split-consumed-by-vars c-mid bvars c-shadowed c-visible)
            (bind-vars-origins bvars scrut-o o-env br-o-env)
            (frame
             (given (clear-readonly-vars bvars)
                    (lin-check body-lin br-o-env c-visible c-br br-o)
                    (lin-check-all-used bvars c-br)
                    (check-no-var-in-origins bvars br-o br-site)
                    (strip-bound-vars c-br bvars c-br-outer)))
            (vec-concat c-shadowed c-br-outer c-outer)))

(all [bs o-env scrut-o c-mid ref-site c-ref acc-o out-o]
     (lin-check-rest-branches bs o-env scrut-o c-mid ref-site c-ref acc-o out-o ! "Invalid branches" bs))
(all [br-site bvars body-lin bs o-env scrut-o c-mid ref-site c-ref acc-o out-o]
     (lin-check-rest-branches [[br-site bvars body-lin] & bs] o-env scrut-o c-mid ref-site c-ref acc-o out-o) <-
     (exist [c-outer br-o next-o]
            (lin-check-one-branch br-site bvars body-lin o-env scrut-o c-mid c-outer br-o)
            (check-consumed-subset c-ref c-outer br-site)
            (check-consumed-subset c-outer c-ref ref-site)
            (origin-union br-o acc-o next-o)
            (lin-check-rest-branches bs o-env scrut-o c-mid ref-site c-ref next-o out-o)))
(all [o-env scrut-o c-mid ref-site c-ref acc-o]
     (lin-check-rest-branches [] o-env scrut-o c-mid ref-site c-ref acc-o acc-o))

```
Direct bind-step linearity check `[:lin-bind site rhs-lin caps pvars body-lin res-t]`:
avoids wrapping in `[:lin-step ... [:lin-lambda-once ...]]` to keep stack shallow.
```clojure
(all [site rhs-lin caps pvars body-lin res-t o-env c-in c-out out-o]
     (lin-check [:lin-bind site rhs-lin caps pvars body-lin res-t] o-env c-in c-out out-o) <-
     (exist [c-mid rhs-o cap-triples all-vars body-o-env c-body body-o st]
            (lin-check rhs-lin o-env c-in c-mid rhs-o)
            (check-caps-origins-live caps o-env site c-mid)
            (caps-to-triples caps site cap-triples)
            (vec-concat cap-triples pvars all-vars)
            (bind-vars-origins pvars rhs-o o-env body-o-env)
            (frame
             (given (clear-readonly-vars all-vars)
                    (lin-check body-lin body-o-env [] c-body body-o)
                    (lin-check-all-used all-vars c-body)))
            (check-no-var-in-origins pvars body-o site)
            (lin-consume-list cap-triples site c-mid c-out)
            (type-ref-status res-t st)
            (select-origins-by-status st body-o out-o)))

```
Invoke-once lambda `[:lin-lambda-once site caps pvars body-lin body-t]`:
1. Check captured vars' origins are live in `c-in`.
2. Check the lambda body in a fresh `[]` consumed log where BOTH `caps` and
   `pvars` must be used linearly (and none are `captured-readonly`), and no
   lambda-local parameter or captured variable itself escapes in `body-o`.
3. Consume captured non-basic vars in the outer scope; the closure value
   inherits the outer `origins` of its captured variables.
```clojure
(all [site caps pvars body-lin body-t o-env c-in c-out out-o]
     (lin-check [:lin-lambda-once site caps pvars body-lin body-t] o-env c-in c-out out-o) <-
     (exist [cap-triples all-vars body-o-env c-body body-o]
            (check-caps-origins-live caps o-env site c-in)
            (caps-to-triples caps site cap-triples)
            (vec-concat cap-triples pvars all-vars)
            (bind-vars-origins pvars [neutrino.origin/lam-param] o-env body-o-env)
            (frame
             (given (clear-readonly-vars all-vars)
                    (lin-check body-lin body-o-env [] c-body body-o)
                    (lin-check-all-used all-vars c-body)))
            (check-lambda-return-origins body-t body-o pvars cap-triples site)
            (lin-consume-list cap-triples site c-in c-out)
            (collect-caps-origins caps o-env [] out-o)))

```
Invoke-many lambda `[:lin-lambda-many site caps pvars body-lin body-t]`:
```clojure
(all [site caps pvars body-lin body-t o-env c-in c-out out-o]
     (lin-check [:lin-lambda-many site caps pvars body-lin body-t] o-env c-in c-out out-o) <-
     (exist [cap-triples body-o-env c-body body-o]
            (check-caps-origins-live caps o-env site c-in)
            (caps-to-triples caps site cap-triples)
            (bind-vars-origins pvars [neutrino.origin/lam-param] o-env body-o-env)
            (frame
             (given (mark-readonly-caps caps)
                    (given (clear-readonly-vars pvars)
                           (lin-check body-lin body-o-env [] c-body body-o)
                           (lin-check-all-used pvars c-body))))
            (check-lambda-return-origins body-t body-o pvars cap-triples site)
            (lin-consume-list cap-triples site c-in c-out)
            (collect-caps-origins caps o-env [] out-o)))

(all [body-t body-o pvars cap-triples site]
     (check-lambda-return-origins body-t body-o pvars cap-triples site) <-
     (exist [st]
            (type-ref-status body-t st)
            (check-lam-ret-o-by-status st body-o pvars cap-triples site)))
(all [st body-o pvars cap-triples site]
     (check-lam-ret-o-by-status st body-o pvars cap-triples site ! "Invalid ref status" st))
(all [body-o pvars cap-triples site] (check-lam-ret-o-by-status :no-ref body-o pvars cap-triples site))
(all [body-o pvars cap-triples site]
     (check-lam-ret-o-by-status :concrete-ref body-o pvars cap-triples site) <-
     (check-no-var-in-origins pvars body-o site)
     (check-no-var-in-origins cap-triples body-o site))
(all [body-o pvars cap-triples site]
     (check-lam-ret-o-by-status :poly-ref body-o pvars cap-triples site) <-
     (check-no-var-in-origins pvars body-o site)
     (check-no-var-in-origins cap-triples body-o site))

(all [caps site triples] (caps-to-triples caps site triples ! "Invalid captures" caps))
(all [v t caps site rest]
     (caps-to-triples [[v t] & caps] site [[v t site] & rest]) <-
     (caps-to-triples caps site rest))
(all [site] (caps-to-triples [] site []))

(all [caps] (mark-readonly-caps caps) =>)
(all [v t caps
      is-b]
     (mark-readonly-caps [[v t] & caps]) =>
     (assert! (basic-type-kind t is-b))
     (maybe-mark-readonly is-b v)
     (mark-readonly-caps caps))

(all [is-b v] (maybe-mark-readonly is-b v) =>)
(all [v]
     (maybe-mark-readonly :no v) =>
     (fact (captured-readonly v :yes)))

(all [vars] (clear-readonly-vars vars) =>)
(all [v _t _n vars]
     (clear-readonly-vars [[v _t _n] & vars]) =>
     (fact (captured-readonly v :no))
     (clear-readonly-vars vars))

```
## D0 Compilation Hooks

```clojure
(all [fn-key pat-nodes body gvars ptypes ret _cs]
     (register-d0-declared-fn fn-key pat-nodes body) =>
     (assert! (fn-decl-template fn-key gvars ptypes ret _cs))
     (fact (d0-meta fn-key [:user-fn gvars ptypes ret pat-nodes body])))

(all [head-cs mkey mname arity ptypes ret extra]
     (register-d0-class-method head-cs mkey mname arity ptypes ret extra) =>)
(all [cpred gself gcparams _super mkey mname arity ptypes ret extra mname-str]
     (register-d0-class-method [[cpred gself gcparams] & _super] mkey mname arity ptypes ret extra) =>
     (assert! (symbol-name mname mname-str))
     (fact (d0-meta mkey [:class-method cpred mname-str arity gself gcparams ptypes ret extra])))

(all [head cpred mname-str arity dkey]
     (d0-make-inst-dkey head cpred mname-str arity dkey ! "Invalid instance head" head))
(all [ctor targs cpred mname-str arity dkey]
     (d0-make-inst-dkey [ctor & targs] cpred mname-str arity dkey) <-
     (exist [ctor-str ctor-arity]
            (symbol-name ctor ctor-str)
            (length targs ctor-arity)
            (symbolize cpred [ctor-str ctor-arity mname-str arity] dkey)))

(all [minfo cpred inst-gvars canon-head canon-aux canon-cs]
     (register-d0-inst-methods minfo cpred inst-gvars canon-head canon-aux canon-cs) =>)
(all [_cp mdefs methods ictx cpred inst-gvars canon-head canon-aux canon-cs]
     (register-d0-inst-methods [:minfo _cp mdefs methods ictx] cpred inst-gvars canon-head canon-aux canon-cs) =>
     (register-d0-inst-loop mdefs methods [cpred inst-gvars canon-head canon-aux canon-cs ictx]))

(all [mdefs decls ctx] (register-d0-inst-loop mdefs decls ctx) =>)
(all [mdef mdefs decl decls ctx pack]
     (register-d0-inst-loop [mdef & mdefs] [decl & decls] ctx) =>
     (assert! (d0-prepare-inst-method ctx mdef decl pack))
     (emit-d0-inst-method pack)
     (register-d0-inst-loop mdefs decls ctx))

(all [ctx mdef decl pack] (d0-prepare-inst-method ctx mdef decl pack ! "Invalid inst method" mdef))
(all [cpred inst-gvars canon-head canon-aux canon-cs self-v cparams _rh _ra _rcs
      _dn mrest decl-name decl-arity decl-ptypes decl-ret _dmcs extra-vars pack]
     (d0-prepare-inst-method [cpred inst-gvars canon-head canon-aux canon-cs [self-v cparams _rh _ra _rcs]]
                             [:method_def _dn & mrest]
                             [decl-name decl-arity decl-ptypes decl-ret _dmcs extra-vars]
                             pack) <-
     (exist [pat-nodes body mname-str dkey inst-rigids extra-rigids all-vars all-rigids
             src-params dst-params m-ptypes m-ret]
            (parse-def-rest mrest pat-nodes body)
            (symbol-name decl-name mname-str)
            (d0-make-inst-dkey canon-head cpred mname-str decl-arity dkey)
            (gen-to-rigid-syms inst-gvars inst-rigids)
            (gen-to-mrigid-syms extra-vars extra-rigids)
            (vec-concat inst-gvars extra-vars all-vars)
            (vec-concat inst-rigids extra-rigids all-rigids)
            (vec-concat [self-v] cparams src-params)
            (vec-concat [canon-head] canon-aux dst-params)
            (replace-meta src-params
                          [src-params decl-ptypes decl-ret]
                          [dst-params m-ptypes m-ret])
            (= pack [dkey all-vars canon-head canon-aux canon-cs all-rigids m-ptypes m-ret pat-nodes body])))

(all [pack] (emit-d0-inst-method pack) =>)
(all [dkey all-vars canon-head canon-aux canon-cs all-rigids m-ptypes m-ret pat-nodes body]
     (emit-d0-inst-method [dkey all-vars canon-head canon-aux canon-cs all-rigids m-ptypes m-ret pat-nodes body]) =>
     (with-meta [$dkey dkey $vars all-vars $head canon-head $aux canon-aux $cs canon-cs
                 $rigids all-rigids $ptypes m-ptypes $ret m-ret $pats pat-nodes $body body]
       (all $vars
            (d0-inst-method $dkey $head $aux
                            [:ok $rigids $vars $ptypes $ret $pats $body]) <-
            (check-constraints $cs))))

```
## Self-Tests
Quick smoke tests validating core utilities and built-in type-class instances
directly when running `y0_test/neutrino.y0`.

```clojure
(assert
 (eq-sym foo foo :yes)
 (eq-sym foo bar :no)
 (vec-concat [1 2] [3 4] [1 2 3 4])
 (basic-type-kind [neutrino.builtin/int64] :yes)
 (basic-type-kind [neutrino.builtin/string] :no)
 (basic-type-kind [neutrino.builtin/ref [neutrino.builtin/string]] :yes)
 (neutrino.cls/delete [neutrino.builtin/int64] [])
 (neutrino.cls/delete [neutrino.builtin/string] [])
 (neutrino.cls/delete [neutrino.builtin/ref [neutrino.builtin/io]] [])
 (neutrino.cls/delete [neutrino.builtin/io] [] ! "Type" neutrino.fmt/io "is not an instance of class delete")
 (neutrino.cls/eq [neutrino.builtin/ref [neutrino.builtin/string]] [])
 (neutrino.cls/eq [neutrino.builtin/list [neutrino.builtin/int64]] [])
 (neutrino.cls/fn-once [neutrino.builtin/fn-once [neutrino.builtin/int64] [neutrino.builtin/int64] [] []]
                       [[neutrino.builtin/int64] [neutrino.builtin/int64]]))
```

