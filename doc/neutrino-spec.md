# Neutrino Language Specification

This document specifies the static semantics of **Neutrino**, as defined in
[neutrino.y0](neutrino.md). Neutrino is a purely functional, linearly-typed
programming language featuring algebraic data types (`struct` and `union`),
immutable borrowing (`&T`) and dereferencing (`*e`), type classes with
**fully-parametric** instances, single-use (`->`) and multi-use (`~>`) lambdas,
and syntactic sugar (`if`, `.`, `<<`, list literals).

Every example block below is checked against `y0_test/neutrino.y0` using the
`neutrino` language configuration in `lang-conf.edn`.

Language: `neutrino`

## 1. Simple Expressions and Assertions

An `assert` statement checks that its expression has type `bool`.

```neutrino
assert true;
assert false;
assert 42 == 42;
assert 1 + 1 == 2;
assert 1.0 + 2.5 == 3.5;
assert "hello" + ", " + "world" == "hello, world";
assert 1 < 2 && 3 >= 3 || not false;
assert -5 == 0 - 5;
```
```status
Success
```

Passing a non-`bool` expression to `assert` is a type error.

```neutrino
assert 42;
```
```status
ERROR: Type mismatch: expression 42 expected to be bool, inferred int64 in assert 42;
```

Operands of `==` and arithmetic operators must have the same type.

```neutrino
assert 42 == "the answer";
```
```status
ERROR: Type mismatch: expression "the answer" expected to have type int64 , inferred string in assert 42 == "the answer";
```

```neutrino
assert 1.0 + 1.0 == 2;
```
```status
ERROR: Type mismatch: expression 2 expected to have type float64 , inferred int64 in assert 1.0 + 1.0 == 2;
```

Logical operators require `bool` operands.

```neutrino
assert 1 && true;
```
```status
ERROR: Type mismatch: expression 1 expected to be bool, inferred int64 in assert 1 && true;
```

## 2. Simple Functions and Type Signatures

Monomorphic functions whose parameter types are determined by their body do not
require an explicit `declare`.

```neutrino
fn inc(x) = x + 1;
assert inc(3) == 4;
```
```status
Success
```

Calling a function with an argument of the wrong type, or using its result at
the wrong type, is rejected.

```neutrino
fn inc(x) = x + 1;
assert inc("hello") == 4;
```
```status
ERROR: Type mismatch: expression "hello" expected to have type int64 , inferred string in assert inc("hello") == 4;
```

```neutrino
fn inc(x) = x + 1;
assert inc(3);
```
```status
ERROR: Type mismatch: expression inc(3) expected to be bool, inferred int64 in assert inc(3);
```

When parameter types cannot be inferred from the body alone (as in `x + x`,
which could be `int64`, `float64`, or `string`), an explicit `declare` is
required.

```neutrino
fn double(x) = x + x;
```
```status
ERROR: Cannot infer the type of argument x . Please provide an explicit declaration. in fn double(x) = x + x;
```

Providing `declare` resolves the ambiguity.

```neutrino
declare double(float64) -> float64;
fn double(x) = x + x;
assert double(3.0) == 6.0;
```
```status
Success
```

A function body that disagrees with its `declare` signature is rejected.

```neutrino
declare f(float64) -> float64;
fn f(x) = x + 2;
```
```status
ERROR: Type mismatch: expression 2 expected to have type float64 , inferred int64 in fn f(x) = x + 2;
```

Function parameters must be l-values; literals are not valid patterns.

```neutrino
fn f(2) = 3;
```
```status
ERROR: Expected l-value of type _ , found literal 2 in fn f(2) = 3;
```

Duplicate parameter names in the same header are rejected, pointing to the
previous binding.

```neutrino
declare f(int64, int64) -> int64;
fn f(a, a) = a;
```
```status
ERROR: Variable a has already been introduced in this context. Previous binding: a
```

Referencing an unbound variable is rejected.

```neutrino
declare f(int64) -> int64;
fn f(a) = b;
```
```status
ERROR: Undefined function b with arity 0 in fn f(a) = b;
```

Duplicate function definitions conflict and report the previous definition.

```neutrino
fn f(x) = x + 1;
fn f(x) = x + 2;
```
```status
ERROR: Conflicting definition for function f-1 . Previous definition: fn f(x) = x + 1;
```

## 3. Linear Typing

Values of non-basic types (such as `string`, structs, and data-carrying unions)
must be used **exactly once**. Basic types (`int64`, `float64`, `bool`,
references `&T`, and fieldless enum unions) may be used zero, one, or many
times.

Using a non-basic variable more than once is rejected, reporting the previous
consumption site.

```neutrino
declare f(string) -> bool;
fn f(s) = s == s;
```
```status
ERROR: Variable s of non-basic type string is used more than once; previous use: s == s
```

```neutrino
declare consume_str(string) -> int64;
fn consume_str(_) = 1;

declare bad(string) -> int64;
fn bad(s) = consume_str(s) + consume_str(s);
```
```status
ERROR: Variable s of non-basic type string is used more than once; previous use: consume_str(s)
```

Forgetting to consume a non-basic variable is also rejected.

```neutrino
declare f(string) -> bool;
fn f(s) = true;
```
```status
ERROR: Variable s of non-basic type string is not used in this context in fn f(s) = true;
```

To intentionally discard a deletable parameter, bind it with `_` (wildcard),
which requires its type to implement `delete`.

```neutrino
declare ignore_str(string) -> bool;
fn ignore_str(_) = true;
assert ignore_str("hello");
```
```status
Success
```

Types that do **not** implement `delete` (such as `io`) cannot be discarded
with `_` or `del`.

```neutrino
declare drop_io(io) -> bool;
fn drop_io(_) = true;
```
```status
ERROR: Type io is not an instance of class delete in fn drop_io(_) = true;
```

```neutrino
declare drop_io(io) -> bool;
fn drop_io(w) = true del w;
```
```status
ERROR: Type io is not an instance of class delete in fn drop_io(w) = true del w;
```

## 4. Struct Types

A `struct` defines a single-constructor algebraic data type, optionally
parameterized by type variables. Structs are constructed by calling their
constructor and accessed by destructuring patterns.

```neutrino
struct foo = foo(int64, string);
struct pair(A, B) = pair(A, B);

fn the_number(foo(n, _)) = n;
fn the_string(foo(_, s)) = s;

assert the_number(foo(3, "hello")) == 3;
assert the_string(foo(3, "hello")) == "hello";
assert (2 del foo(1, "world")) == 2;
```
```status
Success
```

Struct type parameters must be type variables.

```neutrino
struct bad_param(int64) = bad_param(int64);
```
```status
ERROR: Expected type variable in parameters of bad_param , found int64 in struct bad_param(int64) = bad_param(int64);
```

Only type variables introduced in the struct header may appear in its fields.

```neutrino
struct pair(T) = pair(X, Y);
```
```status
ERROR: Type variable X is not in scope in definition of pair in struct pair(T) = pair(X, Y);
```

