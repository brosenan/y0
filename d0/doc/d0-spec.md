# `D0` A Language for Defining Dynamic Semantics

This is a language spec for the `D0` language, a language for defining the
_dynamic semantics_ of programming languages.

Language: `d0`

## Traits

The basic unit of declaration in `D0` is a _trait_. Traits in `D0` take their
idea from their namesakes in Rust (and type-classes in Haskell), but apply
strictly to parse-trees. A `D0` trait corresponds to a $y_0$ predicate, but
while $y_0$ is about determining whether a given (sub)tree is accepted by a
given predicate, `D0` is about giving these predicate meaning in the form of
methods that need to be implemented for this tree. This means that if the $y_0$
definition of a language accepts a certain tree as matching predicate $x$, `D0`
may define trait $x$, with methods that need to be implemented for every tree
that matches predicate $x$. This way, each valid tree is guaranteed to provide a
valid implementation of these methods, and hence have a way to execute the
underlying program.

Traits are defined using the `deftrait` definition. The following is a minimal
definition of a trait.

```clojure
(ns example)

(deftrait simple-trait [])
```
```status
Success
```

A trait name must be a symbol.

```clojure
(ns example)

(deftrait "bad-name" [])
```
```status
ERROR: A trait name must be a symbol, but bad-name is given in (deftrait "bad-name" [])
```

A trait name must only use lowercase letters, digits and dashes.

```clojure
(ns example)

(deftrait Bad-name [])
```
```status
ERROR: Invalid trait name Bad-name . A trait name should only use lower-case letters, digits and dashes in (deftrait Bad-name [])
```

The argument list in a trait definition must include symbols, as placeholders
for arguments of $y_0$ predicates, such as the type for an expression.

```clojure
(ns example)

(deftrait my-trait [arg1 Arg2 +arg3])
```
```status
Success
```

```clojure
(ns example)

(deftrait my-trait [arg1 42 +arg3])
```
```status
ERROR: 42 is not a valid trait parameter. Symbol expected in (deftrait my-trait [arg1 ...])
```

The trait parameters can be followed by declarations. We will cover the possible
declarations in the following subsections, but below is an example of an invalid
one:

```clojure
(ns example)

(deftrait my-trait [arg1 Arg2 +arg3]
  (some-invalid-decl))
```
```status
ERROR: invalid trait declaration (some-invalid-decl) in (deftrait my-trait [arg1 ...] ...)
```

### Associated Type Declarations

Associated types are types that are declared by a trait and are then defined for
each instance of the trait. `D0` traits can declare these using `decltype`
declarations.

```clojure
(ns example)

(deftrait my-trait [some params]
  (decltype MyAssociatedType))
```
```status
Success
```

The name of the declared type must be a valid type name, Starting with an
upper-case letter, consisting only of upper and lower-case letters and digits.

```clojure
(ns example)

(deftrait my-trait [some params]
  (decltype badTypeName))
```
```status
ERROR: Invalid type name  badTypeName . A type name should start with an upper-case letter, followed by lower and upper case letters and digits in (deftrait my-trait [some ...] ...)
```

### Method Declarations

Traits can define methods. Methods are functions that operate on a parse-tree
node and possibly additional arguments, and is implemented differently for
different types of nodes, thus implementing the semantics of the language.

Method are declared using the `declmethod` declaration, providing the name, an
argument list and a return type.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod my-method [] Int64))
```
```status
Success
```

The return type must a valid type.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod my-method [] not-a-type))
```
```status
ERROR: not-a-type is not a declared type in (deftrait my-trait [] ...)
```

The same applies to all the parameters, if declared.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod my-method [Int64 not-a-type] Int64))
```
```status
ERROR: not-a-type is not a declared type in (deftrait my-trait [] ...)
```

### Associated Types used in Method Declarations

This is where trait definitions become interesting. In addition to primitive
types such as `Int64`, method declerations can also use associated types from
other (previously-defined) classes.

Consider for example a language with expressions. Each expression has a type.
The type `t` will be a trait-parameter of the `expr` trait. `t` is expected
to be a `type`, even though this is implicit in `D0`. The `type` trait declares
a `RunType` associated type, which stands for the `D0` equivalent (the actual
type at runtime) for `t`. This will be the return type from `expr`'s only
method: `eval`.

```clojure
(ns example)

(deftrait type []
  (decltype RunType))

(deftrait expr [t]
  (declmethod eval [] (RunType t)))
```
```status
Success
```

The argument to an associated type must be a parse-tree node. In the context of
a trait definition, the only place to find such nodes is the list of trait
parameters.

```clojure
(ns example)

(deftrait type []
  (decltype RunType))

(deftrait expr [t]
  (declmethod eval [] (RunType anything-other-than-t)))
```
```status
ERROR: anything-other-than-t does not represent a parse-tree node in this context in (deftrait expr [t] ...)
```

### Constant Declarations

In addition to methods and associated types, a trait can also declare constants.
Each instance will then assign a value to each such declaration.

Declaring a constant is done via a `declconst` form.

```clojure
(ns example)

(deftrait type []
  (declconst c))
```
```status
Success
```

The name must be a symbol.

```clojure
(ns example)

(deftrait type []
  (declconst 42))
```
```status
ERROR: Invalid constant name. 42 is not a symbol in (deftrait type [] ...)
```

## Implementations

Each trait can have multiple _implementation blocks_, defining the declared
types and functions for a given parse-tree node pattern.

An implementation block is defined using the `impl` symbol. A minimal definition
looks like this:

```clojure
(ns example)

(deftrait my-trait [])

(impl [] (my-trait) :foo)
```
```status
Success
```

The trait must be a defined trait.

```clojure
(ns example)

(impl [] (my-trait) :foo)
```
```status
ERROR: (my-trait) is not a trait in (impl [] (my-trait) ...)
```

The trait pattern used in a `impl` block consists of a name of a defined trait,
followed by placeholders for each parameters. The placeholders must be variables
defined in the free-variables list provided before the trait pattern.

```clojure
(ns example)

(deftrait my-trait [a b])

(impl [x y] (my-trait x y) :foo)
```
```status
Success
```

The number of placeholders much match the number of parameters in the trait.

```clojure
(ns example)

(deftrait my-trait [a b])

(impl [x] (my-trait x) :foo)
```
```status
ERROR: Too few arguments given to trait my-trait . Missing arguments for [b] in (impl [x] (my-trait ...) ...)
```

```clojure
(ns example)

(deftrait my-trait [a b])

(impl [x y z] (my-trait x y z) :foo)
```
```status
ERROR: Too many arguments given to trait my-trait . (z) are extra in (impl [x ...] (my-trait ...) ...)
```

Each trait argument must be a free variable, meaning it must be declared in the
free variable list at the beginning of the block.

```clojure
(ns example)

(deftrait my-trait [a b])

