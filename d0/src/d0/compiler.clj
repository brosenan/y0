(ns d0.compiler
  (:require [d0.core]
            [d0.dast :as dast]
            [d0.pattern :as pattern]
            [y0.status :refer [let-s ok]]
            [y0.unify :refer [reify-term]]))

(declare compile-expr)

(def pred-facts dast/pred-facts)

(defn- root-name-matches? [candidate target]
  (let [target-str (if (symbol? target) (name target) (str target))]
    (or (= candidate target)
        (and (symbol? candidate) (= (name candidate) target-str))
        (and (string? candidate) (= candidate target-str)))))

(defn find-root-expr
  "Look up a `d0.pred/root-expr` fact in `d0-ps` matching `root-name` (accepting
  both string and symbol names). Returns a status with `{:name :node :params :expr}`."
  [d0-ps root-name]
  (if-let [[_ name node params expr]
           (first (filter (fn [[_ n]] (root-name-matches? n root-name))
                          (pred-facts d0-ps "d0.pred/root-expr" 4)))]
    (ok {:name name :node node :params params :expr expr})
    {:err [root-name "is not a defined root expression"]}))

(defn alloc-local-name
  "Allocate a deterministic, collision-free unqualified Clojure symbol for `sym`
  given the set `used-names` of already-bound local names. Returns `[new-sym used-names']`."
  [used-names sym]
  (let [base (name sym)
        cand (symbol base)]
    (if-not (contains? used-names cand)
      [cand (conj used-names cand)]
      (loop [i 1]
        (let [c (symbol (str base "_" i))]
          (if-not (contains? used-names c)
            [c (conj used-names c)]
            (recur (inc i))))))))

