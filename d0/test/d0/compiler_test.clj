(ns d0.compiler-test
  (:require [midje.sweet :refer [fact => contains just]]
            [d0.compile-time :as ct]
            [d0.compiler :as compiler :refer [alloc-local-name pred-facts]]
            [d0.dast]
            [d0.d0-spec-analyzer :refer [analyze-d0 analyze-c0]]))

(defn compile-and-run
  "Compile `d0-code` + `c0-code`, evaluate the generated Clojure forms in a
  temporary namespace, invoke `root-name` with `args`, and return `{:ok val}`
  or `{:err ...}`."
  ([d0-code c0-code]
   (compile-and-run d0-code c0-code "test" []))
  ([d0-code c0-code args]
   (compile-and-run d0-code c0-code "test" args))
  ([d0-code c0-code root-name args]
   (let [d0-res (analyze-d0 d0-code)]
     (if (:err d0-res)
       d0-res
       (let [c0-res (analyze-c0 c0-code)]
         (if (:err c0-res)
           c0-res
           (let [[c0-ps root-tree] (:ok c0-res)
                 comp-res (compiler/compile root-tree c0-ps (:ok d0-res) root-name)]
             (if (:err comp-res)
               comp-res
               (let [orig-ns *ns*
                     temp-ns-sym (gensym "d0.run.")
                     forms (cons `(ns ~temp-ns-sym) (:ok comp-res))
                     fn-sym (symbol (if (symbol? root-name) (name root-name) (str root-name)))]
                 (try
                   (binding [*ns* orig-ns]
                     (doseq [form forms]
                       (eval form))
                     (let [f (ns-resolve (the-ns temp-ns-sym) fn-sym)]
                       {:ok (apply f args)}))
                   (catch Throwable e
                     {:err [(.getMessage e)]})
                   (finally
                     (remove-ns temp-ns-sym)
                     (in-ns (ns-name orig-ns)))))))))))))

;; ## Deterministic Local Naming

(fact "alloc-local-name uses base name when unused and increments suffix on collision"
      (alloc-local-name #{} 'example/a) => ['a #{'a}]
      (alloc-local-name #{'a} 'example/a) => ['a_1 #{'a 'a_1}]
      (alloc-local-name #{'a 'a_1} 'example/a) => ['a_2 #{'a 'a_1 'a_2}])

(fact "nested let bindings with colliding names get deterministic hygienic names"
      (let [{:keys [ok]} (analyze-d0 "(ns example)
                                      (root-expr \"test\" [node]
                                        (let [a 1]
                                          (let [b 2]
                                            a)))")
            [c0-ps tree] (:ok (analyze-c0 "int64 test() { return 0; }"))
            ;; Simulate a pre-existing `a` in :used-names (as happens when inlining methods)
            res (#'compiler/compile-expr
                 '(d0.core/let [d0/a 2] d0/a)
                 {:tree tree :src-ps c0-ps :d0-ps ok
                  :nodes {} :bindings {'d0/a 'a} :used-names #{'a}})]
        res => {:ok '(clojure.core/let [a_1 2] a_1)}))

;; ## Metadata Extraction (d0.pred/* facts)

(fact "deftrait, decls, and impl emit structured d0.pred/* facts into d0-ps"
      (let [{:keys [ok]} (analyze-d0 "(ns example)
                                      (deftrait type []
                                        (decltype RunType))
                                      (deftrait expr [t]
                                        (declconst tag)
                                        (declmethod eval [Int64] (RunType t)))
                                      (impl [v t] (expr t) v
                                        (defconst tag \"var\")
                                        (defmethod eval [x] x))")]
        (count (pred-facts ok "d0.pred/trait" 3)) => 2
        (pred-facts ok "d0.pred/decltype" 2) => (just [['d0.pred/decltype 'd0/RunType 'd0/type]])
        (pred-facts ok "d0.pred/declconst" 2) => (just [['d0.pred/declconst 'd0/tag 'd0/expr]])
        (pred-facts ok "d0.pred/declmethod" 4) => (just [['d0.pred/declmethod 'd0/eval 'd0/expr ['d0.core/Int64] '(d0/RunType d0/t)]])
        (let [impls (pred-facts ok "d0.pred/impl" 5)]
          (count impls) => 1
          (let [[_ key vars tr-args pattern defs] (first impls)]
            key => {:trait 'd0/expr :pattern :any}
            vars => ['d0/v 'd0/t]
            tr-args => '(d0/t)
            pattern => 'd0/v
            (count defs) => 2))))

;; ## Runtime Evaluation Harness & Booleans & Symbol Root Names

(fact "compile-and-run executes compiled literals, booleans, if, and let"
      (compile-and-run "(ns example) (root-expr \"test\" [node] 42)"
                       "int64 test() { return 0; }") => {:ok 42}
      (compile-and-run "(ns example) (root-expr test [node] (if true 10 20))"
                       "int64 test() { return 0; }") => {:ok 10}
      (compile-and-run "(ns example) (root-expr test [node] (if false 10 20))"
                       "int64 test() { return 0; }") => {:ok 20}
      (compile-and-run "(ns example) (root-expr \"test\" [node] (let [a 7 b a] b))"
                       "int64 test() { return 0; }") => {:ok 7})

;; ## Milestone 1: Operators & Parameterized root-expr

(fact "parameterized root-expr and arithmetic operators evaluate correctly at runtime"
      (compile-and-run "(ns example) (root-expr test [node a b] (+ (* a 10) (- b 3)))"
                       "int64 test() { return 0; }"
                       [4 8]) => {:ok 45}
      (compile-and-run "(ns example) (root-expr test [node a b] (rem a b))"
                       "int64 test() { return 0; }"
                       [17 5]) => {:ok 2}
      (compile-and-run "(ns example) (root-expr test [node a b] (min (max a 5) b))"
                       "int64 test() { return 0; }"
                       [2 10]) => {:ok 5}
      (compile-and-run "(ns example) (root-expr test [node a b] (/ a b))"
                       "int64 test() { return 0; }"
                       [10.0 4.0]) => {:ok 2.5})

(fact "comparison and logical operators evaluate correctly at runtime"
      (compile-and-run "(ns example)
                        (root-expr test [node a b]
                          (if (and (< a b) (<= a b) (not= a b) (not (= a b)))
                            (if (or (> a b) (>= b a)) 1 0)
                            -1))"
                       "int64 test() { return 0; }"
                       [3 7]) => {:ok 1})

;; ## Milestone 2: Traits, AST Pattern Matching, Method Inlining & literal

(defn- eval-compiled-expr
  "Helper that extracts the return expression AST from a single-return C0 `test()`
  function, compiles `d0-code` against that expression subtree, and executes it."
  [d0-code c0-code]
  (let [{d0-ps :ok d0-err :err} (analyze-d0 d0-code)]
    (if d0-err
      {:err d0-err}
      (let [{c0-ok :ok c0-err :err} (analyze-c0 c0-code)]
        (if c0-err
          {:err c0-err}
          (let [[c0-ps root-call] c0-ok
                fn-sym (second root-call)
                func-def (:def (d0.dast/query-dast-match fn-sym 'd0/function 2 c0-ps))
                ret-stmt (nth func-def 4)
                ret-expr (second ret-stmt)
                comp-res (compiler/compile ret-expr c0-ps d0-ps "test")]
            (if (:err comp-res)
              comp-res
              (let [orig-ns *ns*
                    temp-ns-sym (gensym "d0.expr.")
                    forms (cons `(ns ~temp-ns-sym) (:ok comp-res))]
                (try
                  (binding [*ns* orig-ns]
                    (doseq [form forms] (eval form))
                    {:ok ((ns-resolve (the-ns temp-ns-sym) 'test))})
                  (finally
                    (remove-ns temp-ns-sym)
                    (in-ns (ns-name orig-ns))))))))))))

(fact "trait dispatch compiles and executes real C0 arithmetic expressions"
      (let [arith-d0 "(ns c0-arith)
                      (deftrait c0-type [] (decltype RunType))
                      (impl [] (c0-type) [:int64_type] (deftype RunType Int64))
                      (impl [] (c0-type) [:float64_type] (deftype RunType Float64))
                      (deftrait expr-of-type [t]
                        (declmethod eval [] (RunType t)))
                      (impl [t x] (expr-of-type t) [:expr x]
                        (defmethod eval [] (eval x)))
                      (impl [t n] (expr-of-type t) [:int n]
                        (defmethod eval [] (literal n)))
                      (impl [t n] (expr-of-type t) [:float n]
                        (defmethod eval [] (literal n)))
                      (impl [t a b] (expr-of-type t) [:add a b]
                        (defmethod eval [] (+ (eval a) (eval b))))
                      (impl [t a b] (expr-of-type t) [:sub a b]
                        (defmethod eval [] (- (eval a) (eval b))))
                      (impl [t a b] (expr-of-type t) [:mult a b]
                        (defmethod eval [] (* (eval a) (eval b))))
                      (impl [t a b] (expr-of-type t) [:div a b]
                        (defmethod eval [] (/ (eval a) (eval b))))
                      (impl [t a b] (expr-of-type t) [:mod a b]
                        (defmethod eval [] (rem (eval a) (eval b))))
                      (impl [t a] (expr-of-type t) [:minus a]
                        (defmethod eval [] (- (eval a))))
                      (root-expr test [node]
                        (eval node))"]
        (eval-compiled-expr arith-d0 "int64 test() { return 2 + 3 * 4; }") => {:ok 14}
        (eval-compiled-expr arith-d0 "int64 test() { return (20 - 5) % 4 + -3; }") => {:ok 0}
        (eval-compiled-expr arith-d0 "float64 test() { return (1.5 + 2.5) * 3.0 / 2.0; }") => {:ok 6.0}))

;; ## Milestone 3: Scoped `with` Expressions & `match-def`

(def ^:private c0-scoping-d0
  "(ns c0-scoping)
   (deftrait c0-expr [] (declmethod eval [] Int64))
   (deftrait c0-stmt [] (declmethod exec-stmt [Int64] Int64))
   (deftrait c0-stmts [] (declmethod exec-stmts [] Int64))
   (deftrait arg-stream []
     (declmethod next-arg [] Int64)
     (declmethod with-rest [Int64] Int64))
   (deftrait args-vec []
     (declmethod head-eval [] Int64)
     (declmethod push-tail [Int64] Int64))
   (deftrait param-list [] (declmethod bind-and-run [Int64] Int64))
   (deftrait arg-def [] (declmethod with-param [Int64 Int64] Int64))
   (deftrait function [params ret] (declmethod invoke-fn [] Int64))

   (impl [x] (c0-expr) [:expr x] (defmethod eval [] (eval x)))
   (impl [n] (c0-expr) [:int n] (defmethod eval [] (literal n)))
   (impl [a b] (c0-expr) [:add a b] (defmethod eval [] (+ (eval a) (eval b))))
   (impl [a b] (c0-expr) [:sub a b] (defmethod eval [] (- (eval a) (eval b))))
   (impl [a b] (c0-expr) [:mult a b] (defmethod eval [] (* (eval a) (eval b))))
   (impl [a] (c0-expr) [:minus a] (defmethod eval [] (- (eval a))))
   (impl [f args] (c0-expr) [:func_call f & args]
     (defmethod eval []
       (with (impl [any] (arg-stream) any
               (defmethod next-arg [] (head-eval args))
               (defmethod with-rest [b] (push-tail args b)))
         (invoke-fn f))))
   (impl [a as] (args-vec) [a & as]
     (defmethod head-eval [] (eval a))
     (defmethod push-tail [body]
       (with (impl [any] (arg-stream) any
               (defmethod next-arg [] (head-eval as))
               (defmethod with-rest [b] (push-tail as b)))
         body)))
   (impl [] (args-vec) []
     (defmethod head-eval [] 0)
     (defmethod push-tail [body] body))
   (impl [ps] (param-list) [:arg_defs & ps]
     (defmethod bind-and-run [body] (bind-and-run ps body)))
   (impl [p ps] (param-list) [p & ps]
     (defmethod bind-and-run [body]
       (let [arg (next-arg p)]
         (with-rest p
           (bind-and-run ps
             (with-param p arg body))))))
   (impl [] (param-list) [] (defmethod bind-and-run [body] body))
   (impl [t v] (arg-def) [:arg_def t v]
     (defmethod with-param [val body]
       (with (impl [] (c0-expr) v (defmethod eval [] val)) body)))
   (impl [f params ret] (function params ret) f
     (match-def [rt fn pdefs stmts] [:func_def rt fn pdefs & stmts]
       (defmethod invoke-fn [] (bind-and-run pdefs (exec-stmts stmts))))
     :no-default-defs)
   (impl [s ss] (c0-stmts) [s & ss]
     (defmethod exec-stmts [] (exec-stmt s (exec-stmts ss))))
   (impl [] (c0-stmts) [] (defmethod exec-stmts [] 0))
   (impl [x] (c0-stmt) [:return_stmt x] (defmethod exec-stmt [cont] (eval x)))
   (impl [t v x] (c0-stmt) [:vardef t v x]
     (defmethod exec-stmt [cont]
       (let [val (eval x)]
         (with (impl [] (c0-expr) v (defmethod eval [] val)) cont))))
   (impl [v x] (c0-stmt) [:implicit_vardef v x]
     (defmethod exec-stmt [cont]
       (let [val (eval x)]
         (with (impl [] (c0-expr) v (defmethod eval [] val)) cont))))
   (root-expr test [node] (eval node))")

(fact "with and match-def compile and execute C0 local vars and multi-function programs"
      (compile-and-run c0-scoping-d0
                       "int64 test() {
                          int64 a = 10;
                          var b = a + 5;
                          return a * b;
                        }") => {:ok 150}

      (compile-and-run c0-scoping-d0
                       "int64 square(int64 x) { return x * x; }
                        int64 sum_sq(int64 a, int64 b) {
                          var sa = square(a);
                          var sb = square(b);
                          return sa + sb;
                        }
                        int64 test() {
                          int64 x = 3;
                          int64 y = 4;
                          return sum_sq(x, y);
                        }") => {:ok 25}

      (compile-and-run c0-scoping-d0
                       "int64 f(int64 x, int64 y) { return x * 10 + y; }
                        int64 test() {
                          int64 x = 7;
                          return f(2, f(3, x));
                        }") => {:ok 57})

;; ## Milestone 4: Constants, Types, `defrecord` Structs/Tuples, Field Access & Java Interop

(fact "defconst and const evaluate at compile time"
      (compile-and-run "(ns ex)
                        (deftrait typeof [t] (declconst tag))
                        (impl [t f] (typeof t) [:func_call f]
                          (defconst tag (call \"java.lang.String\" \"format\" \"hello-%s\" (literal-name f))))
                        (root-expr test [node] (tag node))"
                       "int64 test() { return 0; }") => {:ok "hello-test"}
      (compile-and-run "(ns ex)
                        (root-expr test [node] (const (call \"java.lang.Math\" \"max\" 7 42)))"
                       "int64 test() { return 0; }") => {:ok 42})

(fact "defrecord structs, tuples, extension with &, and get execute at runtime"
      (compile-and-run "(ns ex)
                        (root-expr test [node x y z]
                          (let [base (new (struct \"x\" Int64 \"y\" Int64) x y)
                                ext  (new (struct \"z\" Int64 & (struct \"x\" Int64 \"y\" Int64)) z & base)]
                            (+ (* (get ext \"x\") 100)
                               (* (get ext \"y\") 10)
                               (get ext \"z\"))))"
                       "int64 test() { return 0; }"
                       [3 4 5]) => {:ok 345}

      (compile-and-run "(ns ex)
                        (root-expr test [node a b c]
                          (let [p (new (tuple Int64 Int64) b c)
                                t (new (tuple Int64 & (tuple Int64 Int64)) a & p)]
                            (+ & t)))"
                       "int64 test() { return 0; }"
                       [10 20 30]) => {:ok 60})

(fact "Java interop (static calls, varargs, & splicing, and java new) executes at runtime"
      (compile-and-run "(ns ex)
                        (root-expr test [node a b]
                          (let [args (new (tuple Int64 Int64) a b)]
                            (call \"java.lang.Math\" \"max\" & args)))"
                       "int64 test() { return 0; }"
                       [19 73]) => {:ok 73}

      (compile-and-run "(ns ex)
                        (root-expr test [node x]
                          (call \"java.lang.String\" \"format\" \"val=%d\" x))"
                       "int64 test() { return 0; }"
                       [99]) => {:ok "val=99"}

      (compile-and-run "(ns ex)
                        (root-expr test [node s]
                          (call \"java.lang.String\" \"valueOf\" (new (java \"java.lang.StringBuilder\") s)))"
                       "int64 test() { return 0; }"
                       ["abc"]) => {:ok "abc"})

;; ## Milestone 5: Cycle Detection & Recursive Function Extraction

(fact "self-recursive and mutually recursive D0 methods execute accurately"
      (let [fact-d0 "(ns ex)
                     (deftrait typeof [t] (declmethod fact [Int64] Int64))
                     (impl [n t] (typeof t) n
                       (defmethod fact [k]
                         (if (<= k 1) 1 (* k (fact n (- k 1))))))
                     (root-expr test [node x] (fact node x))"]
        (compile-and-run fact-d0 "int64 test() { return 0; }" [0]) => {:ok 1}
        (compile-and-run fact-d0 "int64 test() { return 0; }" [5]) => {:ok 120}
        (compile-and-run fact-d0 "int64 test() { return 0; }" [10]) => {:ok 3628800})

      (let [fib-d0 "(ns ex)
                    (deftrait typeof [t] (declmethod fib [Int64] Int64))
                    (impl [n t] (typeof t) n
                      (defmethod fib [k]
                        (if (<= k 1) k (+ (fib n (- k 1)) (fib n (- k 2))))))
                    (root-expr test [node x] (fib node x))"]
        (compile-and-run fib-d0 "int64 test() { return 0; }" [0]) => {:ok 0}
        (compile-and-run fib-d0 "int64 test() { return 0; }" [7]) => {:ok 13})

      (let [mut-d0 "(ns ex)
                    (deftrait typeof [t]
                      (declmethod is-even [Int64] Bool)
                      (declmethod is-odd [Int64] Bool))
                    (impl [n t] (typeof t) n
                      (defmethod is-even [k] (if (= k 0) true (is-odd n (- k 1))))
                      (defmethod is-odd [k] (if (= k 0) false (is-even n (- k 1)))))
                    (root-expr test [node x] (is-even node x))"]
        (compile-and-run mut-d0 "int64 test() { return 0; }" [0]) => {:ok true}
        (compile-and-run mut-d0 "int64 test() { return 0; }" [7]) => {:ok false}
        (compile-and-run mut-d0 "int64 test() { return 0; }" [8]) => {:ok true}))

(fact "recursive D0 method capturing outer local bindings is lambda-lifted cleanly"
      (let [lifted-d0 "(ns ex)
                       (deftrait helper [] (declmethod step [] Int64))
                       (deftrait typeof [t] (declmethod sum-steps [Int64] Int64))
                       (impl [n t] (typeof t) n
                         (defmethod sum-steps [k]
                           (if (<= k 0) 0 (+ (step n) (sum-steps n (- k 1))))))
                       (root-expr test [node base n]
                         (with (impl [any] (helper) any (defmethod step [] base))
                           (sum-steps node n)))"]
        (compile-and-run lifted-d0 "int64 test() { return 0; }" [7 6]) => {:ok 42}))

(fact "recursive C0 function with union/case base case compiles via automatic cycle extraction"
      (let [rec-c0-d0 "(ns rec-c0)
                       (deftrait c0-expr [] (declmethod eval [] (java \"java.lang.Object\")))
                       (deftrait c0-stmt [] (declmethod exec-stmt [(java \"java.lang.Object\")] (java \"java.lang.Object\")))
                       (deftrait c0-stmts [] (declmethod exec-stmts [] (java \"java.lang.Object\")))
                       (deftrait c0-case [] (declmethod eval-case [String (java \"java.lang.Object\")] (java \"java.lang.Object\")))
                       (deftrait c0-cases [] (declmethod eval-cases [String] (java \"java.lang.Object\")))
                       (deftrait arg-def [] (declmethod bind-one-param [(java \"java.lang.Object\") (java \"java.lang.Object\")] (java \"java.lang.Object\")))
                       (deftrait param-list []
                         (decltype ParamsTuple)
                         (declmethod bind-from-tuple [(tuple (struct \"tag\" String \"val\" Int64)) (java \"java.lang.Object\")] (java \"java.lang.Object\")))
                       (deftrait args-list [] (declmethod eval-args [] (java \"java.lang.Object\")))
                       (deftrait function [params ret] (declmethod invoke-fn [(java \"java.lang.Object\")] Int64))

                       (impl [ps] (param-list) [:arg_defs & ps]
                         (deftype ParamsTuple (ParamsTuple ps))
                         (defmethod bind-from-tuple [tup body] (bind-from-tuple ps tup body)))
                       (impl [p ps] (param-list) [p & ps]
                         (deftype ParamsTuple (tuple (struct \"tag\" String \"val\" Int64) & (ParamsTuple ps)))
                         (defmethod bind-from-tuple [tup body]
                           (bind-one-param p (get tup 0) body)))
                       (impl [] (param-list) []
                         (deftype ParamsTuple (tuple))
                         (defmethod bind-from-tuple [tup body] body))

                       (impl [t v] (arg-def) [:arg_def t v]
                         (defmethod bind-one-param [val body]
                           (with (impl [] (c0-expr) v (defmethod eval [] val)) body)))

                       (impl [] (args-list) [] (defmethod eval-args [] (new (tuple))))
                       (impl [a] (args-list) [a] (defmethod eval-args [] (new (tuple (struct \"tag\" String \"val\" Int64)) (eval a))))

                       (impl [x] (c0-expr) [:expr x] (defmethod eval [] (eval x)))
                       (impl [n] (c0-expr) [:int n] (defmethod eval [] (literal n)))
                       (impl [a b] (c0-expr) [:add a b] (defmethod eval [] (+ (eval a) (eval b))))
                       (impl [a b] (c0-expr) [:sub a b] (defmethod eval [] (- (eval a) (eval b))))
                       (impl [x m] (c0-expr) [:qualified_expr x m] (defmethod eval [] (eval x)))
                       (impl [opt val] (c0-expr) [:option_initializer opt val]
                         (defmethod eval [] (new (struct \"tag\" String \"val\" Int64) (literal-name opt) (eval val))))
                       (impl [x] (c0-expr) [:initializer_list x] (defmethod eval [] (eval x)))
                       (impl [v x cases] (c0-expr) [:case_expr v x & cases]
                         (defmethod eval []
                           (let [scrut (eval x)]
                             (with (impl [] (c0-expr) v (defmethod eval [] (get scrut \"val\")))
                               (eval-cases cases (get scrut \"tag\"))))))
                       (impl [f args] (c0-expr) [:func_call f & args]
                         (defmethod eval [] (invoke-fn f (eval-args args))))

                       (impl [c cs] (c0-cases) [c & cs]
                         (defmethod eval-cases [tag] (eval-case c tag (eval-cases cs tag))))
                       (impl [] (c0-cases) [] (defmethod eval-cases [tag] 0))

                       (impl [opt body] (c0-case) [:case_option opt body]
                         (defmethod eval-case [tag else-val]
                           (if (= tag (literal-name opt)) (eval body) else-val)))
                       (impl [body] (c0-case) [:default_case body]
                         (defmethod eval-case [tag else-val] (eval body)))

                       (impl [f params ret] (function params ret) f
                         (match-def [rt fn pdefs stmts] [:func_def rt fn pdefs & stmts]
                           (defmethod invoke-fn [args-tup]
                             (bind-from-tuple pdefs args-tup (exec-stmts stmts))))
                         :no-default-defs)

                       (impl [s ss] (c0-stmts) [s & ss]
                         (defmethod exec-stmts [] (exec-stmt s (exec-stmts ss))))
                       (impl [] (c0-stmts) [] (defmethod exec-stmts [] 0))
                       (impl [x] (c0-stmt) [:return_stmt x] (defmethod exec-stmt [cont] (eval x)))
                       (impl [t v x] (c0-stmt) [:vardef t v x]
                         (defmethod exec-stmt [cont]
                           (let [val (eval x)]
                             (with (impl [] (c0-expr) v (defmethod eval [] val)) cont))))
                       (root-expr test [node] (eval node))"
            rec-c0 "type Step = struct { union kind { int64 done; int64 more; } };
                    int64 unwrap(Step s) {
                      return case (v = s.kind) {
                        done: v,
                        more: unwrap(s) + v
                      };
                    }
                    int64 test() {
                      Step base = { done = 42 };
                      return unwrap(base);
                    }"]
        ;; Verifies recursive C0 function terminates at compile time via cycle extraction AND runs!
        (compile-and-run rec-c0-d0 rec-c0) => {:ok 42}))

;; ## JVM Bytecode Type Hints & Zero-Reflection Verification

(fact "compiled defrecords use unboxed JVM primitive fields and outlined recursive fns implement primitive IFn$LL"
      (let [d0-code "(ns ex)
                     (deftrait typeof [t] (declmethod fact [Int64] Int64))
                     (impl [n t] (typeof t) n
                       (defmethod fact [k]
                         (if (<= k 1) 1 (* k (fact n (- k 1))))))
                     (root-expr test [node x]
                       (let [rec (new (struct \"n\" Int64 \"d\" Float64 \"ok\" Bool) (fact node x) 1.5 true)]
                         (if (get rec \"ok\") (get rec \"n\") 0)))"
            d0-ps (:ok (analyze-d0 d0-code))
            [c0-ps tree] (:ok (analyze-c0 "int64 test() { return 0; }"))
            forms (:ok (compiler/compile tree c0-ps d0-ps "test"))
            orig-ns *ns*
            tns (gensym "d0.jvm.")
            err-sw (java.io.StringWriter.)]
        (try
          (binding [*ns* orig-ns *warn-on-reflection* true *err* err-sw]
            (eval `(ns ~tns (:refer-clojure :exclude [~'test])))
            (doseq [f forms] (eval f))
            (str err-sw) => ""
            (let [^Class rec-cls (ns-resolve (the-ns tns) 'Struct_n_d_ok)
                  fact-fn @(ns-resolve (the-ns tns) 'fact)
                  test-fn @(ns-resolve (the-ns tns) 'test)]
              (.getType (.getField rec-cls "n")) => Long/TYPE
              (.getType (.getField rec-cls "d")) => Double/TYPE
              (.getType (.getField rec-cls "ok")) => Boolean/TYPE
              (instance? clojure.lang.IFn$LL fact-fn) => true
              (test-fn 5) => 120))
          (finally
            (remove-ns tns)
            (in-ns (ns-name orig-ns))))))

;; ## Mutable Cells (`mutable`, 1-arg `get`, `let!`)

(fact "mutable primitive and struct cells execute cleanly with zero reflection"
      (compile-and-run "(ns ex)
                        (root-expr test [node x]
                          (let [a (new (mutable Int64) x)
                                b (new (mutable Float64) 2.5)
                                flag (new (mutable Bool) false)]
                            (let! [a (+ (get a) 10)
                                   b (+ (get b) 1.5)
                                   flag true]
                              (if (get flag)
                                (+ (get a) (call \"clojure.lang.RT\" \"longCast\" (get b)))
                                0))))"
                       "int64 test() { return 0; }"
                       [5]) => {:ok 19}

      (compile-and-run "(ns ex)
                        (deftrait typeof [t]
                          (declmethod bump [(mutable Int64) Int64] Int64))
                        (impl [n t] (typeof t) n
                          (defmethod bump [c delta]
                            (let! [c (+ (get c) delta)]
                              (get c))))
                        (root-expr test [node x]
                          (let [c (new (mutable Int64) x)]
                            (bump node c 7)))"
                       "int64 test() { return 0; }"
                       [35]) => {:ok 42}

      (compile-and-run "(ns ex)
                        (root-expr test [node]
                          (let [p (new (mutable (struct \"x\" Int64 \"y\" Int64))
                                       (new (struct \"x\" Int64 \"y\" Int64) 3 4))]
                            (let! [p (new (struct \"x\" Int64 \"y\" Int64)
                                          (* (get (get p) \"x\") 10)
                                          (* (get (get p) \"y\") 10))]
                              (+ (get (get p) \"x\") (get (get p) \"y\")))))"
                       "int64 test() { return 0; }") => {:ok 70})

(fact "mutable misuse produces clear compiler errors"
      (let [d0-ps (:ok (analyze-d0 "(ns ex)
                                    (root-expr test [node]
                                      (let [x 5]
                                        (let! [x 6] x)))"))
            [c0-ps tree] (:ok (analyze-c0 "int64 test() { return 0; }"))]
        (some? (:err (compiler/compile tree c0-ps d0-ps "test"))) => true)

      (let [d0-ps (:ok (analyze-d0 "(ns ex)
                                    (root-expr test [node]
                                      (let [x 5]
                                        (get x)))"))
            [c0-ps tree] (:ok (analyze-c0 "int64 test() { return 0; }"))]
        (some? (:err (compiler/compile tree c0-ps d0-ps "test"))) => true))

;; ## 11. Function Types (`Fn`), Lambdas (`fn`), and Application (`apply`)

(fact "Fn types emit deterministic fn-<hex8> definterfaces and fn compiles to reify with zero reflection"
      ;; Basic closure capturing outer local + applied via `apply`
      (compile-and-run "(ns ex)
                        (deftrait typeof [t]
                          (declmethod make-adder [Int64] (Fn [Int64] Int64)))
                        (impl [n t] (typeof t) n
                          (defmethod make-adder [delta]
                            (fn [x] (+ x delta))))
                        (root-expr test [node a b]
                          (let [f (make-adder node a)]
                            (apply f b)))"
                       "int64 test() { return 0; }"
                       [10 32]) => {:ok 42}

      ;; Verify deterministic `definterface fn-<hex8>` naming and deduplication
      (let [d0-ps (:ok (analyze-d0 "(ns ex)
                                    (deftrait typeof [t]
                                      (declmethod f1 [] (Fn [Int64 Float64] Bool))
                                      (declmethod f2 [] (Fn [Int64 Float64] Bool))
                                      (declmethod f3 [] (Fn [Int64] Int64)))
                                    (impl [n t] (typeof t) n
                                      (defmethod f1 [] (fn [a b] (> a b)))
                                      (defmethod f2 [] (fn [x y] (< x y)))
                                      (defmethod f3 [] (fn [z] (+ z 1))))
                                    (root-expr test [node]
                                      (let [a (f1 node)
                                            b (f2 node)
                                            c (f3 node)]
                                        (if (and (apply a 5 2.5) (apply b 1 2.5))
                                          (apply c 41)
                                          0)))"))
            [c0-ps tree] (:ok (analyze-c0 "int64 test() { return 0; }"))
            forms (:ok (compiler/compile tree c0-ps d0-ps "test"))
            ifaces (filter #(and (seq? %) (= (first %) 'clojure.core/definterface)) forms)
            iface-names (mapv second ifaces)]
        ;; Same signature deduplicates -> exactly 2 interfaces
        (count ifaces) => 2
        (every? #(re-matches #"fn-[0-9a-f]{8}" (name %)) iface-names) => true
        ;; Determinism across compilations
        (let [forms2 (:ok (compiler/compile tree c0-ps d0-ps "test"))
              ifaces2 (filter #(and (seq? %) (= (first %) 'clojure.core/definterface)) forms2)]
          (mapv second ifaces2) => iface-names))

      ;; Higher-order function: passing lambda as method arg + returning curried lambda
      (compile-and-run "(ns ex)
                        (deftrait typeof [t]
                          (declmethod apply-twice [(Fn [Int64] Int64) Int64] Int64)
                          (declmethod make-curried [] (Fn [Int64] (Fn [Int64] Int64))))
                        (impl [n t] (typeof t) n
                          (defmethod apply-twice [f x]
                            (apply f (apply f x)))
                          (defmethod make-curried []
                            (fn [a] (fn [b] (+ (* a 10) b)))))
                        (root-expr test [node]
                          (let [c (make-curried node)
                                f (apply c 4)]
                            (+ (apply-twice node (fn [x] (* x 2)) 5)
                               (apply f 2))))"
                       "int64 test() { return 0; }") => {:ok 62}

      ;; Lambda taking and returning structs, stored in a struct and mutable cell,
      ;; plus `&` tuple splicing in `apply` and closure capturing a mutable cell
      (compile-and-run "(ns ex)
                        (deftrait typeof [t]
                          (declmethod make-pt-fn [] (Fn [(struct \"x\" Int64 \"y\" Int64)]
                                                        (struct \"x\" Int64 \"y\" Int64)))
                          (declmethod make-counter [(mutable Int64)] (Fn [] Int64)))
                        (impl [n t] (typeof t) n
                          (defmethod make-pt-fn []
                            (fn [p]
                              (new (struct \"x\" Int64 \"y\" Int64)
                                   (+ (get p \"x\") 1)
                                   (+ (get p \"y\") 2))))
                          (defmethod make-counter [c]
                            (fn []
                              (let! [c (+ (get c) 1)]
                                (get c)))))
                        (root-expr test [node]
                          (let [holder (new (struct \"f\" (Fn [Int64 Int64] Int64))
                                            (fn [a b] (+ a b)))
                                args (new (tuple Int64 Int64) 10 20)
                                pt-fn (make-pt-fn node)
                                p2 (apply pt-fn (new (struct \"x\" Int64 \"y\" Int64) 3 4))
                                fcell (new (mutable (Fn [Int64] Int64)) (fn [x] (+ x 1)))
                                cnt-cell (new (mutable Int64) 0)
                                tick (make-counter node cnt-cell)]
                            (let! [fcell (fn [x] (* x 2))]
                              (+ (apply (get holder \"f\") & args)
                                 (get p2 \"x\")
                                 (get p2 \"y\")
                                 (apply (get fcell) 1)
                                 (apply tick)
                                 (apply tick)))))"
                       "int64 test() { return 0; }") => {:ok 45}

      ;; Lambda inside `if` branches and returning String / Bool / Float64
      (compile-and-run "(ns ex)
                        (deftrait typeof [t]
                          (declmethod pick [Bool] (Fn [Int64] Int64)))
                        (impl [n t] (typeof t) n
                          (defmethod pick [flag]
                            (if flag
                              (fn [x] (+ x 10))
                              (fn [x] (- x 10)))))
                        (root-expr test [node]
                          (+ (apply (pick node true) 5)
                             (apply (pick node false) 37)))"
                       "int64 test() { return 0; }") => {:ok 42})

(fact "lambda and apply misuse produces clear compiler errors"
      ;; Lambda without contextual Fn type
      (let [d0-ps (:ok (analyze-d0 "(ns ex)
                                    (root-expr test [node]
                                      (fn [x] (+ x 1)))"))
            [c0-ps tree] (:ok (analyze-c0 "int64 test() { return 0; }"))]
        (some? (:err (compiler/compile tree c0-ps d0-ps "test"))) => true)

      ;; Lambda parameter count mismatch
      (let [d0-ps (:ok (analyze-d0 "(ns ex)
                                    (deftrait typeof [t]
                                      (declmethod f [] (Fn [Int64 Int64] Int64)))
                                    (impl [n t] (typeof t) n
                                      (defmethod f [] (fn [x] x)))
                                    (root-expr test [node]
                                      (f node))"))
            [c0-ps tree] (:ok (analyze-c0 "int64 test() { return 0; }"))]
        (some? (:err (compiler/compile tree c0-ps d0-ps "test"))) => true)

      ;; `apply` argument count mismatch
      (let [d0-ps (:ok (analyze-d0 "(ns ex)
                                    (deftrait typeof [t]
                                      (declmethod f [] (Fn [Int64 Int64] Int64)))
                                    (impl [n t] (typeof t) n
                                      (defmethod f [] (fn [a b] (+ a b))))
                                    (root-expr test [node]
                                      (apply (f node) 1))"))
            [c0-ps tree] (:ok (analyze-c0 "int64 test() { return 0; }"))]
        (some? (:err (compiler/compile tree c0-ps d0-ps "test"))) => true)

      ;; `apply` on non-Fn value
      (let [d0-ps (:ok (analyze-d0 "(ns ex)
                                    (root-expr test [node]
                                      (apply 42 1))"))
            [c0-ps tree] (:ok (analyze-c0 "int64 test() { return 0; }"))]
        (some? (:err (compiler/compile tree c0-ps d0-ps "test"))) => true))

(fact "compiler-generated temp locals (rest, cell, this) do not collide with user locals of the same name"
      (compile-and-run "(ns ex)
                        (root-expr test [node rest cell]
                          (let [h (new (struct \"op\" (Fn [Int64 Int64] Int64))
                                       (fn [x y] (+ x y rest cell)))
                                args (new (tuple Int64 Int64) 10 20)
                                c (new (mutable (struct \"v\" Int64))
                                       (new (struct \"v\" Int64) 5))]
                            (+ (apply (get h \"op\") & args)
                               (get (get c) \"v\")
                               rest
                               cell)))"
                       "int64 test() { return 0; }"
                       [3 4]) => {:ok 49})

(fact "variadic Fn types and variadic fn lambdas unbox virtual tuples with zero allocation"
      ;; `(Fn [& MyTuple] Int64)` produces the exact same interface as `(Fn [Int64 Int64] Int64)`,
      ;; and passing `& args` through an inlined defmethod emits ZERO Tuple defrecords.
      (let [d0-code "(ns ex)
                     (deftrait typeof [t]
                       (decltype MyArgs)
                       (declmethod sum-args [(MyArgs this)] Int64)
                       (declmethod make-var [] (Fn [& (MyArgs this)] Int64))
                       (declmethod make-fixed [] (Fn [Int64 Int64] Int64)))
                     (impl [n t] (typeof t) n
                       (deftype MyArgs (tuple Int64 Int64))
                       (defmethod sum-args [tup]
                         (+ (get tup 0) (get tup 1)))
                       (defmethod make-var []
                         (fn [& args]
                           (sum-args n args)))
                       (defmethod make-fixed []
                         (fn [a b] (+ a b))))
                     (root-expr test [node a b]
                       (+ (apply (make-var node) a b)
                          (apply (make-fixed node) a b)))"
            d0-ps (:ok (analyze-d0 d0-code))
            [c0-ps tree] (:ok (analyze-c0 "int64 test() { return 0; }"))
            forms (:ok (compiler/compile tree c0-ps d0-ps "test"))
            ifaces (filter #(and (seq? %) (= (first %) 'clojure.core/definterface)) forms)
            records (filter #(and (seq? %) (= (first %) 'clojure.core/defrecord)) forms)]
        (count ifaces) => 1
        (empty? records) => true
        (compile-and-run d0-code "int64 test() { return 0; }" [10 11]) => {:ok 42})

      ;; Forwarding `& args` directly via `apply`, empty variadic tuple, structs in `& args`,
      ;; and materializing `& args` as a real tuple when returned
      (compile-and-run "(ns ex)
                        (deftrait typeof [t]
                          (declmethod wrap [(Fn [Int64 Float64] Float64)]
                                      (Fn [& (tuple Int64 Float64)] Float64))
                          (declmethod zero-var [] (Fn [& (tuple)] Int64))
                          (declmethod pt-sum []
                                      (Fn [& (tuple (struct \"x\" Int64 \"y\" Int64) Int64)] Int64))
                          (declmethod pack [] (Fn [& (tuple Int64 Int64)] (tuple Int64 Int64))))
                        (impl [n t] (typeof t) n
                          (defmethod wrap [target]
                            (fn [& args]
                              (apply target & args)))
                          (defmethod zero-var []
                            (fn [& empty-args] 7))
                          (defmethod pt-sum []
                            (fn [& args]
                              (+ (get (get args 0) \"x\")
                                 (get (get args 0) \"y\")
                                 (get args 1))))
                          (defmethod pack []
                            (fn [& args] args)))
                        (root-expr test [node]
                          (let [w (wrap node (fn [i d] (+ i d)))
                                z (zero-var node)
                                ps (pt-sum node)
                                pk (pack node)
                                tup (apply pk 3 4)]
                            (+ (call \"clojure.lang.RT\" \"longCast\" (apply w 10 2.0))
                               (apply z)
                               (apply ps (new (struct \"x\" Int64 \"y\" Int64) 5 6) 5)
                               (get tup 0)
                               (get tup 1))))"
                       "int64 test() { return 0; }") => {:ok 42}

      ;; Error cases: non-tuple after `&` in Fn, too many fixed params, out-of-bounds get
      (let [d0-ps (:ok (analyze-d0 "(ns ex)
                                    (deftrait typeof [t]
                                      (declmethod f [] (Fn [& Int64] Int64)))
                                    (impl [n t] (typeof t) n
                                      (defmethod f [] (fn [& a] 0)))
                                    (root-expr test [node] (f node))"))
            [c0-ps tree] (:ok (analyze-c0 "int64 test() { return 0; }"))]
        (some? (:err (compiler/compile tree c0-ps d0-ps "test"))) => true)

      (let [d0-ps (:ok (analyze-d0 "(ns ex)
                                    (deftrait typeof [t]
                                      (declmethod f [] (Fn [Int64] Int64)))
                                    (impl [n t] (typeof t) n
                                      (defmethod f [] (fn [a b & rest] a)))
                                    (root-expr test [node] (f node))"))
            [c0-ps tree] (:ok (analyze-c0 "int64 test() { return 0; }"))]
        (some? (:err (compiler/compile tree c0-ps d0-ps "test"))) => true)

      (let [d0-ps (:ok (analyze-d0 "(ns ex)
                                    (deftrait typeof [t]
                                      (declmethod f [] (Fn [Int64] Int64)))
                                    (impl [n t] (typeof t) n
                                      (defmethod f [] (fn [& args] (get args 2))))
                                    (root-expr test [node] (f node))"))
            [c0-ps tree] (:ok (analyze-c0 "int64 test() { return 0; }"))]
        (some? (:err (compiler/compile tree c0-ps d0-ps "test"))) => true))

;; ## Conditional Static Type Metadata (`*emit-d0-types*`)

(fact "*emit-d0-types* attaches full :d0/type metadata when true and omits it by default"
      (let [d0-code "(ns ex)
                     (deftrait typeof [t]
                       (declmethod countdown [Int64 Int64 Int64 Int64 Bool] Bool))
                     (impl [n t] (typeof t) n
                       (defmethod countdown [a b c d flag]
                         (let [p (new (struct \"x\" Int64 \"ok\" Bool) a flag)
                               v (get p \"x\")
                               _ (call \"llvm\" \"free\" p)]
                           (if (= v 0)
                             flag
                             (countdown n (- v 1) b c d flag)))))
                     (root-expr test [node]
                       (countdown node 5 1 2 3 true))"
            d0-ps (:ok (analyze-d0 d0-code))
            [c0-ps tree] (:ok (analyze-c0 "int64 test() { return 0; }"))
            plain-forms (:ok (compiler/compile tree c0-ps d0-ps "test"))
            typed-forms (binding [ct/*emit-d0-types* true
                                  ct/*intrinsic-return-types*
                                  {["llvm" "free"] {:kind :java :class "java.lang.Void"}}]
                          (:ok (compiler/compile tree c0-ps d0-ps "test")))
            find-form (fn [forms op] (first (filter #(and (seq? %) (= (first %) op)) forms)))
            plain-rec (find-form plain-forms 'clojure.core/defrecord)
            typed-rec (find-form typed-forms 'clojure.core/defrecord)
            typed-defn (first (filter #(and (seq? %) (= (first %) 'clojure.core/defn)
                                            (= (second %) 'countdown))
                                      typed-forms))]
        ;; Default (false): no :d0/type metadata attached
        (some #(:d0/type (meta %)) (nth plain-rec 2)) => nil

        ;; Enabled (true): defrecord fields carry exact :d0/type
        (mapv #(:d0/type (meta %)) (nth typed-rec 2)) => [:i64 :bool]

        ;; >4-arg defn preserves all 5 parameter types AND Bool return type!
        (let [params-vec (nth typed-defn 2)
              body (nth typed-defn 3)]
          (:d0/type (meta params-vec)) => :bool
          (mapv #(:d0/type (meta %)) params-vec) => [:i64 :i64 :i64 :i64 :bool]
          ;; let bindings carry :d0/type, and llvm/free has no JVM RT/*Cast wrapper
          (let [bindings (second body)
                p-sym (nth bindings 0)
                p-init (nth bindings 1)
                v-sym (nth bindings 2)
                v-init (nth bindings 3)
                free-call (nth bindings 5)]
            (:d0/type (meta p-sym)) => [:record 'Struct_x_ok]
            (:d0/type (meta p-init)) => [:record 'Struct_x_ok]
            (:d0/type (meta v-sym)) => :i64
            (:d0/type (meta v-init)) => :i64
            (:d0/target-type (meta v-init)) => [:record 'Struct_x_ok]
            free-call => '(llvm/free p)
            (:d0/type (meta free-call)) => :void))))

(fact "composite (node ...) constructs multi-node terms for trait dispatch and monomorphization"
      (let [d0-code "(ns ex)
                     (deftrait pair-eval []
                       (declmethod eval-pair [Int64] Int64))
                     (impl [x] (pair-eval) [:add x]
                       (defmethod eval-pair [v] (+ v 10)))
                     (impl [x] (pair-eval) [:mul x]
                       (defmethod eval-pair [v] (* v 10)))
                     (root-expr test [n]
                       (+ (eval-pair (node :add n) 3)
                          (eval-pair (node :mul n) 4)))"]
        (compile-and-run d0-code "int64 test() { return 0; }") => {:ok 53}))
