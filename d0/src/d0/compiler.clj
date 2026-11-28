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

(defn resolve-impl-member
  "Resolve `member-sym` of `member-kind` (`:methods`, `:types`, or `:consts`)
  within `parsed-defs`, testing `match-def` clauses in order against `def-node`
  before falling back to defaults. Returns a status with `{:member ... :def-bindings ...}`."
  [parsed-defs member-kind member-sym def-node trait-sym ast-node]
  (let [matched-from-def
        (when (and (some? def-node) (seq (:match-defs parsed-defs)))
          (some (fn [md]
                  (when-let [m (pattern/match-pattern (:pattern md) (:free-vars md) def-node)]
                    (when-let [entry (get-in md [:defs member-kind member-sym])]
                      {:member entry :def-bindings (:bindings m)})))
                (:match-defs parsed-defs)))]
    (if matched-from-def
      (ok matched-from-def)
      (if-let [default-entry (get-in parsed-defs [:defaults member-kind member-sym])]
        (ok {:member default-entry :def-bindings {}})
        (if (:no-default-defs? parsed-defs)
          {:err ["No match-def clause matched definition" def-node
                 "for" member-sym "in trait" trait-sym "on" ast-node]}
          {:err ["Member" member-sym "not defined in implementation of"
                 trait-sym "for" ast-node]})))))

(defn dispatch-impl
  "Find the winning `impl` (checking `:local-impls` innermost-first, then global
  impls by pattern specificity) and DAST match for `trait-sym` on `ast-node`.
  Returns a status with `{:impl :pat-bindings :dast-match}`."
  [trait-sym ast-node state]
  (let [registry (:registry state)
        trait-info (get-in registry [:traits trait-sym])
        trait-arity (count (:params trait-info))
        local-match (some (fn [entry]
                            (when (= (:trait entry) trait-sym)
                              (pattern/match-impl entry ast-node)))
                          (:local-impls state))
        dast-match (dast/query-dast-match ast-node trait-sym trait-arity (:src-ps state))]
    (if local-match
      (let [dm (or dast-match {:args (vec (repeat trait-arity nil)) :def nil})]
        (ok {:impl (:impl local-match)
             :pat-bindings (:bindings local-match)
             :dast-match dm}))
      (if-not dast-match
        {:err ["Tree node" ast-node "does not match trait" trait-sym]}
        (if-let [global-match (pattern/select-best-impl (get-in registry [:impls trait-sym]) ast-node)]
          (ok {:impl (:impl global-match)
               :pat-bindings (:bindings global-match)
               :dast-match dast-match})
          {:err ["No implementation of trait" trait-sym "matches" ast-node]})))))

(defn- compile-method-call [method-sym node-sym arg-exprs state]
  (let [registry (:registry state)
        decl (get-in registry [:method->decl method-sym])
        trait-sym (:trait decl)]
    (if-not (contains? (:nodes state) node-sym)
      {:err ["Unknown tree node" node-sym "in call to method" method-sym]}
      (let [ast-node (get (:nodes state) node-sym)]
        (let-s [{:keys [impl pat-bindings dast-match]} (dispatch-impl trait-sym ast-node state)
                {:keys [member def-bindings]} (resolve-impl-member
                                               (:parsed-defs impl)
                                               :methods
                                               method-sym
                                               (:def dast-match)
                                               trait-sym
                                               ast-node)]
               (let [callee-nodes (merge (:captured-nodes impl)
                                         (zipmap (:tr-args impl) (:args dast-match))
                                         pat-bindings
                                         def-bindings)
                     param-thunks (into {}
                                        (map (fn [param arg-expr]
                                               [param (fn [use-state]
                                                        (compile-expr arg-expr
                                                                      (assoc state
                                                                             :used-names (:used-names use-state)
                                                                             :local-impls (:local-impls use-state))))])
                                             (:params member)
                                             arg-exprs))
                     callee-bindings (merge (:captured-bindings impl) param-thunks)
                     callee-state (assoc state
                                         :nodes callee-nodes
                                         :bindings callee-bindings)]
                 (compile-expr (:expr member) callee-state)))))))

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

(defmethod compile-form "d0.core/with" [[_with impl-form expr]]
  (fn [state]
    (let [[_impl vars tr-form pat & defs] impl-form
          [tr-name & tr-args] tr-form
          free-vars (set vars)
          base-entry {:trait tr-name
                      :vars vars
                      :free-vars free-vars
                      :tr-args (vec tr-args)
                      :defs defs
                      :parsed-defs (dast/parse-impl-defs defs)
                      :captured-nodes (:nodes state)
                      :captured-bindings (:bindings state)}
          entry (if (and (symbol? pat)
                         (not (contains? free-vars pat))
                         (contains? (:nodes state) pat))
                  (assoc base-entry :concrete-node (get (:nodes state) pat))
                  (assoc base-entry :pattern pat))]
      (compile-expr expr (update state :local-impls #(cons entry %))))))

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
