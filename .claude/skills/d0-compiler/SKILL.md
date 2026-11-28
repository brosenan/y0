---
name: d0-compiler
description: Adding D0 language features to the compiler in this repo (d0/src/d0/compiler.clj, d0/doc/*-d0spec.md). Use when implementing code generation for a new D0 expression/form (translating D0 to Clojure) and extending the executable Markdown compiler spec with examples. Covers the d0spec-as-tests workflow, the compile-form multimethod idiom, and the static-semantics/syntax-quote/block-adjacency gotchas. Complements the d0-y0-language skill (static semantics).
---

# D0 compiler work (code generation)

The D0 compiler translates a D0 program (paired with a decorated source-language
AST produced by `y0`) into runnable Clojure code. It is specified and tested by
executable Markdown specs in `d0/doc/*-d0spec.md` and Midje runtime tests in
`d0/test/d0/`.

## Architecture

- `d0/src/d0/pattern.clj`: AST pattern matching (`match-pattern`, `match-concrete`,
  `match-impl`, `select-best-impl`) and specificity ranking.
- `d0/src/d0/dast.clj`: Extracts `d0.pred/*` trait/decl/impl facts from `d0-ps`
  (`extract-registry`), queries DAST `:matches` with `src-ps` fallback
  (`query-dast-match`), and dispatches `with` / global `impl`s + `match-def`
  (`dispatch-impl`, `resolve-impl-member`).
- `d0/src/d0/compile_time.clj`: Compile-time constant evaluation (`eval-const`),
  type evaluation (`eval-type`), Java static varargs inspection (`varargs-call-info`),
  and deterministic `defrecord` interning for structs and tuples (`intern-record!`).
- `d0/src/d0/compiler.clj`: Main codegen (`compile`, `compile-form`, `compile-expr`),
  call-by-name method inlining, hygienic local naming (`alloc-local-name`),
  `&` tuple/struct splicing, and automatic cycle-breaking outlining (`declare` +
  `defn` with lambda-lifting for captured outer locals).
- `d0/src/d0/main.clj`: Runs `*-d0spec.md` specs or compiles a source file via
  `--compile <d0-file> <src-lang> <src-file> [--root <name>] [--ns <ns-name>]`.
- `d0/examples/c0.d0`: Complete MVP dynamic semantics for $C_0$.

## Test workflow

- The shell resets to the repo root (`/home/boaz/clj/y0`) between calls.
  **Always `cd /home/boaz/clj/y0/d0` first.**
- Run compiler specs directly (fast iteration):
  ```
  cd /home/boaz/clj/y0/d0 && lein run -m d0.main doc/*-d0spec.md
  ```
- Compile a C0 file from the CLI:
  ```
  cd /home/boaz/clj/y0/d0 && lein run -m d0.main --compile examples/c0.d0 c0 path/to/prog.c0 --root main
  ```
- Full suite: `bash d0/test.sh` runs `y0.main` (static `*-spec.md`), `d0.main`
  (`*-d0spec.md`), then `lein midje` (unit + runtime E2E tests).
- Regenerate test docs: `bash d0/create-docs.sh`.

## d0spec (`*-d0spec.md`) format — these ARE the tests

Each example is three fenced blocks, and **the `clojure` block must immediately
follow the `go` block** (the state machine abandons the example if anything —
even a blank line — sits between them). Prose may precede the `go` block:

    ```wisp
    (ns example)

    (root-expr test [node]
      <D0 expr under test>)
    ```

    ```go
    int64 test() { return 0; }
    ```
    ```clojure
    (clojure.core/defn test []
      <expected generated Clojure>)
    ```

- The `wisp` block holds D0 source (reusable across following `go`/`clojure` pairs).
- The `go` (c0) block holds the C0 program whose `test()` call is passed as `node`.
- The `clojure` block is the exact expected output compared with `deep-diff2`
  and verified with `eval` (`compiles?`).

## Implementing a form in compiler.clj

Codegen uses the `compile-form` multimethod dispatching on the **qualified head
symbol as a string** (e.g. `"d0.core/if"`, `"d0.core/let"`, `"d0.core/with"`,
`"d0.core/new"`, `"d0.core/get"`, `"d0.core/call"`, `"d0.core/const"`). Method
calls and `defconst` references dispatch in `compile-expr` via `:registry`.
Each `compile-form` method returns `(fn [state] ...)` producing a `y0.status`
value (`ok` / `{:err ...}`); compose sub-results with `let-s`.

### Supported D0 Features
- Literals: int, float, bool (`true`/`false`), string
- Control & binding: `let` (hygienic deterministic naming), `if`, `with` (scoped
  lexical/concrete-node/wildcard `impl`s capturing `:nodes`, `:bindings`, `:call-stack`)
- Operators: `+`, `-`, `*`, `/`, `rem`, `min`, `max`, `=`, `not=`, `>`, `<`, `>=`, `<=`,
  `and`, `or`, `not` (including `&` tuple splicing)
- Traits & AST dispatch: `deftrait`, `impl` (keywords, symbols, lists/vectors, `&`
  variadics, wildcards), `match-def` / `:no-default-defs`, call-by-name inlining,
  automatic cycle-breaking extraction (`declare` + `defn` + lambda-lifting)
- Compile-time evaluation & types: `declconst`/`defconst`, `const`, `literal`,
  `literal-name`, `decltype`/`deftype`, primitives, `tuple` (`TupleN` `defrecord`),
  `struct` (`Struct_<fields>` `defrecord`), `new`, `get`, `java`, static `call`
  (with varargs packing and `&` splicing)
- Entry points: `root-expr` with symbol or string names and runtime parameters

## Gotchas

1. **Static semantics run first.** New surface keywords must be added to
   `:root-symbols` in `d0/lang-conf.edn` and validated in `d0/d0.y0`.
2. **Syntax-quote qualification.** `` `let `` / `` `defn `` / `` `defrecord ``
   qualify to `clojure.core/*`, whereas special forms (`if`, `new`) stay bare.
3. **Frame IDs & call-by-name stacks.** `frame-id` includes `{:method :node-key :with-id}`
   where `:node-key` pairs source location with structural value (so wrapper nodes
   like `[:expr [:int 10]]` don't collide with `[:int 10]`), and closures (`param-thunks`
   and `with` entries) preserve their lexical `:call-stack` to prevent false cycles.
4. **clj-kondo false positives.** `let-s` bindings report as "Unresolved symbol"
   in clj-kondo; ignore them.
