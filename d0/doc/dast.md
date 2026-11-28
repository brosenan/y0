```clojure
(ns d0.dast-test
  (:require [midje.sweet :refer [fact => contains]]
            [d0.dast :as dast]
            [d0.d0-spec-analyzer :refer [analyze-d0 analyze-c0]]))

(fact "extract-registry extracts traits, method/type/const declarations, and parsed impls"
      (let [{:keys [ok]} (analyze-d0 "(ns example)
                                      (deftrait type []
                                        (decltype RunType))
                                      (deftrait expr [t]
                                        (declconst tag)
                                        (declmethod eval [] (RunType t)))
                                      (impl [t n] (expr t) [:int n]
                                        (defconst tag \"int\")
                                        (defmethod eval [] (literal n)))")
            reg (dast/extract-registry ok)]
        (keys (:traits reg)) => (contains ['d0/type 'd0/expr] :in-any-order)
        (get-in reg [:method->decl 'd0/eval :trait]) => 'd0/expr
        (get-in reg [:type->decl 'd0/RunType :trait]) => 'd0/type
        (get-in reg [:const->decl 'd0/tag :trait]) => 'd0/expr
        (count (get-in reg [:impls 'd0/expr])) => 1))

(fact "query-dast-match resolves trait args from decorated C0 AST :matches"
      (let [[c0-ps root-tree] (:ok (analyze-c0 "int64 test() { return 42; }"))
            m (dast/query-dast-match root-tree 'd0/typeof 1 c0-ps)]
        (:args m) => [[:int64_type]]))

(fact "query-dast-match falls back to src-ps and returns :def for C0 function references"
      (let [[c0-ps root-tree] (:ok (analyze-c0 "int64 test() { return 42; }"))
            func-sym (second root-tree)
            m (dast/query-dast-match func-sym 'd0/function 2 c0-ps)]
        (:args m) => [[:arg_defs] [:int64_type]]
        (first (:def m)) => :func_def))
```