Struct destructuring patterns must contain l-values, not literals.

```neutrino
struct foo = foo(int64, string);
fn bar(foo(n, "hello")) = n;
```
```status
ERROR: Expected l-value of type string , found literal "hello" in fn bar(foo(n, "hello")) = n;
```

A struct containing a non-deletable field (such as `io`) does **not**
automatically derive `delete`.

```neutrino
struct world_box = world_box(io);
declare drop_box(world_box) -> bool;
fn drop_box(_) = true;
```
```status
ERROR: Type world_box is not an instance of class delete in fn drop_box(_) = true;
```

## 5. Union Types and `case` Expressions

A `union` defines a tagged sum type with one or more options.

```neutrino
union num_or_str = num(int64) | str(string);
union tree(T) = leaf(T) | node(tree(T), tree(T));
union foobar = foo_opt | bar_opt;

assert case num(3) {
    num(n) => n == 3;
    str(s) => s == "foo";
};

assert (3.14 del node(leaf("a"), leaf("b"))) == 3.14;
```
```status
Success
```

Fieldless unions (like `bool` and `foobar`) are automatically instances of
`basic_type` and can be used zero or more times.

```neutrino
union foobar = foo_opt | bar_opt | baz_opt;

declare check(T) -> bool where T : basic_type;
fn check(x) = true;

assert check(foo_opt);
assert check(bar_opt);
assert check(baz_opt);
```
```status
Success
```

Union type parameters must be type variables, and fields may only reference
introduced type variables.

```neutrino
union bad_union(X, 42) = opt_a | opt_b;
```
```status
ERROR: Expected type variable in parameters of bad_union , found 42 in union bad_union(X, 42) = opt_a | opt_b;
```

```neutrino
union bad_union(X) = opt_a(Y) | opt_b(X);
```
```status
ERROR: Type variable Y is not in scope in definition of bad_union in union bad_union(X) = opt_a(Y) | opt_b(X);
```

Built-in union types `maybe(T)`, `list(T)`, `result(T)`, and `bool` work with
`case` and `if` expressions.

```neutrino
fn increment_or_zero(m) = case m {
    just(n) => n + 1;
    none => 0;
};

declare list_sum(list(int64)) -> int64;
fn list_sum(l) = case l {
    [] => 0;
    [head | tail] => head + list_sum(tail);
};

fn delta(n) = if n == 0 { 1 } else { 0 };

assert increment_or_zero(just(3)) == 4;
assert increment_or_zero(none) == 0;
assert list_sum([1, 2, 3]) == 6;
assert delta(0) == 1;
```
```status
Success
```

`case` requires a union type, must cover all options in exact declaration
order, must match each option's arity, and must agree on branch types and
linear consumption across every branch.

```neutrino
assert case 2 {
    1 => false;
    2 => true;
};
```
```status
ERROR: Expected union type expression, found 2 of non-union type int64 in assert case 2 { ... };
```

```neutrino
union foobar = foo_opt | bar_opt;
assert case foo_opt {
    foo_opt => true;
};
```
```status
ERROR: Incomplete case expression case foo_opt { ... } for type foobar . Missing case: bar_opt in assert case foo_opt { ... };
```

```neutrino
union foobar = foo_opt | bar_opt;
assert case foo_opt {
    bar_opt => false;
    foo_opt => true;
};
```
```status
ERROR: Expected case foo_opt , found bar_opt in assert case foo_opt { ... };
```

```neutrino
union num_or_str = num(int64) | str(string);
assert case num(3) {
    num(n1, n2) => n1 == 3;
    str(s) => s == "foo";
};
```
```status
ERROR: Expected num to have arity 1 , found 2 in assert case num(3) { ... };
```

```neutrino
union num_or_str = num(int64) | str(string);
assert case num(3) {
    num(n) => n == 3;
    str(s) => 42;
};
```
```status
ERROR: Type mismatch in case branch: 42 expected to have type bool , inferred int64 in assert case num(3) { ... };
```

```neutrino
union foobar = foo(string) | bar(string);
assert case foo("bar") {
    foo(s) => s == "foo";
    bar(s) => true;
};
```
```status
ERROR: Variable s of non-basic type string is not used in this context in assert case foo("bar") { ... };
```

Outer linear variables must also be consumed consistently across all branches of `if`/`case`.

```neutrino
declare maybe_use(bool, string) -> bool;
fn maybe_use(c, s) = if c { s == "hi" } else { true };
```
```status
ERROR: In branch true : variable s of non-basic type string is not used; consumed in another branch at s == "hi" in fn maybe_use(c, s) = if c { s == "hi" } else { true };
```

```neutrino
union flag = on | off;
declare use_on_only(flag, string) -> bool;
fn use_on_only(fl, s) = case fl {
    on => s == "hi";
    off => true;
};
```
```status
ERROR: In branch off => true : variable s of non-basic type string is not used; consumed in another branch at s == "hi" in fn use_on_only(fl, s) = case fl { ... };
```

## 6. References, Borrowing, and Dereferencing

References (`&T`) are `basic_type` values and may be used multiple times.
Destructuring references to unions and structs yields references to their
fields. Basic types behind a reference can be copied via `*`.

```neutrino
struct foo = foo(int64, string);

declare double_len(&string) -> int64;
fn double_len(s) = strlen(s) + strlen(s);

declare sum_lengths(&list(string)) -> int64;
fn sum_lengths(l) = case l {
    &[] => 0;
    &[s | l1] => strlen(s) + sum_lengths(l1);
};

declare bar(&foo) -> int64;
fn bar(&foo(n, s)) = strlen(s) + *n;

declare combine(int64, string, int64) -> int64;
fn combine(n1, _, n2) = n1 + n2;

fn borrow_then_consume(s) = combine(strlen(&s), s, strlen(&s));

assert borrow_then_consume("hello") == 10;
```
```status
Success
```

Dereferencing a reference to a non-basic type is rejected.

```neutrino
declare bad_deref(&string) -> bool;
fn bad_deref(s) = *s == "hello";
```
```status
ERROR: Type string is not an instance of class basic_type in fn bad_deref(s) = *s == "hello";
```

An owned linear variable cannot be both lent (`&s`) and consumed (`s`) in the
same step, regardless of argument order.

```neutrino
declare bar(&string, string) -> int64;
fn bar(_, _) = 4;
fn foo(s) = bar(&s, s);
```
```status
ERROR: Attempt to both consume and lend variable s in a single step in fn foo(s) = bar(&s, s);
```

```neutrino
declare bar(string, &string) -> int64;
fn bar(_, _) = 4;
fn foo(s) = bar(s, &s);
```
```status
ERROR: Attempt to both consume and lend variable s in a single step in fn foo(s) = bar(s, &s);
```

A variable cannot be borrowed after it has already been consumed in an earlier
sub-expression.