(impl [x y] (my-trait x y') :foo)
```
```status
ERROR: y' is not a free variable in (impl [x ...] (my-trait ...) ...)
```

### Tree Node Pattern

The third element in an `impl` block is a tree-node pattern. This pattern is
meant to match a node in the parse-tree of a program to which this `impl` block
applies.

The pattern we have seen in previous example consists of a keyword (`:foo`). Not
any s-expression would count as a valid pattern. For example, a value, such as a
number or a string would not.

```clojure
(ns example)

(deftrait my-trait [])

(impl [] (my-trait) 42)
```
```status
ERROR: :int is not a valid tree-node pattern given 42 in (impl [] (my-trait) ...)
```

In addition to keywords, patterns can also be symbols.

```clojure
(ns example)

(deftrait my-trait [])

(impl [] (my-trait) some-symbol)
```
```status
Success
```

If a bare symbol pattern is listed in the free-variables list, it acts as a
wildcard matching any tree node and binds that variable as a tree-node in the
body of the `impl` block.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] String))

(impl [v] (my-trait) v
  (defmethod foo [] (literal v)))
```
```status
Success
```

#### Complex Patterns

Patterns can consist of vectors (`[]`) or lists (`()`). For each, they can be
either _forms_, if the first element is a symbol (that is not a free variable)
or a keyword.

The following example shows valid patters.

```clojure
(ns example)

(deftrait my-trait [])

(impl [a b] (my-trait) (some-symbol a b))
(impl [x y z] (my-trait) [some-symbol x y z])
(impl [] (my-trait) ())
(impl [] (my-trait) [])
(impl [a b] (my-trait) (a b))
(impl [x y z] (my-trait) [x y z])
```
```status
Success
```

Other than the first element, which may or may not be a free variable, all other
elements must be free variables.

```clojure
(ns example)

(deftrait my-trait [])

(impl [a b] (my-trait) (some-symbol a b'))
```
```status
ERROR: b' is not a free variable in (impl [a ...] (my-trait) ...)
```

```clojure
(ns example)

(deftrait my-trait [])

(impl [a b] (my-trait) [some-symbol a b'])
```
```status
ERROR: b' is not a free variable in (impl [a ...] (my-trait) ...)
```

The first element must be a symbol (free variable or not), or a keyword.

```clojure
(ns example)

(deftrait my-trait [])

(impl [a] (my-trait) (a))
(impl [a] (my-trait) [a])
(impl [] (my-trait) (sym))
(impl [] (my-trait) [sym])
(impl [] (my-trait) (:a))
(impl [] (my-trait) [:a])
```
```status
Success
```

But not anything else.

```clojure
(ns example)

(deftrait my-trait [])

(impl [] (my-trait) (42))
```
```status
ERROR: Invalid form-head 42 in pattern in (impl [] (my-trait) ...)
```

```clojure
(ns example)

(deftrait my-trait [])

(impl [] (my-trait) ["42"])
```
```status
ERROR: Invalid form-head 42 in pattern in (impl [] (my-trait) ...)
```

A pattern can be variadic. Variadic patterns use the `&` symbol before the last
variable. In this case, the last variable represents the tail of the list of
vector.

```clojure
(ns example)

(deftrait my-trait [])

(impl [a as] (my-trait) (a & as))
(impl [a as] (my-trait) [a & as])
```
```status
Success
```

```clojure
(ns example)

(deftrait my-trait [])

(impl [a as b] (my-trait) (a & as b))
```
```status
ERROR: & must be followed by a single variable. Got: (as b) in (impl [a ...] (my-trait) ...)
```

```clojure
(ns example)

(deftrait my-trait [])

(impl [a as b] (my-trait) [a & as b])
```
```status
ERROR: & must be followed by a single variable. Got: [as b] in (impl [a ...] (my-trait) ...)
```

```clojure
(ns example)

(deftrait my-trait [])

(impl [a as] (my-trait) (a & as'))
```
```status
ERROR: as' is not a free variable in (impl [a ...] (my-trait) ...)
```

```clojure
(ns example)

(deftrait my-trait [])

(impl [a as] (my-trait) [a & as'])
```
```status
ERROR: as' is not a free variable in (impl [a ...] (my-trait) ...)
```

#### Tree Node Pattern Uniqueness

Tree-node patterns must be unique in the sense that it is not allowed for two
`impl` blocks to exist for the same trait, for two, effectively identical
patterns. This is important to make the semantics well-defined, by avoiding
situations in which there is more than one way to interpret a parse-tree.

But what does it mean for two patterns to be effectively identical? The
following examples will try to answer this question.

Two simple patterns are identical if they are using the same symbol or keyword.

```clojure
(ns example)

(deftrait my-trait [])

(impl [] (my-trait) foo)
(impl [] (my-trait) foo)
```
```status
ERROR: The rule for (impl {:trait example/my-trait, :pattern {:symbol example/foo}}) conflicts with a previous rule defining (impl {:trait example/my-trait, :pattern {:symbol example/foo}}) in predicate impl with arity 1
```

Note: due to a current limitation in $y_0$, the error message for such conflicts
talk about the internal representation rather than the source code features that
cause it. At this point we disregard the messages themselves and just regard
whether an error was reported or not.

```clojure
(ns example)

(deftrait my-trait [])

(impl [] (my-trait) :foo)
(impl [] (my-trait) :foo)
```
```status
ERROR: The rule for (impl {:trait example/my-trait, :pattern {:keyword :foo}}) conflicts with a previous rule defining (impl {:trait example/my-trait, :pattern {:keyword :foo}}) in predicate impl with arity 1
```

This uniquness is specific per-trait, so defining instances for the same pattern
for different traits is completely allowed.

```clojure
(ns example)

(deftrait trait1 [])
(deftrait trait2 [])

(impl [] (trait1) :foo)
(impl [] (trait2) :foo)
(impl [] (trait1) foo)
(impl [] (trait2) foo)
```
```status
Success
```

The patterns for empty lists and vectors conflict for the same kind for the same
trait.

```clojure
(ns example)

(deftrait my-trait [])

(impl [] (my-trait) [])
(impl [] (my-trait) [])
```
```status
ERROR: The rule for (impl {:trait example/my-trait, :pattern {:vector :empty}}) conflicts with a previous rule defining (impl {:trait example/my-trait, :pattern {:vector :empty}}) in predicate impl with arity 1
```

```clojure
(ns example)

(deftrait my-trait [])

(impl [] (my-trait) ())
(impl [] (my-trait) ())
```
```status
ERROR: The rule for (impl {:trait example/my-trait, :pattern {:list :empty}}) conflicts with a previous rule defining (impl {:trait example/my-trait, :pattern {:list :empty}}) in predicate impl with arity 1
```

Form heads need to be unique.

```clojure
(ns example)

(deftrait my-trait [])

(impl [] (my-trait) (foo))
(impl [] (my-trait) (foo))
```
```status
ERROR: The rule for (impl {:trait example/my-trait, :pattern {:list :nonempty, :head {:value example/foo}, :tail :empty}}) conflicts with a previous rule defining (impl {:trait example/my-trait, :pattern {:list :nonempty, :head {:value example/foo}, :tail :empty}}) in predicate impl with arity 1
```

```clojure
(ns example)

(deftrait my-trait [])

(impl [] (my-trait) [foo])
(impl [] (my-trait) [foo])
```
```status
ERROR: The rule for (impl {:trait example/my-trait, :pattern {:vector :nonempty, :head {:value example/foo}, :tail :empty}}) conflicts with a previous rule defining (impl {:trait example/my-trait, :pattern {:vector :nonempty, :head {:value example/foo}, :tail :empty}}) in predicate impl with arity 1
```

If the head is a free variable, the name of the variable doesn't matter for
uniqueness.

```clojure
(ns example)

(deftrait my-trait [])

(impl [foo] (my-trait) (foo))
(impl [bar] (my-trait) (bar))
```
```status
ERROR: The rule for (impl {:trait example/my-trait, :pattern {:list :nonempty, :head :any, :tail :empty}}) conflicts with a previous rule defining (impl {:trait example/my-trait, :pattern {:list :nonempty, :head :any, :tail :empty}}) in predicate impl with arity 1
```

Similarly, two wildcard free-variable patterns for the same trait conflict
regardless of the variable name.

```clojure
(ns example)

(deftrait my-trait [])

(impl [v] (my-trait) v)
(impl [w] (my-trait) w)
```
```status
ERROR: The rule for (impl {:trait example/my-trait, :pattern :any}) conflicts with a previous rule defining (impl {:trait example/my-trait, :pattern :any}) in predicate impl with arity 1
```

```clojure
(ns example)

(deftrait my-trait [])

(impl [foo] (my-trait) [foo])
(impl [bar] (my-trait) [bar])
```
```status
ERROR: The rule for (impl {:trait example/my-trait, :pattern {:vector :nonempty, :head :any, :tail :empty}}) conflicts with a previous rule defining (impl {:trait example/my-trait, :pattern {:vector :nonempty, :head :any, :tail :empty}}) in predicate impl with arity 1
```

Two patterns of the same head and a different arity can co-exist.

```clojure
(ns example)

(deftrait my-trait [])

(impl [a b] (my-trait) (foo a b))
(impl [a b c] (my-trait) (foo a b c))
(impl [a b c d] (my-trait) (foo a b c & d))
```
```status
Success
```

```clojure
(ns example)

(deftrait my-trait [])

(impl [a b] (my-trait) [foo a b])
(impl [a b c d] (my-trait) [foo a b c & d])
```
```status
Success
```

### Type Definitions

Following the parse-tree pattern, definitions that match the declarations in the
corresponding trait follow. Specifically, each [type
declaration](#associated-type-declarations) in the trait must have a
corresponding type definition, introduced with the `deftype` keyword, providing
the concrete type for the associated type.

```clojure
(ns example)

(deftrait my-trait []
  (decltype T))

(impl [] (my-trait) :pattern
  (deftype T Int64))
```
```status
Success
```

The definitions must match the trait's declarations _in the same order_. When a
trait declares more than one associated type, the corresponding `deftype`
definitions must appear in the same order in which they were declared.

```clojure
(ns example)

(deftrait my-trait []
  (decltype T)
  (decltype S))

(impl [] (my-trait) :pattern
  (deftype T Int64)
  (deftype S Int64))
```
```status
Success
```

Providing the definitions in a different order than the declarations is an
error.

```clojure
(ns example)

(deftrait my-trait []
  (decltype T)
  (decltype S))

(impl [] (my-trait) :pattern
  (deftype S Int64)
  (deftype T Int64))
```
```status
ERROR: Expected definition of type T but found definition for type S instead in (impl [] (my-trait) ...)
```

A declaration with no corresponding definition is an error.

```clojure
(ns example)

(deftrait my-trait []
  (decltype T)
  (decltype S))

(impl [] (my-trait) :pattern
  (deftype T Int64))
```
```status
ERROR: Missing definitions for the trait's declarations ((decltype ...)) in (impl [] (my-trait) ...)
```

Similarly, a definition with no corresponding declaration is an error.

```clojure
(ns example)

(deftrait my-trait []
  (decltype T))

(impl [] (my-trait) :pattern
  (deftype T Int64)
  (deftype S Int64))
```
```status
ERROR: Type definition for S doesn't have a matching declaration in (impl [] (my-trait) ...)
```

The types used in a type definition must be valid types.

```clojure
(ns example)

(deftrait my-trait []
  (decltype T))

(impl [] (my-trait) :pattern
  (deftype T FooType))
```
```status
ERROR: FooType is not a declared type in definition of T in (impl [] (my-trait) ...)
```

#### Using Associated Types in Type Definitions

Type definitions can use associated types. The tree-nodes for the associated
types can come either from the trait parameters or the pattern.

```clojure
(ns example)

(deftrait my-trait [foo]
  (decltype T))

(impl [bar] (my-trait bar) :pattern
  (deftype T (T bar)))
```
```status
Success
```

```clojure
(ns example)

(deftrait my-trait []
  (decltype T))

(impl [foo] (my-trait) (:pattern foo)
  (deftype T (T foo)))
```
```status
Success
```

```clojure
(ns example)

(deftrait my-trait []
  (decltype T))

(impl [foo] (my-trait) [:pattern foo]
  (deftype T (T foo)))
```
```status
Success
```

This includes cases where the variable is in the pattern's head position.

```clojure
(ns example)

(deftrait my-trait []
  (decltype T))

(impl [foo] (my-trait) (foo)
  (deftype T (T foo)))
```
```status
Success
```

```clojure
(ns example)

(deftrait my-trait []
  (decltype T))

(impl [foo] (my-trait) [foo]
  (deftype T (T foo)))
```
```status
Success
```

### Method Definitions

Every [method declaration](#method-declarations) in the trait mentioned in the
`impl` block must be matched with a method definition.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo [] 42))
```
```status
Success
```

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [] (my-trait) :pattern)
```
```status
ERROR: Missing definitions for the trait's declarations ((declmethod ...)) in (impl [] (my-trait) ...)
```

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [] (my-trait) :pattern
  (deftype Foo Int64))
```
```status
ERROR: Definition of type Foo matches the wrong declaration (declmethod foo [] ...) in (impl [] (my-trait) ...)
```

```clojure
(ns example)

(deftrait my-trait []
  (decltype Foo))

(impl [] (my-trait) :pattern
  (defmethod bar [] 42))
```
```status
ERROR: Definition for method bar matches the wrong declaration (decltype Foo) in (impl [] (my-trait) ...)
```

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [] (my-trait) :pattern
  (defmethod bar [] 42))
```
```status
ERROR: Expected definition of method foo but got definition for bar in (impl [] (my-trait) ...)
```

The argument list should be a vector containing symbols, which must match the
length of the parameter types vector provided in the method declaration.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [Int64 Int64] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo [a b] 42))
```
```status
Success
```

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [Int64 Int64] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo [a] 42))
```
```status
ERROR: Missing params for types [Int64] in definition of method foo in (impl [] (my-trait) ...)
```

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [Int64 Int64] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo [a b c] 42))
```
```status
ERROR: Parameter c is not matched by a type in the declaration in definition of method foo in (impl [] (my-trait) ...)
```

The body of a method definition is an _expression_. Due to the importance and
complexity of the topic, we dedicate a whoe section to
[expressions](#expressions).

### Constant Definitions

Given a `declconst` in the trait definition, a matching `defconst` must be
provided.

```clojure
(ns example)