(defn- compile-let [d0-bindings expr state clj-bindings]
  (if (empty? d0-bindings)
    (let-s [expr' (compile-expr expr state)]
           (ok `(let ~(vec clj-bindings) ~expr')))
    (let [[var vexpr & others] d0-bindings
          [var' used'] (alloc-local-name (:used-names state) var)]
      (let-s [vexpr' (compile-expr vexpr state)]
             (compile-let others expr
                          (-> state
                              (assoc :used-names used')
                              (update :bindings assoc var var'))
                          (conj clj-bindings var' vexpr'))))))

(defn- compile-exprs [exprs state]
  (loop [exprs exprs
         acc []]
    (if (empty? exprs)
      (ok acc)
      (let-s [e' (compile-expr (first exprs) state)]
             (recur (rest exprs) (conj acc e'))))))

(defn- compile-method-call [method-sym node-sym arg-exprs state]
  (let [registry (:registry state)
        decl (get-in registry [:method->decl method-sym])
        trait-sym (:trait decl)
        trait-info (get-in registry [:traits trait-sym])
        trait-arity (count (:params trait-info))]
    (if-not (contains? (:nodes state) node-sym)
      {:err ["Unknown tree node" node-sym "in call to method" method-sym]}
      (let [ast-node (get (:nodes state) node-sym)
            dast-match (dast/query-dast-match ast-node trait-sym trait-arity (:src-ps state))]
        (if-not dast-match
          {:err ["Tree node" ast-node "does not match trait" trait-sym "in call to method" method-sym]}
          (let [candidates (get-in registry [:impls trait-sym])
                best (pattern/select-best-impl candidates ast-node)]
            (if-not best
              {:err ["No implementation of trait" trait-sym "matches" ast-node]}
              (let [{:keys [impl bindings]} best
                    parsed-defs (:parsed-defs impl)
                    method-def (get-in parsed-defs [:defaults :methods method-sym])]
                (if-not method-def
                  {:err ["Method" method-sym "not defined in implementation of" trait-sym "for" ast-node]}
                  (let [callee-nodes (merge (zipmap (:tr-args impl) (:args dast-match))
                                            bindings)
                        callee-bindings (into {}
                                              (map (fn [param arg-expr]
                                                     [param (fn [use-state]
                                                              (compile-expr arg-expr
                                                                            (assoc state
                                                                                   :used-names (:used-names use-state)
                                                                                   :local-impls (:local-impls use-state))))])
                                                   (:params method-def)
                                                   arg-exprs))
                        callee-state (assoc state
                                            :nodes callee-nodes
                                            :bindings callee-bindings)]
                    (compile-expr (:expr method-def) callee-state)))))))))))

(defmulti compile-form #(-> % first str) :default :default)

(defmethod compile-form :default [f]
  (constantly {:err ["Unsupported form" (first f)]}))

(defmethod compile-form "d0.core/let" [[_let bindings expr]]
  (fn [state]
    (compile-let bindings expr state [])))

(defmethod compile-form "d0.core/if" [[_if cond then else]]
  (fn [state]
    (let-s [cond' (compile-expr cond state)
            then' (compile-expr then state)
            else' (compile-expr else state)]
           (ok `(if ~cond' ~then' ~else')))))

(defmethod compile-form "d0.core/literal" [[_ node-sym]]
  (fn [state]
    (if (contains? (:nodes state) node-sym)
      (let [v (reify-term (get (:nodes state) node-sym))]
        (cond
          (integer? v) (ok (long v))
          (number? v) (ok v)
          (boolean? v) (ok v)
          (string? v) (ok v)
          (symbol? v) (ok (str v))
          (keyword? v) (ok (str v))
          :else {:err ["Cannot convert tree node to literal:" v]}))
      {:err ["Unknown tree node in literal:" node-sym]})))

(defmethod compile-form "d0.core/literal-name" [[_ node-sym]]
  (fn [state]
    (if (contains? (:nodes state) node-sym)
      (let [v (reify-term (get (:nodes state) node-sym))]
        (if (or (symbol? v) (keyword? v))
          (ok (name v))
          {:err ["literal-name expects a symbol or keyword, got:" v]}))
      {:err ["Unknown tree node in literal-name:" node-sym]})))

(def ^:private operator-map
  {"d0.core/+"    'clojure.core/+
   "d0.core/-"    'clojure.core/-
   "d0.core/*"    'clojure.core/*
   "d0.core//"    'clojure.core//
   "d0.core/rem"  'clojure.core/rem
   "d0.core/min"  'clojure.core/min
   "d0.core/max"  'clojure.core/max
   "d0.core/="    'clojure.core/=
   "d0.core/not=" 'clojure.core/not=
   "d0.core/>"    'clojure.core/>
   "d0.core/<"    'clojure.core/<
   "d0.core/>="   'clojure.core/>=
   "d0.core/<="   'clojure.core/<=
   "d0.core/and"  'clojure.core/and
   "d0.core/or"   'clojure.core/or
   "d0.core/not"  'clojure.core/not})

(doseq [[d0-op clj-op] operator-map]
  (defmethod compile-form d0-op [[_ & args]]
    (fn [state]
      (let-s [args' (compile-exprs args state)]
             (ok (apply list clj-op args'))))))

(defn- compile-expr [expr state]
  (let [bindings (:bindings state)]
    (cond
      (seq? expr)
      (let [head (first expr)]
        (if (contains? (get-in state [:registry :method->decl]) head)
          (compile-method-call head (second expr) (drop 2 expr) state)
          ((compile-form expr) state)))

      (contains? bindings expr)
      (let [b (get bindings expr)]
        (if (fn? b)
          (b state)
          (ok b)))

      :else (ok expr))))

(defn- bind-params
  "Allocate deterministic Clojure parameter symbols for `params`, returning
  `[clj-params bindings used-names]`."
  [params used-names]
  (loop [params params
         clj-params []
         bindings {}
         used used-names]
    (if (empty? params)
      [clj-params bindings used]
      (let [[p & ps] params
            [p' used'] (alloc-local-name used p)]
        (recur ps (conj clj-params p') (assoc bindings p p') used')))))

(defn compile
  ([tree src-ps d0-ps]
   (compile tree src-ps d0-ps "test"))
  ([tree src-ps d0-ps root-name]
   (let-s [{:keys [name node params expr]} (find-root-expr d0-ps root-name)]
          (let [fn-sym (symbol (if (symbol? name) (clojure.core/name name) (str name)))
                registry (dast/extract-registry d0-ps)
                [clj-params bindings used-names] (bind-params params #{})
                state {:tree tree
                       :src-ps src-ps
                       :d0-ps d0-ps
                       :registry registry
                       :nodes {node tree}
                       :bindings bindings
                       :used-names used-names
                       :local-impls []}]
            (let-s [body (compile-expr expr state)]
                   (ok [`(defn ~fn-sym ~clj-params
                           ~body)]))))))