```neutrino
declare take_str(string) -> int64;
fn take_str(_) = 1;

declare pair_ints(int64, int64) -> int64;
fn pair_ints(a, b) = a + b;

declare bad(string) -> int64;
fn bad(s) = pair_ints(take_str(s), strlen(&s));
```
```status
ERROR: Variable s of non-basic type string cannot be borrowed after being consumed; previous use: take_str(s) in fn bad(s) = pair_ints(take_str(s), strlen(&s));
```

## 7. Type Classes and Fully-Parametric Instances

Type classes declare contracts of methods. Every `instance` head must be
**fully parametric**: a 0-arity concrete type (`int64`), a type constructor
applied to distinct type variables (`list(T)`, `map(S, F)`), a reference to a
type variable (`&T`), or a tuple of distinct type variables (`(A, B)`).

```neutrino
class T : named_type {
    type_name(T) -> string;
}

instance int64 : named_type {
    type_name(_) = "int64";
}

instance float64 : named_type {
    type_name(_) = "float64";
}

instance list(T) : named_type where T : named_type, T : delete {
    type_name(l) = case l {
        [] => "nil";
        [elem | _] => "list(" + type_name(elem) + ")";
    };
}

class T : ref_named {
    ref_type_name(&T) -> string;
}

instance string : ref_named {
    ref_type_name(_) = "string";
}

instance &T : named_type where T : ref_named {
    type_name(r) = ref_type_name(r);
}

declare greet_type(string, T) -> string where T : named_type;
fn greet_type(greeting, obj) = greeting + ", " + type_name(obj);

assert greet_type("hello", 3) == "hello, int64";
assert greet_type("hola", 3.0) == "hola, float64";
assert type_name([1, 2, 3]) == "list(int64)";
assert let << {
    s = "hi";
    type_name(&s) == "string" del s
};
```
```status
Success
```

### Type-Class and Instance Error Cases

A class self-type must be a free type variable.

```neutrino
class int64 : bad_class {
    m(int64) -> int64;
}
```
```status
ERROR: Expected instance type to be a free type variable in declaration of class bad_class , found int64 in class int64 : bad_class { ... }
```

Every class method must depend on the class self-type variable.

```neutrino
class F : foo {
    method1(F, int64) -> int64;
    method2(string) -> int64;
}
```
```status
ERROR: Type variable F cannot be inferred in this context in class F : foo { ... }
```

Non-parametric instance heads (`list(int64)`, `pair(T, T)`, `&int64`, bare `T`)
are rejected.

```neutrino
instance list(int64) : eq {
    (==)(a, b) = true del (a, b);
}
```
```status
ERROR: Instance head list(int64) must be fully parametric: type argument int64 must be a type variable in instance list(int64) : eq { ... }
```

```neutrino
struct pair(A, B) = pair(A, B);
instance pair(T, T) : eq {
    (==)(a, b) = true del (a, b);
}
```
```status
ERROR: Duplicate type parameter T . Previous occurrence: T
```

```neutrino
instance &int64 : eq {
    (==)(a, b) = *a == *b;
}
```
```status
ERROR: Instance head &int64 must be fully parametric: reference target int64 must be a type variable in instance &int64 : eq { ... }
```

```neutrino
class T : my_cls {
    m(T) -> bool;
}
instance T : my_cls {
    m(_) = true;
}
```
```status
ERROR: Instance head cannot be a bare type variable T in instance T : my_cls { ... }
```

Custom instances of `basic_type` are disallowed.

```neutrino
struct foo = foo(int64);
instance foo : basic_type {}
```
```status
ERROR: Cannot define custom instance for built-in class basic_type in instance foo : basic_type {}
```

Instantiating a non-existent class, omitting/reordering/adding methods, or
mismatched method body types are all rejected.

```neutrino
instance int64 : nonexistent {
    m(x) = x;
}
```
```status
ERROR: Type class nonexistent does not exist in instance int64 : nonexistent { ... }
```

```neutrino
class F : foo {
    method1(F, int64) -> int64;
    method2(F, string) -> string;
}
instance int64 : foo {
    method1(a, b) = a + b;
}
```
```status
ERROR: Instance int64 of class foo is missing method method2 with arity 2 in instance int64 : foo { ... }
```

```neutrino
class F : foo {
    method1(F, int64) -> int64;
    method2(F, string) -> string;
}
instance int64 : foo {
    method2(_, s) = s;
    method1(a, b) = a + b;
}
```
```status
ERROR: Expected method method1 in instance int64 of class foo , found method2 in instance int64 : foo { ... }
```

```neutrino
class F : foo {
    method1(F, int64) -> int64;
}
instance int64 : foo {
    method1(a, b) = a + b;
    extra(n) = n;
}
```
```status
ERROR: Instance int64 of class foo defines more methods than required by the class in instance int64 : foo { ... }
```

```neutrino
class F : foo {
    method1(F, int64) -> int64;
}
instance float64 : foo {
    method1(a, b) = a + b;
}
```
```status
ERROR: Type mismatch: expression b expected to have type float64 , inferred int64 in instance float64 : foo { ... }
```

### Type Inference Flow and Rigid Polymorphism

Constraints flow strictly left to right; uninferable type variables or reversed
chains are rejected, and polymorphic function bodies cannot specialize rigid
type parameters.

```neutrino
class X : conv(Y) {
    convert(X) -> Y;
}
declare chain(X) -> Z where X : conv(Y), Y : conv(Z);
fn chain(x) = convert(convert(x));
```
```status
Success
```

```neutrino
class X : conv(Y) {
    convert(X) -> Y;
}
declare bad_chain(X) -> Z where Y : conv(Z), X : conv(Y);
```
```status
ERROR: Type variable Y cannot be inferred in this context in declare bad_chain(X) -> Z where Y : conv(Z), X : conv(Y);
```

```neutrino
declare bad_ret(T1) -> T2;
```
```status
ERROR: Type variable T2 cannot be inferred in this context in declare bad_ret(T1) -> T2;
```

```neutrino
class T1 : rel(T2) {
    check_rel(T1) -> bool;
}
instance int64 : rel(T2) {
    check_rel(n) = n == 42;
}
```
```status
ERROR: Type variable T2 cannot be inferred in this context in instance int64 : rel(T2) { ... }
```

```neutrino
declare identity_plus_1(T) -> T;
fn identity_plus_1(x) = x + 1;
```
```status
ERROR: Type mismatch: expression 1 expected to have type T , inferred int64 in fn identity_plus_1(x) = x + 1;
```

```neutrino
class T : named_type {
    type_name(T) -> string;
}
declare greet_type(string, T) -> string where T : named_type;
fn greet_type(greeting, obj) = greeting + ", " + type_name(obj);

assert greet_type("hola", 3.0) == "hola, float64";
```
```status
ERROR: Type float64 is not an instance of class named_type in assert greet_type("hola", 3.0) == "hola, float64";
```

## 8. Lambdas (`->` and `~>`), Currying, and Pipelines

Single-use lambdas (`p -> body`) implement `(A -> R)` and are invoked with
`f![x]`. Multi-use lambdas (`p ~> body`) implement `(A ~> R)` and are invoked
by reference with `&f[x]`.