(deftrait my-trait []
  (declconst foo))

(impl [] (my-trait) :pattern
  (defconst foo 42))
```
```status
Success
```

```clojure
(ns example)

(deftrait my-trait []
  (declconst foo))

(impl [] (my-trait) :pattern
  (defconst bar 42))
```
```status
ERROR: Expected definition for constant foo but bar was defined in (impl [] (my-trait) ...)
```

A constant definition requires a matching constant declaration in the trait.

```clojure
(ns example)

(deftrait my-trait []
  (decltype Foo))

(impl [] (my-trait) :pattern
  (defconst foo 42))
```
```status
ERROR: Misplaced constant definition for foo does not match declaration (decltype Foo) in (impl [] (my-trait) ...)
```

```clojure
(ns example)

(deftrait my-trait [])

(impl [] (my-trait) :pattern
  (defconst foo 42))
```
```status
ERROR: Unexpected constant declaration foo in (impl [] (my-trait) ...)
```

The expression in a constant definition must be a [constant
expression](#constant-expressions).

```clojure
(ns example)

(deftrait trait-with-method []
  (declmethod some-method [] Int64))

(deftrait my-trait []
  (declconst foo))

(impl [n] (my-trait) [:pattern n]
  (defconst foo (some-method n)))
```
```status
ERROR: (some-method n) is not a constant expression in definition of constant foo in (impl [n] (my-trait) ...)
```

Defined constants can be used from within constant expressions.

```clojure
(ns example)

(deftrait trait-with-constant []
  (declconst some-constant))

(deftrait my-trait []
  (declconst foo))

(impl [n] (my-trait) [:pattern n]
  (defconst foo (some-constant n)))
```
```status
Success
```

The argument when using such a constant must be a tree-node.

```clojure
(ns example)

(deftrait trait-with-constant []
  (declconst some-constant))

(deftrait my-trait []
  (declconst foo))

(impl [n] (my-trait) [:pattern n]
  (defconst foo (some-constant not-a-tree-node)))
```
```status
ERROR: not-a-tree-node does not represent a parse-tree node in this context referencing constant some-constant in (impl [n] (my-trait) ...)
```

### Definition Matching

In a $y_0$ semantic definition of a language, many rules are defined from parts
of the program's parse-tree, using [translation
rules](https://github.com/brosenan/y0/blob/main/doc/statements.md#translation-rules).

As a result, many tree-nodes are associated not only with a predicate that
matches them, but also with a _definition_, another node that contributed the
definition that created the rule that matched this node.

As a conceptual example, the definition of a function can contribute the rules
that make a call to this function valid. Therefore, the node responsible to the
call is associated with the function's definition.

In `D0`, we leverage this relationship to gain more information about a node. In
the case of a function, this is how we can use the function's body to interpret
the call.

This is done through `match-def` blocks insde `impl` blocks. A `match-def` block
has the syntax `(match-def [vars...] def-pattern defs...)`, where `vars`
is a vector of symbols, `def-pattern` is a pattern matching the definition's
parse-tree, where `vars` are treated as free variables, and `defs` are the
associated type and method definitions for the `impl`, given a matching pattern.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [] (my-trait) :pattern
  (match-def [x] [:some-def x]
    (defmethod foo [] (foo x)))
  (defmethod foo [] 42))
```
```status
Success
```

In the above example we provide two different definitions for method `foo`. The
default definition, which returns 42, and a definition that will take effect if
the `:pattern` is associated with the definition of the form `[:some-def x]`
(for some `x`). In that case, the call recurses to `foo` in the definition.

The provided `def-pattern` must be a valid pattern, following the same rules as
in the tree-node pattern at the head of the `impl` block.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [] (my-trait) :pattern
  (match-def [] [:some invalid pattern]
    (defmethod foo [] (foo x)))
  (defmethod foo [] 42))
