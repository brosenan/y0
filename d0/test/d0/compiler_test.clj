(ns d0.compiler-test
  (:require [midje.sweet :refer [fact => contains just]]
            [d0.compiler :as compiler :refer [alloc-local-name pred-facts]]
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