```neutrino
declare apply_once(F, int64) -> int64 where F : (int64 -> int64);
fn apply_once(f, n) = f![n];

fn greeting(g) = thing -> g + ", " + thing;
fn using_tuple = (x, y, z) -> x + y + z + 0;
fn by_currying = x -> y -> z -> x + y + z + 0;

declare update_first((T1, T2), F) -> (T1, T2) where F : (T1 -> T1);
fn update_first((x, y), f) = (f![x], y);

declare update_second((T1, T2), F) -> (T1, T2) where F : (T2 -> T2);
fn update_second((x, y), f) = (x, f![y]);

declare map_list(list(T1), F) -> list(T2) where F : (T1 ~> T2), F : delete, T2 : owned;
fn map_list(l, f) = case l {
    [] => [] del f;
    [x | xs] => [&f[x] | map_list(xs, f)];
};

assert apply_once(n -> n + 2, 3) == 5;
assert greeting("hello")!["world"] == "hello, world";
assert (s -> strlen(&s) del s)!["hello"] == 5;
assert using_tuple![(1, 2, 3)] == 6;
assert by_currying![1]![2]![3] == 6;
assert (2, 3).update_first(n -> n - 1).update_second(n -> n + 1) == (1, 4);
assert map_list([1, 2, 3], n ~> n + 1) == [2, 3, 4];
```
```status
Success
```

Lambda parameters and captures are linearly checked: forgetting to delete a
linear lambda parameter, passing a `->` lambda where `~>` is expected, or
consuming a captured non-basic variable inside a `~>` lambda are all rejected.

```neutrino
assert (s -> strlen(&s))!["hello"] == 5;
```
```status
ERROR: Variable s of non-basic type string is not used in this context in assert (s -> strlen(&s))!["hello"] == 5;
```

```neutrino
declare map_list(list(T1), F) -> list(T2) where F : (T1 ~> T2), F : delete, T2 : owned;
fn map_list(l, f) = case l {
    [] => [] del f;
    [x | xs] => [&f[x] | map_list(xs, f)];
};
assert map_list([1, 2, 3], n -> n + 1) == [2, 3, 4];
```
```status
ERROR: Type fn-once-int64-int64 is not an instance of class (A ~> R) in assert map_list([1, 2, 3], n -> n + 1) == [2, 3, 4];
```

```neutrino
assert (x ~> x + 1)![2] == 3;
```
```status
ERROR: Type fn-many-int64-int64 is not an instance of class (A -> R) in assert (x ~> x + 1)![2] == 3;
```

```neutrino
declare bad_invoke_arg(P, T) -> bool where P : (T ~> bool), P : delete, T : delete;
fn bad_invoke_arg(p, x) = &p[&x] del (p, x);
```
```status
ERROR: Type mismatch invoking P with []: expected argument of type T , found ref-T in fn bad_invoke_arg(p, x) = &p[&x] del (p, x);
```

```neutrino
declare bad_many(string) -> int64;
fn bad_many(s) = (x ~> strlen(&(s + x)))!["a"];
```
```status
ERROR: Can only take a reference to a variable, found s + x in fn bad_many(s) = (x ~> strlen(&(s + x)))!["a"];
```

```neutrino
fn bad_consume_in_many(s) = x ~> s + x + "";
```
```status
ERROR: Cannot consume captured variable s of non-basic type string inside invoke-many (~>) lambda in fn bad_consume_in_many(s) = x ~> s + x + "";
```

Borrowing a captured non-basic variable inside a `~>` lambda is valid.

```neutrino
fn add_len(s) = n ~> strlen(&s) + n;
assert let << {
    f = add_len("hello");
    (&f[1] + &f[2] == 13) del f
};
```
```status
Success
```

## 9. Comprehensive Examples

### Lazy Sequences (`map`, `filter`, `nth`, `last`)

```neutrino
class S : seq(T) {
    empty(&S) -> bool;
    next(S) -> maybe((T, S));
}

instance int64 : seq(int64) {
    empty(_) = false;
    next(n) = just((n, n + 1));
}

instance list(T) : seq(T) {
    empty(l) = case l {
        &[] => true;
        &[_ | _] => false;
    };
    next(l) = case l {
        [] => none;
        [head | tail] => just((head, tail));
    };
}

declare nth(S, int64) -> maybe(T) where S : seq(T), S : delete, T : delete;
fn nth(s, idx) = if idx == 0 {
    case next(s) {
        just((first, _)) => just(first);
        none => none;
    }
} else {
    case next(s) {
        just((_, rest)) => nth(rest, idx - 1);
        none => none;
    }
};

struct map(S, F) = map(S, F);

instance map(S, F) : seq(T2) where S : seq(T1), F : (T1 ~> T2), F : delete, T2 : owned {
    empty(&map(s, _)) = empty(s);
    next(map(s, f)) = case next(s) {
        just((head, tail)) => just((&f[head], map(tail, f)));
        none => none del f;
    };
}

struct filter(S, F) = filter(S, F);

instance filter(S, F) : seq(T) where S : seq(T), T : delete, F : (&T ~> bool), F : delete {
    empty(&filter(s, _)) = empty(s);
    next(filter(s, f)) = case next(s) {
        just((head, tail)) => if &f[&head] {
            just((head, filter(tail, f)))
        } else {
            next(filter(tail, f) del head)
        };
        none => none del f;
    };
}

declare last(S) -> maybe(T) where S : seq(T), T : delete;
declare last_or(S, T) -> T where S : seq(T), T : delete;

fn last(s) = case next(s) {
    just((head, tail)) => just(last_or(tail, head));
    none => none;
};

fn last_or(s, default) = case next(s) {
    just((head, tail)) => last_or(tail, head) del default;
    none => default;
};

assert [1, 2, 3].map(n ~> n + 2).nth(1) == just(4);
assert [1, 2, 3].filter(n ~> *n == 2).nth(0) == just(2);
assert [1, 2, 3, 4, 5].last == just(5);
assert [].last == none;
```
```status
Success
```

### Deep-Embedded Expression DSL