```
```status
ERROR: invalid is not a free variable in definition matching pattern [:some invalid pattern] in (impl [] (my-trait) ...)
```

The definitions in a `match-def` block must match all _pending_ definitions, not
yet addressed by previous definitions at the `impl`-block level.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo [] 42) ;; Now the default definition comes before the
                        ;; `match-def` block.
  (match-def [x] [:some-def x]
    (defmethod foo [] (foo x))))
```
```status
ERROR: Unexpected definition of method foo in definition matching for [:some-def x] in (impl [] (my-trait) ...)
```

There can be any number of definitions matchings in an `impl` block.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [] (my-trait) :pattern
  (match-def [x] [:some-def x]
    (defmethod foo [] (foo x)))
  (match-def [y] [:some-other-def y]
    (defmethod foo [] (foo y)))
  (defmethod foo [] 42))
```
```status
Success
```

When default definitions do not make sense, i.e., when the pattern matched by
the `impl` block _must_ have a definition, the default definitions can be
replaced by the `:no-default-defs` keyword.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [] (my-trait) :pattern
  (match-def [x] [:some-def x]
    (defmethod foo [] (foo x)))
  (match-def [y] [:some-other-def y]
    (defmethod foo [] (foo y)))
  :no-default-defs)
```
```status
Success
```

## Types

`D0` types are types that values can take at runtime. Every expression evaluates
to a specific type. `D0` does not have a notion of inheritance, so types must be
exact matches when assigining values to variables, e.g., when calling a method.

### Primitive Types

`D0` supports the following primitive types.

```clojure
(ns example)

(deftrait my-trait []
  (decltype T))

(impl [] (my-trait) :pattern-int8
  (deftype T Int8))
(impl [] (my-trait) :pattern-int16
  (deftype T Int16))
(impl [] (my-trait) :pattern-int32
  (deftype T Int32))
(impl [] (my-trait) :pattern-int64
  (deftype T Int64))
(impl [] (my-trait) :pattern-uint8
  (deftype T UInt8))
(impl [] (my-trait) :pattern-uint16
  (deftype T UInt16))
(impl [] (my-trait) :pattern-uint32
  (deftype T UInt32))
(impl [] (my-trait) :pattern-uint64
  (deftype T UInt64))
(impl [] (my-trait) :pattern-float32
  (deftype T Float32))
(impl [] (my-trait) :pattern-float64
  (deftype T Float64))
(impl [] (my-trait) :pattern-bool
  (deftype T Bool))
(impl [] (my-trait) :pattern-string
  (deftype T String))
```
```status
Success
```

### Tuples

A tuple is an ordered collection of elements with potentially different types.
They are defined using the syntax `(tuple Types...)`, where `Types` are zero or
more types.

```clojure
(ns example)

(deftrait my-trait []
  (decltype T))

(impl [] (my-trait) :pattern
  (deftype T (tuple Int64 Float32 String)))
```
```status
Success
```

All elements in the `tuple` must be valid types.

```clojure
(ns example)

(deftrait my-trait []
  (decltype T))

(impl [] (my-trait) :pattern
  (deftype T (tuple Int64 NotAType String)))
```
```status
ERROR: NotAType is not a declared type in definition of T in (impl [] (my-trait) ...)
```

Tuples can be extensions of other tuples. This is done using the syntax `(tuple
Types... & ParentTuple)`, where `Types` are zero or more types.

```clojure
(ns example)

(deftrait my-trait []
  (decltype T))

(impl [n] (my-trait) [:pattern n]
  (deftype T (tuple Int64 Float32 & (T n))))
```
```status
Success
```

`ParentTuple` is a type, which should resolve to a tuple type.

```clojure
(ns example)

(deftrait my-trait []
  (decltype T))

(impl [n] (my-trait) [:pattern n]
  (deftype T (tuple Int64 Float32 & NotAType)))
```
```status
ERROR: NotAType is not a declared type in definition of T in (impl [n] (my-trait) ...)
```

There must be exactly one element (type) after the `&` symbol.

```clojure
(ns example)

(deftrait my-trait []
  (decltype T))

(impl [n] (my-trait) [:pattern n]
  (deftype T (tuple Int64 Float32 & (T n) Int32)))
```
```status
ERROR: Expected exactly one element after &, but got ((T ...) Int32) in definition of T in (impl [n] (my-trait) ...)
```

### Structs

Structs are similar to tuples, but rather than being fields being ordered, the
fields are named.

In the following example we define a `Point` struct, with fields `x` and `y`.

```clojure
(ns example)

(deftrait my-trait []
  (decltype Point))

(impl [n] (my-trait) [:pattern n]
  (deftype Point (struct "x" Float32
                         "y" Float32)))
```
```status
Success
```

Field definitions are pairs of elements in the `struct` form. The first element
is a [constant expression](#constant-expressions) representing the name. It
should evaluate to a string containing a legal identifier (checked at
compile-time).

```clojure
(ns example)

(deftrait some-trait []
  (declmethod some-method [] String)
  (declconst some-const))

(deftrait my-trait []
  (decltype MyStruct))

(impl [n] (my-trait) [:pattern n]
  (deftype MyStruct (struct (some-const n) Float32      ;; OK
                            (some-method n) Float32)))  ;; Not const
```
```status
ERROR: (some-method n) is not a constant expression in field name definition in definition of MyStruct in (impl [n] (my-trait) ...)
```

The second element in each pair is the field type.

```clojure
(ns example)

(deftrait some-trait []
  (decltype SomeType))

(deftrait my-trait []
  (decltype MyStruct))

(impl [n] (my-trait) [:pattern n]
  (deftype MyStruct (struct "a" (SomeType n)
                            "b" NotAType)))
```
```status
ERROR: NotAType is not a declared type in definition of MyStruct in (impl [n] (my-trait) ...)
```

Struct definitions can be based on the definitions of other structs. This is
done, similar to tuples, using the `&` symbol.

```clojure
(ns example)

(deftrait type []
  (decltype RunType))

(impl [n t rest] (type) [:struct n t rest]
  (deftype RunType (struct (literal-name n) (RunType t) & (RunType rest))))
```
```status
Success
```

The example above is a semi-realistic example for defining a struct based on a
definition in the parse-tree. The node `:struct` contains the name and type of
the first field, along a reference to the `:struct` containing the other fields.
The trait `type` stands for a source-language type, defining an associated type
`RunType`, defining the equivalent `D0` type.

As in tuples, the `&` must be followed by a single element.

```clojure
(ns example)

(deftrait type []
  (decltype RunType))

(impl [n t rest] (type) [:struct n t rest]
  (deftype RunType (struct (literal-name n) (RunType t)
                           & (RunType rest) Int64)))
```
```status
ERROR: Expected exactly one element after &, got ((RunType ...) Int64) in definition of RunType in (impl [n ...] (type) ...)
```

The additional element (after the `&`) must be a type, which at compile time
must evaluate to a struct.

```clojure
(ns example)

(deftrait type []
  (decltype RunType))

(impl [n t rest] (type) [:struct n t rest]
  (deftype RunType (struct (literal-name n) (RunType t) & NotAType)))
```
```status
ERROR: NotAType is not a declared type in definition of RunType in (impl [n ...] (type) ...)
```

### Java Types

Types of Java classes can be represented as `D0` types, using the `java` form.

The following example is a semi-realistic scenario, where a source-language type
is defined as a Java class, based on a literal providing the class's
fully-qualified name.

```clojure
(ns example)

(deftrait type []
  (decltype RunType))

(impl [cls] (type) [:java-class cls]
  (deftype RunType (java (literal-name cls))))
```
```status
Success
```

The class name must be a constant expression.

```clojure
(ns example)

(deftrait type []
  (decltype RunType))

(impl [cls] (type) [:java-class cls]
  (deftype RunType (java not-an-expression)))
```
```status
ERROR: Invalid expression not-an-expression in definition of RunType in (impl [cls] (type) ...)
```

```clojure
(ns example)

(deftrait trait-with-method []
  (declmethod foo [] String))

(deftrait type []
  (decltype RunType))

(impl [cls] (type) [:java-class cls]
  (deftype RunType (java (foo cls))))
```
```status
ERROR: (foo cls) is not a constant expression in class name expression in definition of RunType in (impl [cls] (type) ...)
```

## Expressions

Expressions appear in bodies of methods. Here we specify what they can consist
of.

Note: `D0` performs type checking only when applied to a specific parse-tree.
Therefore, we will not discuss the types of expressions here, although every
expression is guaranteed to have a well-defined type.

As a baseline, the following example shows an invalid expression.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo [] invalid-expression))
```
```status
ERROR: Invalid expression invalid-expression in definition of method foo in (impl [] (my-trait) ...)
```

### Literals

Numeric, boolean and string literals are valid expressions.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod int-literal [] Int64)
  (declmethod float-literal [] Float64)
  (declmethod bool-true [] Bool)
  (declmethod bool-false [] Bool)
  (declmethod string-literal [] String))

(impl [] (my-trait) :pattern
  (defmethod int-literal [] 42)
  (defmethod float-literal [] 3.1415)
  (defmethod bool-true [] true)
  (defmethod bool-false [] false)
  (defmethod string-literal [] "foobar"))
```
```status
Success
```

