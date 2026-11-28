(ns d0.compiler
  (:require [d0.core]
            [y0.status :refer [let-s ok]]
            [y0.unify :refer [reify-term]]))

(declare compile-expr)

(defn pred-facts
  "Return a sequence of reified ground fact heads stored in `ps` for predicate
  `pred-name` (a string, e.g. \"d0.pred/trait\") with `arity`."
  [ps pred-name arity]
  (let [pd (get ps {:name pred-name :arity arity})]
    (for [[k v] pd
          :when (and (not= k {}) (fn? v))]
      (reify-term (:head (meta v))))))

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

(defn- compile-expr [expr state]
  (let [bindings (:bindings state)]
    (cond
      (seq? expr) ((compile-form expr) state)
      (contains? bindings expr) (ok (get bindings expr))
      :else (ok expr))))

(defn compile
  ([tree src-ps d0-ps]
   (compile tree src-ps d0-ps "test"))
  ([tree src-ps d0-ps root-name]
   (let-s [{:keys [name node params expr]} (find-root-expr d0-ps root-name)]
          (let [fn-sym (symbol (if (symbol? name) (clojure.core/name name) (str name)))
                state {:tree tree
                       :src-ps src-ps
                       :d0-ps d0-ps
                       :nodes {node tree}
                       :bindings {}
                       :used-names #{}}]
            (let-s [body (compile-expr expr state)]
                   (ok [`(defn ~fn-sym []
                           ~body)]))))))