```neutrino
union expr(T) = c(T)
              | v(string)
              | plus(expr(T), expr(T))
              | minus(expr(T), expr(T))
              | zero;

declare lookup(&list((string, float64)), &string) -> maybe(float64);
fn lookup(l, key) = case l {
    &[] => none;
    &[&(k1, val) | rest] => if k1 == key {
        just(*val)
    } else {
        lookup(rest, key)
    };
};

instance maybe(T) : plus where T : plus, T : delete {
    (+)(a, b) = case a {
        just(a1) => case b {
            just(b1) => just(a1 + b1);
            none => none del a1;
        };
        none => none del b;
    };
}

instance maybe(T) : minus where T : minus, T : delete {
    (-)(a, b) = case a {
        just(a1) => case b {
            just(b1) => just(a1 - b1);
            none => none del a1;
        };
        none => none del b;
    };
}

declare eval(&expr(float64), &list((string, float64))) -> maybe(float64);
fn eval(e, bindings) = case e {
    &c(n) => just(*n);
    &v(var) => lookup(bindings, var);
    &plus(a, b) => eval(a, bindings) + eval(b, bindings);
    &minus(a, b) => eval(a, bindings) - eval(b, bindings);
    &zero => just(0.0);
};

instance expr(T) : plus {
    (+)(a, b) = plus(a, b);
}

instance expr(T) : minus {
    (-)(a, b) = minus(a, b);
}

declare depends_on(&expr(T), &string) -> bool;
fn depends_on(e, var) = case e {
    &c(_) => false;
    &v(var1) => var == var1;
    &plus(a, b) => depends_on(a, var) || depends_on(b, var);
    &minus(a, b) => depends_on(a, var) || depends_on(b, var);
    &zero => false;
};

declare solve_for(expr(T), expr(T), &string) -> expr(T) where T : delete;
fn solve_for(e1, e2, var) = case e1 {
    c(n) => minus(e2, c(n));
    v(name) => if &name == var {
        e2 del name
    } else {
        minus(e2, v(name))
    };
    plus(a, b) => if depends_on(&a, var) {
        solve_for(a, minus(e2, b), var)
    } else {
        solve_for(b, minus(e2, a), var)
    };
    minus(a, b) => if depends_on(&a, var) {
        solve_for(a, plus(e2, b), var)
    } else {
        solve_for(b, minus(a, e2), var)
    };
    zero => zero del e2;
};

declare solve_for(expr(T), &string) -> expr(T) where T : delete;
fn solve_for(e, var) = solve_for(e, zero, var);

assert let << {
    e = v("X") + c(2.0) - v("Y");
    bindings = [("X", 3.0), ("Y", 4.0)];
    eval(&e, &bindings) == just(1.0) del (e, bindings)
};

assert let << {
    e = v("X") + c(2.0) - v("Y");
    var = "T";
    not depends_on(&e, &var) del var del e
};

assert let << {
    var = "x";
    solved = solve_for(v("x") + v("y") - c(2.0), &var) del var;
    ctx = [("y", 3.0)];
    eval(&solved, &ctx) == just(-1.0) del (solved, ctx)
};
```
```status
Success
```

### Linear I/O and Pure Mock World

```neutrino
class W : io_world {
    w_print(W, string) -> (W, result(void));
    w_input(W) -> (W, result(string));
}

class P : proc(W, T) {
    do(W, P) -> (W, result(T));
}

struct print = print(string);
struct input = input;

instance print : proc(W, void) where W : io_world {
    do(w, print(s)) = w_print(w, s);
}

instance input : proc(W, string) where W : io_world {
    do(w, input) = w_input(w);
}

struct let_io(P, F, T) = let_io(P, F);

instance let_io(P, F, T1) : proc(W, T1)
    where P : proc(W, T), T : delete, F : (T -> NXT), F : delete, NXT : proc(W, T1) {
    do(w, let_io(op, f)) = let << {
        (w1, res) = do(w, op);
        case res {
            ok(val) => do(w1, f![val]);
            error(err) => (w1, error(err)) del f;
        }
    };
}

struct return(W, T) = return(T);

instance return(W, T) : proc(W, T) {
    do(w, return(val)) = (w, ok(val));
}

struct mock_world = mock_world(list(string), list(string));

instance mock_world : io_world {
    w_print(mock_world(inp, out), s) = (mock_world(inp, [s | out]), ok(void));
    w_input(mock_world(inp, out)) = case inp {
        [] => (mock_world([], out), error("Premature end of input"));
        [x | xs] => (mock_world(xs, out), ok(x));
    };
}

instance mock_world : eq {
    (==)(mock_world(i1, o1), mock_world(i2, o2)) = (i1, o1) == (i2, o2);
}

fn prompt(msg) = let_io << {
    _ = print(msg);
    ret = input;
    return(ret)
};

fn greet = let_io << {
    who = prompt("Who are you?");
    _ = print("Hello, " + who);
    return(void)
};

assert do(mock_world(["Neutrino"], []), greet) ==
    (mock_world([], ["Hello, Neutrino", "Who are you?"]), ok(void));
```
```status
Success
```

### Custom Collection as Invoke-Many (`~>`) Instance

```neutrino
declare lookup_ref(&list((K, V)), &K) -> maybe(&V) where K : ref_eq;
fn lookup_ref(entries, key) = case entries {
    &[] => none;
    &[&(k, v) | rest] => if k == key {
        just(v)
    } else {
        lookup_ref(rest, key)
    };
};

struct assoc_map(K, V) = assoc_map(list((K, V)));

instance assoc_map(K, V) : (&K ~> maybe(&V)) where K : ref_eq {
    ([])(&assoc_map(entries), key) = lookup_ref(entries, key);
}

declare get_or_zero(&assoc_map(string, int64), &string) -> int64;
fn get_or_zero(m, k) = case m[k] {
    just(v) => *v;
    none => 0;
};

assert let << {
    m = assoc_map([("a", 10), ("b", 20)]);
    k = "a";
    get_or_zero(&m, &k) == 10 del (m, k)
};
```
```status
Success
```

## 10. Multi-Module Imports

Types, constructors, type classes, instances, and functions defined in one
module can be imported into another via `import`.

In module `geom`:
```neutrino
struct point = point(int64, int64);

class T : norm {
    norm_sq(&T) -> int64;
}

instance point : norm {
    norm_sq(&point(x, y)) = *x * *x + *y * *y;
}

fn origin = point(0, 0);
```

Importing `geom` brings `point`, `norm`, `norm_sq`, and `origin` into scope:

```neutrino
import geom;

assert let << {
    p = origin;
    norm_sq(&p) == 0 del p
};
```
```status
Success
```

## 11. Occurs-Check (Infinite Type Rejection)

Self-application that would require an infinite type `F = (F -> R)` is safely
rejected by the occurs-check rather than diverging.

```neutrino
fn self_apply(f) = f![f];
```
```status
ERROR: Cannot infer the type of argument f . Please provide an explicit declaration. in fn self_apply(f) = f![f];
```

```neutrino
assert (f -> f![f])![1] == 1;
```
```status
ERROR: Type int64 is not an instance of class (A -> R) in assert (f -> f![f])![1] == 1;
```

```neutrino
assert (x -> [x | x])![1] == [1];
```
```status
ERROR: Type mismatch in list cons: tail x expected to have type list-_ , inferred _ in assert (x -> [x | x])![1] == [1];
```

## 12. Advanced Edge Cases

### Linear Shadowing in `case` Branches and `~>` Lambdas

Shadowing a previously consumed or read-only captured outer variable in a `case`
branch tracks inner and outer consumption states independently.