### Parameters

Method parameters are considered valid expressions.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [Int64 Float64] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo [a b] a))
```
```status
Success
```

`D0` makes a distinction between _expressions_ and _tree-nodes_. Tree nodes are
represented with symbols that are first introduced as free variables and are
then bound to either a trait argument or a part of a pattern, whereas
expressions are discussed here. When trying to use a tree-node placeholder as an
expression, we get a dedicated error message.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [Int64 Float64] Int64))

(impl [x y] (my-trait) [:pattern x y]
  (defmethod foo [a b] x))
```
```status
ERROR: x is a tree-node placeholder, not an expression in definition of method foo in (impl [x ...] (my-trait) ...)
```

### Method Invocations

Expressions may consist of method invocations. A method invocation has the form
`(method tree-node args...)`, where `args` are zero or more expressions.

```clojure
(ns example)

(deftrait trait-a []
  (declmethod a [Int64] Int64))
(deftrait trait-b []
  (declmethod b [Int64] Int64))

(impl [x] (trait-b) [:pattern x]
  (defmethod b [p] (a x p)))
```
```status
Success
```

The method being called must be declared in a trait.

```clojure
(ns example)

(deftrait trait-a []
  (declmethod a [Int64] Int64))
(deftrait trait-b []
  (declmethod b [Int64] Int64))

(impl [x] (trait-b) [:pattern x]
  (defmethod b [p] (foo x p)))
```
```status
ERROR: Undefined method foo in definition of method b in (impl [x] (trait-b) ...)
```

Recursion through the parse-tree is supported.

```clojure
(ns example)

(deftrait trait-b []
  (declmethod b [Int64] Int64))

(impl [x] (trait-b) [:pattern x]
  (defmethod b [p] (b x p)))
```
```status
Success
```

The first element after the name in a method invocation must be a tree-node
placeholder.

```clojure
(ns example)

(deftrait trait-a []
  (declmethod a [Int64] Int64))
(deftrait trait-b []
  (declmethod b [Int64] Int64))

(impl [x] (trait-b) [:pattern x]
  (defmethod b [p] (a p p)))
```
```status
ERROR: p does not represent a parse-tree node in this context in call to method a in definition of method b in (impl [x] (trait-b) ...)
```

The number of arguments must match that of types defined in the method
declaration.

```clojure
(ns example)

(deftrait trait-a []
  (declmethod a [Int64] Int64))
(deftrait trait-b []
  (declmethod b [Int64] Int64))

(impl [x] (trait-b) [:pattern x]
  (defmethod b [p] (a x)))
```
```status
ERROR: Too few arguments in method call. Missing values of types [Int64] in call to method a in definition of method b in (impl [x] (trait-b) ...)
```

```clojure
(ns example)

(deftrait trait-a []
  (declmethod a [Int64] Int64))
(deftrait trait-b []
  (declmethod b [Int64] Int64))

(impl [x] (trait-b) [:pattern x]
  (defmethod b [p] (a x p p)))
```
```status
ERROR: Too many arguments in method call. Arguments (p) are extra in call to method a in definition of method b in (impl [x] (trait-b) ...)
```

All arguments must be valid expressions.

```clojure
(ns example)

(deftrait trait-a []
  (declmethod a [Int64] Int64))
(deftrait trait-b []
  (declmethod b [Int64] Int64))

(impl [x] (trait-b) [:pattern x]
  (defmethod b [p] (a x not-an-expression)))
```
```status
ERROR: Invalid expression not-an-expression in call to method a in definition of method b in (impl [x] (trait-b) ...)
```

### `let` Expressions

`let` expressions have similar syntax to their Clojure counterparts, but they
have a slightly different role. By defining variables explicitly, `let`
expressions force their values to be computed eagerly. This is not the case with
method invocations, where due to inlining the arguments are actually computed
lazily.

A `let` expression has the form `(let [var vexpr...] expr)`, with any number of
`var vexpr` pairs. The `var`s are added to the scope of `expr`.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [Int64 Float64] Int64))

(impl [n] (my-trait) [:pattern n]
  (defmethod foo [a b]
    (let [x a
          y b]
          (foo n x y))))
```
```status
Success
```

The number of elements in the bindings vector (following the `let` symbol) must
be even.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [Int64 Float64] Int64))

(impl [n] (my-trait) [:pattern n]
  (defmethod foo [a b]
    (let [x a
          y]
          (foo n x y))))
```
```status
ERROR: An odd number of elements in a let-bindings block. y has no assigned value in definition of method foo in (impl [n] (my-trait) ...)
```

In the bindings, the variables must be symbols.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [Int64 Float64] Int64))

(impl [n] (my-trait) [:pattern n]
  (defmethod foo [a b]
    (let [:x a
          :y b]
          (foo n :x :y))))
```
```status
ERROR: Invalid variable name :x (symbol expected) in binding of let expression in definition of method foo in (impl [n] (my-trait) ...)
```

The expressions must be valid `D0` expressions.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [Int64 Float64] Int64))

(impl [n] (my-trait) [:pattern n]
  (defmethod foo [a b]
    (let [x a
          y not-an-expression]
          (foo n x y))))
```
```status
ERROR: Invalid expression not-an-expression in binding of variable y in definition of method foo in (impl [n] (my-trait) ...)
```

Earlier bindings are in scope for later bindings within the same `let`
expression.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [Int64 Float64] Int64))

(impl [n] (my-trait) [:pattern n]
  (defmethod foo [a b]
    (let [x a
          y x]
          (foo n x y))))
```
```status
Success
```

Finally, `expr` must be a valid expression.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [Int64 Float64] Int64))

(impl [n] (my-trait) [:pattern n]
  (defmethod foo [a b]
    (let [x a
          y b]
          invalid-expression)))
```
```status
ERROR: Invalid expression invalid-expression in definition of method foo in (impl [n] (my-trait) ...)
```

### `if` Expressions

An `if` expression is a conditional expression, similar to other functional
languages.

Its syntax is as follows: `(if cond then else)`, where all parameters are
expressions, where `cond` is expected to evaluat to `Bool` (not checked
statically) and `then` and `else` are expected to evaluate to the same type
(again, not checked statically).

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64)
  (declmethod bar? [] Bool))

(impl [x y] (my-trait) [:pattern x y]
  (defmethod foo []
    (if (bar? x)
      (foo x)
      (foo y)))
  (defmethod bar? []
    (bar? y)))
```
```status
Success
```

Both `cond`, `then` and `else` must be valid expressions.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [x y] (my-trait) [:pattern x y]
  (defmethod foo []
    (if invalid-cond-expression
      (foo x)
      (foo y))))
```
```status
ERROR: Invalid expression invalid-cond-expression in definition of method foo in (impl [x ...] (my-trait) ...)
```

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64)
  (declmethod bar? [] Bool))

(impl [x y] (my-trait) [:pattern x y]
  (defmethod foo []
    (if (bar? x)
      invalid-then-expression
      (foo y)))
  (defmethod bar? []
    (bar? y)))
```
```status
ERROR: Invalid expression invalid-then-expression in definition of method foo in (impl [x ...] (my-trait) ...)
```

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64)
  (declmethod bar? [] Bool))

(impl [x y] (my-trait) [:pattern x y]
  (defmethod foo []
    (if (bar? x)
      (foo x)
      invalid-else-expression))
  (defmethod bar? []
    (bar? y)))
```
```status
ERROR: Invalid expression invalid-else-expression in definition of method foo in (impl [x ...] (my-trait) ...)
```

### `with` Expressions

Similar to how definitions can be injected into contexts in $y_0$ using the
[`given`](https://github.com/brosenan/y0/blob/main/doc/conditions.md#given-conditions)
condition, in `D0` it is possible to inject definitions, namely `impl` blocks,
into contexs using `with` expressions.

The syntax is `(with (impl ...) expr)`.

```clojure
(ns example)

(deftrait trait1 []
  (declmethod foo [] Int64))
(deftrait trait2 []
  (declmethod bar [] Int64))

(impl [n] (trait1) [:pattern n]
  (defmethod foo []
    (with (impl [] (trait2) :something
            (defmethod bar [] 42))
      (foo n))))
```
```status
Success
```

In the above example we define a local `impl` for pattern `:something` for trait
`trait2`, returning 42 from `bar`. Semantically, any calls `(bar :something)`
from within `(foo n)` will return 42, but will remain undefied outside of `(foo
n)`.

The `impl` definition must be a valid one.

```clojure
(ns example)

(deftrait trait1 []
  (declmethod foo [] Int64))

(impl [n] (trait1) [:pattern n]
  (defmethod foo []
    (with (impl [] (trait-that-doesnt-exist) :something
            (defmethod bar [] 42))
      (foo n))))
```
```status
ERROR: (trait-that-doesnt-exist) is not a trait in (impl [] (trait-that-doesnt-exist) ...)
```

Similarly, the underlying expression must be a valid expression.

```clojure
(ns example)

(deftrait trait1 []
  (declmethod foo [] Int64))
(deftrait trait2 []
  (declmethod bar [] Int64))

(impl [n] (trait1) [:pattern n]
  (defmethod foo []
    (with (impl [] (trait2) :something
            (defmethod bar [] 42))
      bad-expression)))
```
```status
ERROR: Invalid expression bad-expression in definition of method foo in (impl [n] (trait1) ...)
```

The pattern in the enclosed `impl` block may consist of a tree-node. This is
useful for providing values to variables, where the tree-node represents the
variable being assigned.

```clojure
(ns example)

(deftrait trait1 []
  (declmethod foo [] Int64))
(deftrait trait2 []
  (declmethod bar [] Int64))

;; This is an instance block for the symbol "v".
(impl [] (trait2) v
  (defmethod bar [] 0))

(impl [v x] (trait1) [:pattern v x]
  (defmethod foo []
    ;; This is an instance definition for v, a placeholder for whatever node is
    ;; in the first position of [:pattern ...]
    (with (impl [] (trait2) v
            (defmethod bar [] 42))
      (foo x))))
```
```status
Success
```

### Operators

`D0` supports a set of arithmetic and comparison operators. Arithmetic operators
take one or more values of types `T` and return a value of type `T`, while
comparison operators take exactly two values of some type `T` and return a
Boolean.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [x y] (my-trait) [:pattern x y]
  (defmethod foo []
    (+ (foo x)
       (- (foo y)
          (* (/ (rem (min (max (foo x))))))))))
```
```status
Success
```

Arguments of arithmetic operators need to be valid expressions.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [x y] (my-trait) [:pattern x y]
  (defmethod foo []
    (+ (foo x)
       not-an-expression)))
```
```status
ERROR: Invalid expression not-an-expression in definition of method foo in (impl [x ...] (my-trait) ...)
```

Operators can be variadic.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [x y] (my-trait) [:pattern x y]
  (defmethod foo []
    (+ & (foo x))))
```
```status
Success
```

Comparison operators are similar, but take exactly two arguments.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Bool))

(impl [x y] (my-trait) [:pattern x y]
  (defmethod foo []
    (or (= 1 2)
        (not= 1 2)
        (> 1 2)
        (< 1 2)
        (>= 1 2)
        (<= 1 2))))
```
```status
Success
```

The arguments need to be valid expressions.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Bool))

(impl [x y] (my-trait) [:pattern x y]
  (defmethod foo []
    (= 1 not-an-expression)))
```
```status
ERROR: Invalid expression not-an-expression in definition of method foo in (impl [x ...] (my-trait) ...)
```

Comparison operators take _exactly_ two arguments.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Bool))

(impl [x y] (my-trait) [:pattern x y]
  (defmethod foo []
    (= 1)))
```
```status
ERROR: Comparison operator = takes exactly 2 arguments, but (1) were given in definition of method foo in (impl [x ...] (my-trait) ...)
```

Finally, logic operators behave just like arithmetic operators.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Bool))

(impl [x y] (my-trait) [:pattern x y]
  (defmethod foo []
    (or (= 1 2)
        (and (not= 1 2)
             (> 1 2)
             (< 1 2))
        (not (>= 1 2))
        (<= 1 2))))
```
```status
Success
```

The only exception is that `not` accepts only one expression.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Bool))

(impl [x y] (my-trait) [:pattern x y]
  (defmethod foo []
    (not (= 1 2)
         (> 1 2))))
```
```status
ERROR: Operator not expects one argument but ((= ...) (> ...)) were given in definition of method foo in (impl [x ...] (my-trait) ...)
```


### Struct and Tuple Expressions

Due to their similarities, structs and tuples are handled using the same
expression types.

To instantiate a tuple, `new` is used, with the syntax `(new Type Values...)`.


```clojure
(ns example)

(deftrait trait-with-type []
  (decltype SomeType))

(deftrait my-trait [t]
  (declmethod foo [] (SomeType t)))

(impl [n t] (my-trait t) [:pattern n]
  (defmethod foo []
    (new (SomeType n) 1 2 "3")))
```
```status
Success
```

The first argument to `new` is a type. At compile-type this will be the struct
or tuple to be instantiated.

```clojure
(ns example)

(deftrait trait-with-type []
  (decltype SomeType))

(deftrait my-trait [t]
  (declmethod foo [] (SomeType t)))

(impl [n t] (my-trait t) [:pattern n]
  (defmethod foo []
    (new NotAType 1 2 "3")))
```
```status
ERROR: NotAType is not a declared type in definition of method foo in (impl [n ...] (my-trait ...) ...)
```

The other arguments need to be valid expressions.

```clojure
(ns example)

(deftrait trait-with-type []
  (decltype SomeType))

(deftrait my-trait [t]
  (declmethod foo [] (SomeType t)))

(impl [n t] (my-trait t) [:pattern n]
  (defmethod foo []
    (new (SomeType n) 1 2 not-an-expression)))
```
```status
ERROR: Invalid expression not-an-expression in definition of method foo in (impl [n ...] (my-trait ...) ...)
```

`new-st` can receive a suffix using the `&` symbol.

```clojure
(ns example)

(deftrait trait-with-type []
  (decltype SomeType))

(deftrait my-trait [t]
  (declmethod foo [] (SomeType t)))

(impl [n t] (my-trait t) [:pattern n]
  (defmethod foo []
    (new (SomeType n) 1 2 "3" & (foo n))))
```
```status
Success
```

Struct fields and tuple elements are read using `(get expr key)`, where `expr`
is an expression evaluating to a struct or tuple and `key` is a constant
expression (a string field name for structs, or an integer index for tuples).

```clojure
(ns example)

(deftrait trait-with-type []
  (decltype SomeType))

(deftrait my-trait [t]
  (declmethod foo [] Int64))

(impl [n t] (my-trait t) [:pattern n]
  (defmethod foo []
    (+ (get (new (SomeType n) 1 2) "x")
       (get (new (SomeType n) 1 2) 0)
       (get (new (SomeType n) 1 2) (literal-name n)))))
```
```status
Success
```

The target expression in `get` must be a valid expression.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo []
    (get not-an-expression "x")))
```
```status
ERROR: Invalid expression not-an-expression in definition of method foo in (impl [] (my-trait) ...)
```

The key in `get` must be a constant expression.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [String] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo [k]
    (get 1 k)))
```
```status
ERROR: k is not a constant expression in field/element key of get expression in definition of method foo in (impl [] (my-trait) ...)
```

### Java Interoperability

`D0` targets the JVM as the runtime environment for itself and all languages
implemented on top of it. `D0`'s Java interoperability is intended to allow
implemented languages access to the Java ecosystem. 

Java interoperability is achieved through a set of operations, as explained
below.

**Note**: Instantiation of a Java class can be done using the `new` operator
with a `java` type. We don't show this here because the static semantics is
identical to [tuples and structs](#struct-and-tuple-expressions).

#### Calling Static Methods

A `call` operation calls a static method. Its syntax is: `(call class method
args...)`, where `class` and `method` are string constants and `args` are
expressions.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [String] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo [s]
    (call "java.lang.System" "println" s)))