```neutrino
declare consume_s(string) -> int64;
fn consume_s(_) = 1;

declare shadow_after_consume(string, maybe(string)) -> int64;
fn shadow_after_consume(s, m) = consume_s(s) + case m {
    just(s) => consume_s(s);
    none => 0;
};

declare shadow_in_many(string) -> bool;
fn shadow_in_many(s) = let << {
    g = m ~> case m {
        just(s) => s == "a";
        none => strlen(&s) > 0;
    };
    &g[just("a")] del g
};

assert shadow_after_consume("x", just("y")) == 2;
assert shadow_in_many("hello");
```
```status
Success
```

Shadowing cannot leak a branch-local linear variable or erase an outer
variable's consumption state.

```neutrino
union two_strs = a(string) | b(string);
declare bad_leak_shadow(string, two_strs) -> bool;
fn bad_leak_shadow(s, x) = ((s == "hi") && case x {
    a(s) => true;
    b(s) => true;
}) && (s == "bye");
```
```status
ERROR: Variable s of non-basic type string is not used in this context in fn bad_leak_shadow(s, x) = ((s == "hi") && case x { ... }) && (s == "bye");
```

```neutrino
union two_strs = a(string) | b(string);
declare bad_double_outer(string, two_strs) -> bool;
fn bad_double_outer(s, x) = ((s == "hi") && case x {
    a(s) => s == "1";
    b(s) => s == "2";
}) && (s == "bye");
```
```status
ERROR: Variable s of non-basic type string is used more than once; previous use: s == "hi"
```

### Coinductive `delete` Fixpoint for Permuted Recursive Type Parameters

A recursive type whose type parameters are permuted in recursive occurrences
propagates `delete` requirements to every reachable type parameter.

```neutrino
union weird(A, B) = base(A) | rec(weird(B, A));
assert (1 del rec(base("hi"))) == 1;
```
```status
Success
```

```neutrino
union weird(A, B) = base(A) | rec(weird(B, A));
declare drop_weird(weird(int64, io)) -> bool;
fn drop_weird(_) = true;
```
```status
ERROR: Type io is not an instance of class delete in fn drop_weird(_) = true;
```

### Polymorphic Methods, Superclass Constraints, and Tuple Instances

Method-local polymorphic type variables remain distinct from instance type
parameters even when they share the same name `T`.

```neutrino
class F : pair_with {
    pair_with(F, T) -> (F, T);
}
instance list(T) : pair_with {
    pair_with(l, x) = (l, x);
}
assert pair_with([1, 2], "hi") == ([1, 2], "hi");
```
```status
Success
```

```neutrino
class F : bad_cons {
    bad_cons(F, T) -> F;
}
instance list(T) : bad_cons {
    bad_cons(l, x) = [x | l];
}
```
```status
ERROR: Type mismatch in list cons: tail l expected to have type list-T , inferred list-T in instance list(T) : bad_cons { ... }
```

Superclass constraints on `class` definitions are verified on `instance`
definitions and transitively assumed in polymorphic function bodies.

```neutrino
class T : base_cls {
    base_val(&T) -> int64;
}
class T : sub_cls where T : base_cls {
    sub_val(&T) -> int64;
}
struct box_n = box_n(int64);
instance box_n : base_cls {
    base_val(&box_n(n)) = *n;
}
instance box_n : sub_cls {
    sub_val(x) = base_val(x) + 1;
}
declare sum_both(&T) -> int64 where T : sub_cls;
fn sum_both(x) = base_val(x) + sub_val(x);

assert let << { b = box_n(5); sum_both(&b) == 11 del b };
```
```status
Success
```

```neutrino
class T : base_cls {
    base_val(T) -> int64;
}
class T : sub_cls where T : base_cls {
    sub_val(T) -> int64;
}
struct box_n = box_n(int64);
instance box_n : sub_cls {
    sub_val(box_n(n)) = n;
}
```
```status
ERROR: Type box_n is not an instance of class base_cls in instance box_n : sub_cls { ... }
```

Fully-parametric tuple instances work for user classes across distinct arities,
while non-parametric tuple heads and duplicates of built-in tuple instances are
rejected.

```neutrino
class T : show {
    show(T) -> string;
}
instance int64 : show {
    show(_) = "i";
}
instance (A, B) : show where A : show, B : show {
    show((a, b)) = show(a) + show(b);
}
instance (A, B, C) : show where A : show, B : show, C : show {
    show((a, b, c)) = show(a) + show(b) + show(c);
}
assert show((1, 2)) == "ii";
assert show((1, 2, 3)) == "iii";
```
```status
Success
```

```neutrino
class T : show {
    show(T) -> string;
}
instance (A, int64) : show {
    show((_, _)) = "x";
}
```
```status
ERROR: Instance head (A, int64) must be fully parametric: type argument int64 must be a type variable in instance (A, int64) : show { ... }
```

```neutrino
instance (A, B) : eq where A : delete, B : delete {
    (==)((a1, b1), (a2, b2)) = true del (a1, b1, a2, b2);
}
```
```status
ERROR: Conflicting instance for tuple type of built-in class eq in instance (A, B) : eq where A : delete, B : delete { ... }
```

### Deep Sequential `let <<` Chains and Cross-Module Union `case`

```neutrino
assert let << {
    a = 1; b = a + 1; c = b + 1; d = c + 1; e = d + 1; f = e + 1;
    g = f + 1; h = g + 1; i = h + 1; j = i + 1; k = j + 1; l = k + 1;
    l == 12
};
```
```status
Success
```

In module `palette`:
```neutrino
union color = red | green | blue;
struct swatch = swatch(int64);
class T : brightness {
    bright(T) -> int64;
}
```

```neutrino
import palette;

instance swatch : brightness {
    bright(swatch(n)) = n;
}

fn color_code(c) = case c {
    red => 1;
    green => 2;
    blue => 3;
};

assert color_code(green) == 2;
assert bright(swatch(99)) == 99;
```
```status
Success
```

### Built-in Function Arity Mismatch Diagnostics

Calling a built-in function or constructor (such as `just`) with the wrong number of arguments reports an explicit arity error anchored to the callee:

```neutrino
fn bad_just(a, b) = just(a, b);
```
```status
ERROR: Function just expects 1 argument(s), got 2 in fn bad_just(a, b) = just(a, b);
```

### Optional Type Annotations on Patterns (`pat : type`)

An undeclared `fn` (as well as lambda parameters, `let <<` bindings, and nested patterns) may optionally annotate any pattern with `: type` so input types can be fixed while still inferring the remaining parameters and the return type (useful when the return type involves anonymous closure types):

```neutrino
struct map_seq(Seq, F) = map_seq(Seq, F);
struct nat = nat(int64);

fn scale_shift(from: int64, step) =
    nat(0).
    map_seq(n ~> n * step + from);

assert let << {
    map_seq(nat(n), f) = scale_shift(10, 2);
    &f[n + 3] == 16 del f
};

fn add_annotated(x: int64, y) = x + y;
assert add_annotated(3, 4) == 7;

fn first_ref((a: &int64, _: &int64)) = *a;
assert let << {
    x = 42;
    y = 99;
    first_ref((&x, &y)) == 42
};
```
```status
Success
```