```
```status
Success
```

The arguments must be valid expressions.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [String] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo [s]
    (call "java.lang.System" "println" s not-an-expression)))
```
```status
ERROR: Invalid expression not-an-expression in argument of static method call in definition of method foo in (impl [] (my-trait) ...)
```

The class name and method name must be [constant
expressions](#constant-expressions).

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [String String] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo [c s]
    (call c "println" s)))
```
```status
ERROR: Class name c is not a constant expression in definition of method foo in (impl [] (my-trait) ...)
```

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [String String] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo [m s]
    (call "java.lang.System" m s)))
```
```status
ERROR: Method name m is not a constant expression in definition of method foo in (impl [] (my-trait) ...)
```

Being constant expressions, they may contain calls to Java static methods, which
would be called at compile time to generate the relevant names.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [String] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo [s]
    (call (call "java.lang.String" "format" "%s.%s" "java.lang" "System")
          (call "java.lang.String" "format" "%s%s" "print" "ln") s)))
```
```status
Success
```

The arguments for calling a static method can depend on the parse-tree, by
providing a suffix after the `&` symbol. In the following example we define an
`expr` trait and an instance that represents a call to a static method. The name
of the class and the method are given from literals and the arguments are given
from an argument list that evaluates to a tuple.

```clojure
(ns example)

(deftrait type []
  (decltype RunType))

(deftrait param-list []
  (decltype ArgsTuple))

(deftrait arg-list [params]
  (declmethod args-tuple [] (ArgsTuple params)))

(deftrait expr [t]
  (declmethod eval [] (RunType t)))

(impl [t c m args] (expr t) [:static-method-call c m & args]
  (defmethod eval []
    (call (literal-name c) (literal-name m) & (args-tuple args))))
```
```status
Success
```

Exactly one element is allowed to follow the `&`.

```clojure
(ns example)

(deftrait type []
  (decltype RunType))

(deftrait param-list []
  (decltype ArgsTuple))

(deftrait arg-list [params]
  (declmethod args-tuple [] (ArgsTuple params)))

(deftrait expr [t]
  (declmethod eval [] (RunType t)))

(impl [t c m args] (expr t) [:static-method-call c m & args]
  (defmethod eval []
    (call (literal-name c) (literal-name m) & (args-tuple args) 1)))
```
```status
ERROR: Exactly one element can follow a &, but ((args-tuple ...) 1) were found in argument of static method call in definition of method eval in (impl [t ...] (expr ...) ...)
```

The tuple suffix must be an expression.

```clojure
(ns example)

(deftrait type []
  (decltype RunType))

(deftrait param-list []
  (decltype ArgsTuple))

(deftrait arg-list [params]
  (declmethod args-tuple [] (ArgsTuple params)))

(deftrait expr [t]
  (declmethod eval [] (RunType t)))

(impl [t c m args] (expr t) [:static-method-call c m & args]
  (defmethod eval []
    (call (literal-name c) (literal-name m) & not-a-valid-expression)))
```
```status
ERROR: Invalid expression not-a-valid-expression in argument of static method call in definition of method eval in (impl [t ...] (expr ...) ...)
```

### Constant Expressions

Constant expressions are expressions that are computed in compile time. They are
used in some contexts, such as for choosing the class and method for [static
method calls](#calling-static-methods).

A `const` expression forces a const expression to be computed at compile time.
It has the syntax `(const expr)`, where `expr` is required to be constant.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo []
    (const 42)))
```
```status
Success
```

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [Int64] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo [a]
    (const a)))
```
```status
ERROR: a is not a constant expression in definition of method foo in (impl [] (my-trait) ...)
```

Literals of all types are constant expressions.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod int-const [] Int64)
  (declmethod float-const [] Float64)
  (declmethod bool-const [] Bool)
  (declmethod str-const [] String))

(impl [] (my-trait) :pattern
  (defmethod int-const []
    (const 42))
  (defmethod float-const []
    (const 3.141592))
  (defmethod bool-const []
    (const true))
  (defmethod str-const []
    (const "Hello")))
```
```status
Success
```

A call to a static method is a constant expression if all arguments are constant
expressions.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo []
    (const (call "java.lang.Math" "max" 2 3))))
```
```status
Success
```

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [Int64] Int64))

(impl [] (my-trait) :pattern
  (defmethod foo [x]
    (const (call "java.lang.Math" "max" x 3))))
```
```status
ERROR: x is not a constant expression in definition of method foo in (impl [] (my-trait) ...)
```

Built-in operators (arithmetic, comparison, logical) and `if` are also constant
expressions whenever their operands are constant expressions.

```clojure
(ns example)

(deftrait counter []
  (declconst count-elems))

(impl [] (counter) []
  (defconst count-elems 0))

(impl [x xs] (counter) [x & xs]
  (defconst count-elems (+ 1 (count-elems xs))))
```
```status
Success
```

#### Literal Constants

Constant expressions can depend on tree-nodes. The `literal` operator takes a
literal tree-node (symbol, keyword or string) and returns a string
representation of it.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [l] (my-trait) [:pattern l]
  (defmethod foo []
    (const (literal l))))
```
```status
Success
```

The literal must be a tree-node.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [String] Int64))

(impl [l] (my-trait) [:pattern l]
  (defmethod foo [s]
    (const (literal s))))
```
```status
ERROR: s does not represent a parse-tree node in this context as a literal constant in definition of method foo in (impl [l] (my-trait) ...)
```

`literal-name` has the same conceptual role as `literal`, but applies only to
symbols and keywords and strips them of their namespace.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [] Int64))

(impl [l] (my-trait) [:pattern l]
  (defmethod foo []
    (const (literal-name l))))
```
```status
Success
```

```clojure
(ns example)

(deftrait my-trait []
  (declmethod foo [String] Int64))

(impl [l] (my-trait) [:pattern l]
  (defmethod foo [s]
    (const (literal-name s))))
```
```status
ERROR: s does not represent a parse-tree node in this context as a literal constant in definition of method foo in (impl [l] (my-trait) ...)
```

## Root Expressions

A root expression is a `D0` expression that corresponds to an entry-point for a
compiled program. For example, if a programming language defines a `main`
function to be a program's entry-point, the language's `D0` definition should
define a single root expression named `main`.

A rood expression is defined with the following syntax:
`(root-expr name [node params...] expr)`, where `name` is a symbol (e.g.,
`main`), `node` is a symbol placeholder for the root-expression tree-node, e.g.,
a call to the `main` function in the source program, `params` are symbol
placeholders for parameters for this function, and `expr` is a `D0` expression
that evaluates the root expression.

```clojure
(ns example)

(deftrait type []
  (decltype RunType))

(deftrait expr [t]
  (declmethod eval [] (RunType t)))

(root-expr main [node args]
  (with (impl [t] (expr t) :main-args
          (defmethod eval [] args))
        (eval node)))
```
```status
Success
```

The above example shows a typical root expression. The expression evaluates the
node (containing a call to the source program's `main` function). The node
contains `:main-args` as a placeholder for the `args` argument, and the value is
mapped to it using a [`with` expression](#with-expressions).

The expression in the `root-expr`'s body must be a valid expression.

```clojure
(ns example)

(root-expr main [node args]
  invalid-expression)
```
```status
ERROR: Invalid expression invalid-expression in (root-expr main [node ...] ...)
```

A root-expression must be unique per-name.

```clojure
(ns example)

(deftrait type []
  (decltype RunType))

(deftrait expr [t]
  (declmethod eval [] (RunType t)))

(root-expr main [node args]
  (with (impl [t] (expr t) :main-args
          (defmethod eval [] args))
        (eval node)))

(root-expr foo [node]
  42)
```
```status
Success
```

```clojure
(ns example)

(deftrait type []
  (decltype RunType))

(deftrait expr [t]
  (declmethod eval [] (RunType t)))

(root-expr main [node args]
  (with (impl [t] (expr t) :main-args
          (defmethod eval [] args))
        (eval node)))

(root-expr main [node]
  42)
```
```status
ERROR: The rule for (root-expr main node ...) conflicts with a previous rule defining (root-expr main node ...) in predicate root-expr with arity 4
```

## Mutable Values

To support imperative source-language semantics (such as mutable variables and
loop counters) without dropping down to raw Java interop, `D0` provides a
parametric `(mutable T)` type, 1-argument `(get m)` to read a mutable cell, and
`(let! [var vexpr ...] expr)` to mutate existing cells before evaluating `expr`.

### The `mutable` Type

`(mutable T)` is a valid type whenever `T` is a valid type.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod make-counter [Int64] (mutable Int64)))
```
```status
Success
```