Annotating a pattern with a type that conflicts with an explicit `declare` reports a type mismatch:

```neutrino
declare expects_str(string) -> int64;
fn expects_str(s: int64) = s;
```
```status
ERROR: Type mismatch in pattern s : expected string , annotated as int64 in fn expects_str(s: int64) = s;
```

Annotating a pattern with an unknown type reports an error:

```neutrino
fn bad_ann(x: nonexistent) = x;
```
```status
ERROR: Unknown type nonexistent in fn bad_ann(x: nonexistent) = x;
```

### Dot Pipe Operator (`.`) Precedence and Interactions

The `.` pipe operator has postfix precedence alongside `[]`/`![]`: tighter than `*`, `+`, `<`, `==`, `-`, `*` (deref), and `not`, while `&` binds tighter so `&s.f` desugars to `f(&s)`. Float literals (`1.5`) remain unambiguous with `.` piping (`1.5.f`, `3.inc`).

```neutrino
fn inc(n: int64) = n + 1;
fn double_f(x: float64) = x * 2.0;
fn is_zero(n: &int64) = *n == 0;

assert 3.inc + 10 == 14;
assert -3.inc == -4;
assert 1.5.double_f == 3.0;
assert let << {
    x = 5;
    not &x.is_zero
};
```
```status
Success
```

### Number-to-String and Non-Newline I/O Primitives

`int64_to_string`, `float64_to_string`, and `io_write` are built-in primitives:

```neutrino
assert int64_to_string(42) == "42";
assert int64_to_string(-7) == "-7";
assert float64_to_string(1.5) == "1.5";

declare print_pair(io, int64, float64) -> io;
fn print_pair(w, n, x) = let << {
    (w1, _) = io_write(w, int64_to_string(n) + ":" + float64_to_string(x));
    w1
};
```
```status
Success
```

### Modulo Operator (`%`) and `mod` Type Class

`%` has multiplicative precedence alongside `*` and `/` and is backed by the built-in `mod` type class (with built-in instances for `int64` and `float64`, and user-definable instances via `(%)(a, b)`):

```neutrino
assert 17 % 5 == 2;
assert 10 % 2 == 0;
assert 1 + 17 % 5 == 3;
assert 5.5 % 2.0 == 1.5;

struct wrap_i(T) = wrap_i(T);
instance wrap_i(T) : mod where T : mod {
    (%)(wrap_i(a), wrap_i(b)) = wrap_i(a % b);
}
assert let << {
    wrap_i(r) = wrap_i(17) % wrap_i(5);
    r == 2
};
```
```status
Success
```

### Module-Level Declaration Completeness Checks

Every top-level `declare` in a module must have a matching `fn` definition before the end of the module; missing definitions are caught statically and point to the declaration:

```neutrino
declare missing_fn(int64, int64) -> int64;
```
```status
ERROR: Declared function missing_fn with arity 2 has no definition in declare missing_fn(int64, int64) -> int64;
```

### Localized Lambda Parameter and Body Type-Mismatch Diagnostics

When a lambda literal's inferred parameter or return type conflicts with the function type expected by a constraint, the diagnostic anchors directly to the lambda parameter or body:

```neutrino
declare apply_ref_pred(&int64, P) -> bool where P : (&int64 ~> bool), P : delete;
fn apply_ref_pred(x, p) = &p[x] del p;
fn take_val(n: int64) = n == 0;
fn bad_lam(x: &int64) = apply_ref_pred(x, n ~> take_val(n));
```
```status
ERROR: Type mismatch in lambda parameter n : inferred int64 , expected ref-int64 in fn bad_lam(x: &int64) = apply_ref_pred(x, n ~> take_val(n));
```

## 13. Safe Returned References, Borrow Origins, and `owned`

A function whose return type structurally contains a reference (`&T`, `maybe(&T)`,
a struct with a reference field, etc.) may only do so if its **first parameter**
is reference-bearing, and the returned reference must originate from that first
parameter. Call sites track borrow origins forward, enabling non-lexical reuse
after a reference's last use while rejecting dangling references and aliasing
clashes.

```neutrino
struct box_pair(A, B) = bpair(A, B);

declare get_first(&box_pair(A, B)) -> &A;
fn get_first(&bpair(a, _)) = a;

declare get_first_with_key(&box_pair(A, B), &string) -> &A;
fn get_first_with_key(&bpair(a, _), k) =
    if strlen(k) > 0 { a } else { a };

declare consume_box(box_pair(string, int64)) -> int64;
fn consume_box(bpair(s, n)) = strlen(&s) + n del s;

// Valid: transitive borrow, deleting arg 1 while keeping arg 0's borrow live,
// and consuming owner after last use of the derived reference (non-lexical).
assert let << {
    p = bpair("hello", 7);
    k = "key";
    r = get_first_with_key(&p, &k);
    n = strlen(r) del k;
    m = consume_box(p);
    n + m == 17
};

// Valid: safe higher-order helper with explicit `R : owned`.
declare with_local_owned(F) -> R where F : (&int64 -> R), R : owned;
fn with_local_owned(f) = let << {
    x = 42;
    f![&x]
};
assert with_local_owned(r -> *r + 1) == 43;
```
```status
Success
```

Returning a reference from a function with no parameters or a non-reference
first parameter is rejected at declaration time:

```neutrino
declare no_params_ref() -> &int64;
```
```status
ERROR: Function no_params_ref returns a reference type ref-int64 and must take a reference as its first parameter in declare no_params_ref() -> &int64;
```

```neutrino
declare bad_first_param(int64, &int64) -> &int64;
```
```status
ERROR: Function bad_first_param returns a reference type ref-int64 , so its first parameter must be a reference, found int64 in declare bad_first_param(int64, &int64) -> &int64;
```

Returning a reference originating from a parameter other than the first is
rejected in the function body:

```neutrino
declare pick_second(&int64, &int64) -> &int64;
fn pick_second(a, b) = b;
```
```status
ERROR: Returned reference in b must originate from the first parameter, not another parameter in fn pick_second(a, b) = b;
```

Returning a reference to a local variable—or taking `&r` of a reference
parameter's own stack slot—is rejected:

```neutrino
declare leak_local(&int64) -> &int64;
fn leak_local(_) = let << { x = 42; &x };
```
```status
ERROR: Cannot return reference to local variable x in fn leak_local(_) = let << { x = 42; &x };
```

```neutrino
declare leak_param_slot(&int64) -> &(&int64);
fn leak_param_slot(r) = &r;
```
```status
ERROR: Cannot return reference to local variable r in fn leak_param_slot(r) = &r;
```

Using a derived reference after its owner has been consumed is rejected:

```neutrino
struct box_pair(A, B) = bpair(A, B);
declare get_first(&box_pair(A, B)) -> &A;
fn get_first(&bpair(a, _)) = a;
declare consume_box(box_pair(string, int64)) -> int64;
fn consume_box(bpair(s, n)) = strlen(&s) + n del s;

fn bad_uaf(p: box_pair(string, int64)) = let << { r = get_first(&p); n = consume_box(p); strlen(r) + n };
```
```status
ERROR: Reference r cannot be used after p was consumed; previous use: consume_box(p) in fn bad_uaf(p: box_pair(string, int64)) = let << { r = get_first(&p); n = consume_box(p); strlen(r) + n };
```

Consuming an owner while passing a derived reference to it in the same step
(including `r del p`) is rejected:

```neutrino
struct box_pair(A, B) = bpair(A, B);
declare get_first(&box_pair(A, B)) -> &A;
fn get_first(&bpair(a, _)) = a;
declare take_both(box_pair(string, int64), &string) -> int64;
fn take_both(p, r) = strlen(r) del p;

fn bad_alias(p: box_pair(string, int64)) = take_both(p, get_first(&p));
```
```status
ERROR: Attempt to both consume and lend variable p in a single step in fn bad_alias(p: box_pair(string, int64)) = take_both(p, get_first(&p));
```

Closures capturing a borrowed reference inherit its borrow origin and cannot
be used after the owner is consumed:

```neutrino
struct box_pair(A, B) = bpair(A, B);
declare get_first(&box_pair(A, B)) -> &A;
fn get_first(&bpair(a, _)) = a;
declare consume_box(box_pair(string, int64)) -> int64;
fn consume_box(bpair(s, n)) = strlen(&s) + n del s;

fn bad_closure_uaf(p: box_pair(string, int64)) = let << { r = get_first(&p); f = n: int64 ~> strlen(r) + n; n = consume_box(p); &f[0] + n };
```
```status
ERROR: Reference f cannot be used after p was consumed; previous use: consume_box(p) in fn bad_closure_uaf(p: box_pair(string, int64)) = let << { r = get_first(&p); f = n: int64 ~> strlen(r) + n; n = consume_box(p); &f[0] + n };
```

Higher-order smuggling of a local reference via an unconstrained rigid return
type variable is rejected:

```neutrino
declare with_local_bad(F) -> R where F : (&int64 -> R);
fn with_local_bad(f) = let << { x = 42; f![&x] };
```
```status
ERROR: Cannot return reference to local variable x in fn with_local_bad(f) = let << { x = 42; f![&x] };
```

And passing a ref-returning `~>` collection to a function requiring `T2 : owned`
(such as `map_list`) is rejected at the call site:

```neutrino
declare lookup_ref(&list((K, V)), &K) -> maybe(&V) where K : ref_eq;
fn lookup_ref(entries, key) = case entries {
    &[] => none;
    &[&(k, v) | rest] => if k == key { just(v) } else { lookup_ref(rest, key) };
};
struct assoc_map(K, V) = assoc_map(list((K, V)));
instance assoc_map(K, V) : (&K ~> maybe(&V)) where K : ref_eq {
    ([])(&assoc_map(entries), key) = lookup_ref(entries, key);
}
declare map_list(list(T1), F) -> list(T2) where F : (T1 ~> T2), F : delete, T2 : owned;
fn map_list(l, f) = case l {
    [] => [] del f;
    [x | xs] => [&f[x] | map_list(xs, f)];
};
fn bad_map_assoc() = let << { m = assoc_map([("a", 1)]); k = "a"; res = map_list([&k], m); res del k };
```
```status
ERROR: Type maybe-ref-int64 is not an instance of class owned in fn bad_map_assoc() = let << { m = assoc_map([("a", 1)]); k = "a"; res = map_list([&k], m); res del k };
```

## 14. Linear Arrays (`array(T)`)

`array(T)` is a built-in linear, contiguous heap-allocated array type with
built-in instances for `delete` (when `T : delete`), `(int64 ~> &T)` (enabling
`&arr[i]`), `ref_eq` (when `T : ref_eq`), and `eq` (when `T : eq, T : delete`).
Element types are inferred directly from the initializer (`array(n, i ~> ...)`
or `array_fill(n, val)`).

```neutrino
// Type inference, indexing (&arr[i] and array_get), in-place mutation,
// chaining, non-lexical borrow reuse, swap, update, eq, ref_eq, and delete.
assert let << {
    a = array(4, i ~> i * 10);
    r = array_get(&a, 2);
    v = *r;
    a2 = a.array_set(0, v + *&a[1]);
    a3 = a2.array_update(3, x -> x + 1);
    (a4, old) = a3.array_swap(1, 99);
    ok = (&a4.array_len == 4) && (*&a4[0] == 30) && (old == 10) && (*&a4[1] == 99) && (*&a4[3] == 31);
    ok del a4
};

// array_fill for basic_type elements, eq and ref_eq:
assert let << {
    b1 = array_fill(3, true);
    b2 = array_fill(3, true);
    same_ref = &b1 == &b2;
    same_val = b1 == b2;
    same_ref && same_val
};

// Linear element types (string, list, nested array):
assert let << {
    names = array(2, i ~> if i == 0 { "alice" } else { "bob" });
    n0 = strlen(&names[0]);
    names2 = names.array_set(0, "carol");
    n1 = strlen(&names2[0]);
    (n0 + n1 == 10) del names2
};

// Non-deletable linear element types work with array_swap and array_update:
declare touch_io_array(array(io)) -> array(io);
fn touch_io_array(arr) = let << {
    arr2 = arr.array_update(0, w -> w);
    arr2
};
```
```status
Success
```

Linearity, `basic_type`, `delete`, `owned`, and borrow-origin safety are all
enforced on `array(T)`:

```neutrino
fn leak_array() = let << { a = array_fill(4, 0); 1 };
```
```status
ERROR: Variable a of non-basic type array-int64 is not used in this context in fn leak_array() = let << { a = array_fill(4, 0); 1 };
```

```neutrino
fn bad_fill_string() = array_fill(3, "hi");
```
```status
ERROR: Type string is not an instance of class basic_type in fn bad_fill_string() = array_fill(3, "hi");
```

```neutrino
declare bad_set_io(array(io), io) -> array(io);
fn bad_set_io(a, w) = array_set(a, 0, w);
```
```status
ERROR: Type io is not an instance of class delete in fn bad_set_io(a, w) = array_set(a, 0, w);
```

```neutrino
fn bad_array_uaf() = let << { a = array(3, i ~> i); r = &a[0]; a2 = array_set(a, 0, 99); *r del a2 };
```
```status
ERROR: Reference r cannot be used after a was consumed; previous use: array_set(a, 0, 99) in fn bad_array_uaf() = let << { a = array(3, i ~> i); r = &a[0]; a2 = array_set(a, 0, 99); *r del a2 };
```

```neutrino
fn bad_array_from_array() = let << { a = array(3, i ~> i); array(3, a) };
```
```status
ERROR: Type ref-int64 is not an instance of class owned in fn bad_array_from_array() = let << { a = array(3, i ~> i); array(3, a) };
```