The inner type argument of `mutable` must be a valid type.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod make-counter [Int64] (mutable not-a-type)))
```
```status
ERROR: not-a-type is not a declared type in (deftrait my-trait [] ...)
```

### Constructing, Reading, and Mutating Cells

A mutable cell is constructed with `(new (mutable T) init-val)`, read with
`(get cell)`, and updated with `(let! [cell new-val] expr)`.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod bump [Int64] Int64))

(impl [] (my-trait) :pattern
  (defmethod bump [x]
    (let [c (new (mutable Int64) x)]
      (let! [c (+ (get c) 1)]
        (get c)))))
```
```status
Success
```

`let!` also accepts multiple sequential assignment pairs in its binding vector.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod swap-sum [Int64 Int64] Int64))

(impl [] (my-trait) :pattern
  (defmethod swap-sum [x y]
    (let [a (new (mutable Int64) x)
          b (new (mutable Int64) y)]
      (let! [a (+ (get a) 1)
             b (+ (get b) 2)]
        (+ (get a) (get b))))))
```
```status
Success
```

Unlike `let`, `let!` does not introduce new variables: each assignment target
must already be a valid expression in scope.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod bad [] Int64))

(impl [] (my-trait) :pattern
  (defmethod bad []
    (let! [missing 1]
      0)))
```
```status
ERROR: Invalid expression missing in target of let! assignment in definition of method bad in (impl [] (my-trait) ...)
```

The binding vector of `let!` must have an even number of elements.

```clojure
(ns example)

(deftrait my-trait []
  (declmethod bad [Int64] Int64))

(impl [] (my-trait) :pattern
  (defmethod bad [x]
    (let [c (new (mutable Int64) x)]
      (let! [c]
        (get c)))))
```
```status
ERROR: An odd number of elements in a let!-bindings block. c has no assigned value in definition of method bad in (impl [] (my-trait) ...)
```

## Node Parameters in Methods

A method declaration may specify `Node` as the type of one or more parameters.
A `Node` parameter receives a parse-tree node at compile time (rather than a
runtime value) and acts as a `tree-node` placeholder inside the method body.

```clojure
(ns example)

(deftrait expr []
  (declmethod eval [] Int64))

(deftrait wrapper []
  (declmethod apply-to [Node Int64] Int64))

(impl [] (wrapper) :w
  (defmethod apply-to [body x]
    (+ (eval body) x)))
```
```status
Success
```

`Node` is only valid as a method parameter type, not as a runtime return type.

```clojure
(ns example)

(deftrait bad []
  (declmethod foo [] Node))
```
```status
ERROR: Node is not a declared type in (deftrait bad [] ...)
```

Inside a method body, a `Node` parameter is a tree-node placeholder and cannot
be used directly as a runtime expression.

```clojure
(ns example)

(deftrait wrapper []
  (declmethod bad [Node] Int64))

(impl [] (wrapper) :w
  (defmethod bad [body]
    (+ body 1)))
```
```status
ERROR: body is a tree-node placeholder, not an expression in definition of method bad in (impl [] (wrapper) ...)
```

At a method call site, an argument passed to a `Node` parameter must be a
parse-tree node, not a runtime expression.

```clojure
(ns example)

(deftrait wrapper []
  (declmethod apply-to [Node] Int64)
  (declmethod run [] Int64))

(impl [x] (wrapper) [:w x]
  (defmethod apply-to [body]
    (literal body))
  (defmethod run []
    (apply-to x 42)))
```
```status
ERROR: 42 does not represent a parse-tree node in this context in call to method apply-to in definition of method run in (impl [x] (wrapper) ...)
```

Passing a tree-node placeholder to a `Node` parameter succeeds.

```clojure
(ns example)

(deftrait wrapper []
  (declmethod apply-to [Node] Int64)
  (declmethod run [] Int64))

(impl [x] (wrapper) [:w x]
  (defmethod apply-to [body]
    (literal body))
  (defmethod run []
    (apply-to x x)))
```
```status
Success
```

### Receiver Placeholder (`this`) in Trait Declarations

Inside a `deftrait` block, `this` is bound as a tree-node placeholder referring
to the AST node on which a method is invoked. This allows a `declmethod`
signature to reference associated `decltype`s declared earlier in the same
trait (or in other traits) applied to `this`, such as `(InitTuple this)`.

```clojure
(ns example)

(deftrait expr-tuple []
  (decltype InitTuple)
  (declmethod eval-tuple [] (InitTuple this)))

(impl [x] (expr-tuple) [:pair x]
  (deftype InitTuple (tuple Int64))
  (defmethod eval-tuple []
    (new (tuple Int64) (literal x))))
```
```status
Success
```

### Null Literal (`null`)

`null` is a valid D0 expression and constant expression that compiles to JVM
`nil`.

```clojure
(ns example)

(deftrait nullable []
  (declmethod get-null [] (java "java.lang.Void")))

(impl [] (nullable) [:null]
  (defmethod get-null []
    null))
```
```status
Success
```

### Function Types (`Fn`), Lambda Expressions (`fn`), and Application (`apply`)

The type `(Fn [param-types...] ret-type)` represents a first-class function
taking arguments of `param-types...` and returning `ret-type`. Each distinct
signature is represented on the JVM by an interface `fn-<hex8>` defining a
single `call` method.

```clojure
(ns example)

(deftrait adder []
  (declmethod make-adder [Int64] (Fn [Int64] Int64))
  (declmethod run-adder [(Fn [Int64] Int64) Int64] Int64))

(impl [] (adder) :a
  (defmethod make-adder [n]
    (fn [x] (+ x n)))
  (defmethod run-adder [f x]
    (apply f x)))
```
```status
Success
```

All parameter types and the return type of `Fn` must be valid types, and the
parameter list must be a vector.

```clojure
(ns example)

(deftrait bad-fn []
  (declmethod m [] (Fn [UnknownType] Int64)))
```
```status
ERROR: UnknownType is not a declared type in parameter types of Fn in (deftrait bad-fn [] ...)
```

```clojure
(ns example)

(deftrait bad-fn []
  (declmethod m [] (Fn Int64 Int64)))
```
```status
ERROR: Int64 is not a valid vector of parameter types in parameter types of Fn in (deftrait bad-fn [] ...)
```

Lambda parameters in `(fn [params...] expr)` must be symbols, and are in scope
within `expr`.

```clojure
(ns example)

(deftrait bad-lambda []
  (declmethod m [] (Fn [Int64] Int64)))

(impl [] (bad-lambda) :a
  (defmethod m []
    (fn [42] 42)))
```
```status
ERROR: Invalid lambda parameter name 42 (symbol expected) in definition of method m in (impl [] (bad-lambda) ...)
```

```clojure
(ns example)

(deftrait bad-lambda []
  (declmethod m [] (Fn [Int64] Int64)))

(impl [] (bad-lambda) :a
  (defmethod m []
    (fn [x] (+ x y))))
```
```status
ERROR: Invalid expression y in definition of method m in (impl [] (bad-lambda) ...)
```

Both `Fn` parameter type vectors and `fn` parameter lists support a trailing `&`
suffix: `(Fn [T1 ... & TupleType] Ret)` splices the elements of `TupleType` into
the parameter list, and `(fn [p1 ... & args] expr)` binds `args` to a tuple of
the remaining arguments.

```clojure
(ns example)

(deftrait variadic []
  (decltype ParamTuple)
  (declmethod make-fn [] (Fn [& (ParamTuple this)] Int64)))

(impl [] (variadic) :v
  (deftype ParamTuple (tuple Int64 Int64))
  (defmethod make-fn []
    (fn [& args]
      (+ (get args 0) (get args 1)))))
```
```status
Success
```

```clojure
(ns example)

(deftrait bad-variadic []
  (declmethod m [] (Fn [& Int64 Float64] Int64)))
```
```status
ERROR: Expected exactly one element after &, but got [Int64 Float64] in parameter types of Fn in (deftrait bad-variadic [] ...)
```

```clojure
(ns example)

(deftrait bad-variadic-fn []
  (declmethod m [] (Fn [Int64] Int64)))

(impl [] (bad-variadic-fn) :v
  (defmethod m []
    (fn [& a b] a)))
```
```status
ERROR: Expected exactly one parameter name after &, but got [a b] in definition of method m in (impl [] (bad-variadic-fn) ...)
```
