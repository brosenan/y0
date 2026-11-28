(ns d0.compiler
  (:require [clojure.string :as str]
            [d0.compile-time :as ct]
            [d0.core]
            [d0.dast :as dast]
            [y0.status :refer [let-s ok]]
            [y0.unify :refer [reify-term]]))

(declare compile-expr infer-expr-type)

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

(defn- canonical-node-key
  "Compute a deterministic identity key for an AST node (combining source
  location metadata with structural value so wrapper nodes sharing the same
  source span, e.g. `[:expr [:int 10]]` vs `[:int 10]`, remain distinct while
  reified copies of the exact same node agree)."
  [node]
  (let [n (reify-term node)
        m (when (instance? clojure.lang.IObj n) (meta n))]
    (if (and (:path m) (:start m))
      [:loc (:path m) (:start m) (:end m) n]
      [:val n])))

(defn- make-frame-id
  "Construct an extensible frame identifier for inlining cycle detection."
  [method-sym ast-node def-node used-match-def? impl]
  {:method method-sym
   :node-key (canonical-node-key (if (and used-match-def? (some? def-node))
                                   def-node
                                   ast-node))
   :with-id (:with-id impl)})

(defn- sanitize-fn-ident [s]
  (str/replace (str s) #"[^a-zA-Z0-9_\-\?!]" "_"))

(defn- alloc-fn-name!
  "Allocate a deterministic, collision-free top-level Clojure function symbol
  for an outlined cyclic method frame."
  [method-sym ast-node shared]
  (let [mname (sanitize-fn-ident (name method-sym))
        base (if (symbol? ast-node)
               (str mname "_" (sanitize-fn-ident (name ast-node)))
               mname)]
    (loop [cand (symbol base)
           i 1]
      (let [used (:used-fn-names @shared)]
        (if-not (contains? used cand)
          (do
            (swap! shared update :used-fn-names conj cand)
            cand)
          (recur (symbol (str base "_" i)) (inc i)))))))

(defn- free-locals-in
  "Find all symbols from `candidate-locals` that appear free in compiled Clojure
  `form`, preserving deterministic order of first appearance."
  [form candidate-locals]
  (if (empty? candidate-locals)
    []
    (let [found (atom [])
          seen (atom #{})]
      (letfn [(walk [x bound]
                (cond
                  (symbol? x)
                  (when (and (contains? candidate-locals x)
                             (not (contains? bound x))
                             (not (contains? @seen x)))
                    (swap! seen conj x)
                    (swap! found conj x))

                  (and (seq? x) (seq x))
                  (let [h (first x)]
                    (cond
                      (= h 'quote) nil

                      (= h 'clojure.core/let)
                      (let [[_ bindings body] x]
                        (loop [bs bindings
                               b bound]
                          (if (empty? bs)
                            (walk body b)
                            (let [[var vexpr & more] bs]
                              (walk vexpr b)
                              (recur more (conj b var))))))

                      :else
                      (doseq [elem (rest x)]
                        (walk elem bound))))

                  (vector? x)
                  (doseq [elem x] (walk elem bound))

                  (map? x)
                  (doseq [[k v] x] (walk k bound) (walk v bound))

                  :else nil))]
        (walk form #{})
        @found))))

(defn- make-with-entry [impl-form state]
  (let [[_impl vars tr-form pat & defs] impl-form
        [tr-name & tr-args] tr-form
        free-vars (set vars)
        with-id (when-let [shared (:shared state)]
                  (:next-with-id (swap! shared update :next-with-id (fnil inc 0))))
        base-entry {:trait tr-name
                    :vars vars
                    :free-vars free-vars
                    :tr-args (vec tr-args)
                    :defs defs
                    :parsed-defs (dast/parse-impl-defs defs)
                    :with-id with-id
                    :captured-nodes (:nodes state)
                    :captured-bindings (:bindings state)
                    :captured-binding-types (:binding-types state)
                    :captured-call-stack (:call-stack state)}]
    (if (and (symbol? pat)
             (not (contains? free-vars pat))
             (contains? (:nodes state) pat))
      (assoc base-entry :concrete-node (get (:nodes state) pat))
      (assoc base-entry :pattern pat))))

(defn infer-expr-type
  "Infer the static D0 type descriptor of `expr` in `state` (used for `&`
  tuple/struct splicing)."
  [expr state]
  (cond
    (integer? expr) (ok {:kind :primitive :name 'd0.core/Int64})
    (number? expr) (ok {:kind :primitive :name 'd0.core/Float64})
    (boolean? expr) (ok {:kind :primitive :name 'd0.core/Bool})
    (string? expr) (ok {:kind :primitive :name 'd0.core/String})

    (contains? (:binding-types state) expr)
    (let [bt (get (:binding-types state) expr)]
      (if (fn? bt) (bt state) (ok bt)))

    (seq? expr)
    (let [head (first expr)
          head-str (str head)]
      (cond
        (= head-str "d0.core/new")
        (ct/eval-type (second expr) state)

        (= head-str "d0.core/let")
        (let [[_ bindings body] expr]
          (loop [bs bindings
                 st state]
            (if (empty? bs)
              (infer-expr-type body st)
              (let [[v ve & more] bs
                    t-res (infer-expr-type ve st)
                    st' (if (:ok t-res)
                          (assoc-in st [:binding-types v] (:ok t-res))
                          st)]
                (recur more st')))))

        (= head-str "d0.core/if")
        (infer-expr-type (nth expr 2) state)

        (= head-str "d0.core/with")
        (let [[_ impl-form body] expr
              entry (make-with-entry impl-form state)]
          (infer-expr-type body (update state :local-impls #(cons entry %))))

        (= head-str "d0.core/get")
        (let [[_ target key-expr] expr]
          (let-s [ttype (infer-expr-type target state)
                  k (ct/eval-const key-expr state)]
                 (cond
                   (and (= (:kind ttype) :struct) (string? k))
                   (if-let [f (some #(when (= (:name %) k) %) (:fields ttype))]
                     (ok (:type f))
                     {:err ["Struct has no field named" k]})

                   (and (= (:kind ttype) :tuple) (integer? k))
                   (if (< -1 k (count (:elements ttype)))
                     (ok (nth (:elements ttype) k))
                     {:err ["Tuple index out of bounds:" k]})

                   :else {:err ["Cannot get" k "from type" ttype]})))

        (contains? (get-in state [:registry :method->decl]) head)
        (let [decl (get-in state [:registry :method->decl head])
              trait-sym (:trait decl)
              trait-info (get-in state [:registry :traits trait-sym])
              node-sym (second expr)]
          (if-not (contains? (:nodes state) node-sym)
            {:err ["Unknown tree node" node-sym "in method call" head]}
            (let [ast-node (get (:nodes state) node-sym)
                  dast-match (dast/query-dast-match ast-node trait-sym
                                                    (count (:params trait-info))
                                                    (:src-ps state))
                  tr-nodes (if dast-match
                             (zipmap (:params trait-info) (:args dast-match))
                             {})
                  decl-res (ct/eval-type (:ret decl) (assoc state :nodes (merge (:nodes state) tr-nodes)))]
              (if (and (:ok decl-res) (#{:tuple :struct :java} (:kind (:ok decl-res))))
                decl-res
                (let [disp (dast/dispatch-impl trait-sym ast-node state)]
                  (if (:ok disp)
                    (let [{:keys [impl pat-bindings dast-match]} (:ok disp)
                          mem-res (dast/resolve-impl-member (:parsed-defs impl) :methods head
                                                            (:def dast-match) trait-sym ast-node)]
                      (if (:ok mem-res)
                        (let [{:keys [member def-bindings]} (:ok mem-res)
                              callee-nodes (merge (:captured-nodes impl)
                                                  (zipmap (:tr-args impl) (:args dast-match))
                                                  pat-bindings
                                                  def-bindings)
                              body-res (infer-expr-type (:expr member)
                                                        (assoc state :nodes callee-nodes))]
                          (if (:ok body-res) body-res decl-res))
                        decl-res))
                    decl-res))))))

        :else {:err ["Cannot infer type of expression:" expr]}))

    :else {:err ["Cannot infer type of expression:" expr]}))

(defn- compile-let [d0-bindings expr state clj-bindings]
  (if (empty? d0-bindings)
    (let-s [expr' (compile-expr expr state)]
           (ok `(let ~(vec clj-bindings) ~expr')))
    (let [[var vexpr & others] d0-bindings
          [var' used'] (alloc-local-name (:used-names state) var)]
      (let-s [vexpr' (compile-expr vexpr state)]
             (let [vt-res (infer-expr-type vexpr state)
                   state' (-> state
                              (assoc :used-names used')
                              (update :bindings assoc var var')
                              (cond-> (:ok vt-res)
                                (assoc-in [:binding-types var] (:ok vt-res))))]
               (compile-let others expr state' (conj clj-bindings var' vexpr')))))))

(defn- compile-exprs [exprs state]
  (loop [exprs exprs
         acc []]
    (if (empty? exprs)
      (ok acc)
      (let-s [e' (compile-expr (first exprs) state)]
             (recur (rest exprs) (conj acc e'))))))

(defn- split-amp-args
  "Split an argument list into `[prefix suffix]` where `suffix` is nil if there
  is no `d0.core/&`."
  [args]
  (loop [xs args
         prefix []]
    (cond
      (empty? xs) [prefix nil]
      (= (first xs) 'd0.core/&) [prefix (second xs)]
      :else (recur (rest xs) (conj prefix (first xs))))))

(def ^:private record-method-collisions
  "Zero-arg method names inherited by Clojure `defrecord` classes from
  `java.util.Map`/`Object`/`IPersistentMap` where `(.field obj)` would invoke
  the method instead of reading the record field; use `(.-field obj)` instead."
  #{"size" "count" "empty" "meta" "seq" "keySet" "values" "entrySet"
    "isEmpty" "hashCode" "toString" "getClass" "iterator"})

(defn- field-access-sym [field-name]
  (if (contains? record-method-collisions field-name)
    (symbol (str ".-" field-name))
    (symbol (str "." field-name))))

(defn- compile-spliced-args
  "Compile `args` (possibly ending with `d0.core/& suffix-expr`). Returns a
  status with `{:let-bindings [...] :args [...]}` where `:let-bindings` is a
  flat vector `[tmp suffix']` if unpacking was needed."
  [args expected-kind state]
  (let [[prefix suffix] (split-amp-args args)]
    (if (nil? suffix)
      (let-s [prefix' (compile-exprs prefix state)]
             (ok {:let-bindings [] :args prefix'}))
      (let-s [prefix' (compile-exprs prefix state)
              suffix-type (infer-expr-type suffix state)]
             (cond
               (and (= expected-kind :tuple) (= (:kind suffix-type) :tuple))
               (let [n (count (:elements suffix-type))]
                 (if (zero? n)
                   (ok {:let-bindings [] :args prefix'})
                   (let [[tmp used'] (alloc-local-name (:used-names state) 'rest)]
                     (let-s [suffix' (compile-expr suffix (assoc state :used-names used'))]
                            (let [unpacked (mapv #(list (symbol (str ".f" %)) tmp) (range n))]
                              (ok {:let-bindings [tmp suffix']
                                   :args (into prefix' unpacked)}))))))

               (and (= expected-kind :struct) (= (:kind suffix-type) :struct))
               (let [fnames (mapv :name (:fields suffix-type))]
                 (if (empty? fnames)
                   (ok {:let-bindings [] :args prefix'})
                   (let [[tmp used'] (alloc-local-name (:used-names state) 'rest)]
                     (let-s [suffix' (compile-expr suffix (assoc state :used-names used'))]
                            (let [unpacked (mapv #(list (field-access-sym %) tmp) fnames)]
                              (ok {:let-bindings [tmp suffix']
                                   :args (into prefix' unpacked)}))))))

               (and (= expected-kind :struct) (= (:kind suffix-type) :tuple))
               (let [n (count (:elements suffix-type))]
                 (if (zero? n)
                   (ok {:let-bindings [] :args prefix'})
                   (let [[tmp used'] (alloc-local-name (:used-names state) 'rest)]
                     (let-s [suffix' (compile-expr suffix (assoc state :used-names used'))]
                            (let [unpacked (mapv #(list (symbol (str ".f" %)) tmp) (range n))]
                              (ok {:let-bindings [tmp suffix']
                                   :args (into prefix' unpacked)}))))))

               :else
               {:err ["Incompatible type after &: expected" expected-kind
                      "but got" suffix-type]})))))

(defn- wrap-let [let-bindings form]
  (if (seq let-bindings)
    `(let ~let-bindings ~form)
    form))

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

(defn- outline-cyclic-frame!
  "Outline a cyclic method frame into a top-level Clojure `defn` (with
  lambda-lifting if the body captures outer Clojure locals). Returns a status
  with the call form `(fn-sym [extra-args...] init-args...)`."
  [frame-id member impl callee-nodes arg-exprs state]
  (let [shared (:shared state)
        entry (get-in @shared [:cyclic-frames frame-id])
        fn-sym (:fn-sym entry)
        outer-locals (:used-names state)
        [clj-params eager-bindings body-used] (bind-params (:params member) outer-locals)
        ;; Also preserve parameter type inference for `&` splicing inside outlined bodies
        eager-param-types (into {}
                                (map (fn [param arg-expr]
                                       [param (fn [_use-state]
                                                (infer-expr-type arg-expr state))])
                                     (:params member)
                                     arg-exprs))
        compile-outlined-body
        (fn []
          (let [body-state (assoc state
                                  :nodes callee-nodes
                                  :bindings (merge (:captured-bindings impl) eager-bindings)
                                  :binding-types (merge (:captured-binding-types impl) eager-param-types)
                                  :used-names body-used
                                  :call-stack (conj (:call-stack state) frame-id))]
            (compile-expr (:expr member) body-state)))]
    (swap! shared assoc-in [:cyclic-frames frame-id :compiling?] true)
    (let-s [body' (compile-outlined-body)]
           (let [free-caps (free-locals-in body' outer-locals)]
             (let-s [final-body (if (seq free-caps)
                                  (do
                                    (swap! shared assoc-in [:cyclic-frames frame-id :extra-args] free-caps)
                                    (compile-outlined-body))
                                  (ok body'))
                     init-args' (compile-exprs arg-exprs state)]
                    (let [final-params (vec (concat free-caps clj-params))
                          defn-form `(defn ~fn-sym ~final-params ~final-body)]
                      (swap! shared (fn [s]
                                      (-> s
                                          (assoc-in [:cyclic-frames frame-id :emitted?] true)
                                          (assoc-in [:cyclic-frames frame-id :compiling?] false)
                                          (assoc-in [:cyclic-frames frame-id :extra-args] free-caps)
                                          (update :emitted-fns conj {:fn-sym fn-sym
                                                                     :form defn-form}))))
                      (ok (apply list fn-sym (concat free-caps init-args')))))))))

(defn- compile-method-call [method-sym node-sym arg-exprs state]
  (let [registry (:registry state)
        decl (get-in registry [:method->decl method-sym])
        trait-sym (:trait decl)]
    (if-not (contains? (:nodes state) node-sym)
      {:err ["Unknown tree node" node-sym "in call to method" method-sym]}
      (let [ast-node (get (:nodes state) node-sym)]
        (let-s [{:keys [impl pat-bindings dast-match]} (dast/dispatch-impl trait-sym ast-node state)
                {:keys [member def-bindings]} (dast/resolve-impl-member
                                               (:parsed-defs impl)
                                               :methods
                                               method-sym
                                               (:def dast-match)
                                               trait-sym
                                               ast-node)]
               (let [used-match-def? (and (some? (:def dast-match))
                                          (seq (:match-defs (:parsed-defs impl))))
                     frame-id (make-frame-id method-sym ast-node (:def dast-match) used-match-def? impl)
                     shared (:shared state)
                     cyclic-entry (get-in @shared [:cyclic-frames frame-id])
                     base-call-stack (if (contains? impl :captured-call-stack)
                                       (:captured-call-stack impl)
                                       (:call-stack state))]
                 (cond
                   ;; Already outlined or currently compiling its outlined body: emit direct call.
                   (and cyclic-entry (or (:emitted? cyclic-entry) (:compiling? cyclic-entry)))
                   (let-s [args' (compile-exprs arg-exprs state)]
                          (ok (apply list (:fn-sym cyclic-entry)
                                     (concat (:extra-args cyclic-entry) args'))))

                   ;; Cycle back-edge detected on active call stack: mark cyclic & emit direct call.
                   (contains? base-call-stack frame-id)
                   (let [fn-sym (if cyclic-entry
                                  (:fn-sym cyclic-entry)
                                  (let [s (alloc-fn-name! method-sym ast-node shared)]
                                    (swap! shared assoc-in [:cyclic-frames frame-id]
                                           {:fn-sym s
                                            :emitted? false
                                            :compiling? false
                                            :extra-args []})
                                    s))]
                     (let-s [args' (compile-exprs arg-exprs state)]
                            (ok (apply list fn-sym args'))))

                   ;; Normal call: inline speculatively; if a cycle was discovered while inlining,
                   ;; outline this frame into a recursive Clojure function.
                   :else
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
                         param-types (into {}
                                           (map (fn [param arg-expr]
                                                  [param (fn [use-state]
                                                           (infer-expr-type arg-expr
                                                                            (assoc state
                                                                                   :local-impls (:local-impls use-state))))])
                                                (:params member)
                                                arg-exprs))
                         callee-bindings (merge (:captured-bindings impl) param-thunks)
                         callee-binding-types (merge (:captured-binding-types impl) param-types)
                         callee-state (assoc state
                                             :nodes callee-nodes
                                             :bindings callee-bindings
                                             :binding-types callee-binding-types
                                             :call-stack (conj base-call-stack frame-id))]
                     (let-s [spec-res (compile-expr (:expr member) callee-state)]
                            (let [after-entry (get-in @shared [:cyclic-frames frame-id])]
                              (if (and after-entry (not (:emitted? after-entry)))
                                (outline-cyclic-frame! frame-id member impl callee-nodes arg-exprs state)
                                (ok spec-res))))))))))))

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
    (let [entry (make-with-entry impl-form state)]
      (compile-expr expr (update state :local-impls #(cons entry %))))))

(defmethod compile-form "d0.core/literal" [[_ node-sym]]
  (fn [state]
    (ct/literal-value node-sym state)))

(defmethod compile-form "d0.core/literal-name" [[_ node-sym]]
  (fn [state]
    (ct/literal-name-value node-sym state)))

(defmethod compile-form "d0.core/const" [[_ cexpr]]
  (fn [state]
    (ct/eval-const cexpr state)))

(defmethod compile-form "d0.core/get" [[_ target-expr key-expr]]
  (fn [state]
    (let-s [k (ct/eval-const key-expr state)
            target' (compile-expr target-expr state)]
           (cond
             (string? k) (ok (list (field-access-sym k) target'))
             (integer? k) (ok (list (symbol (str ".f" k)) target'))
             :else {:err ["get key must be a string field name or integer index, got:" k]}))))

(defmethod compile-form "d0.core/new" [[_ type-expr & args]]
  (fn [state]
    (let-s [t (ct/eval-type type-expr state)]
           (case (:kind t)
             :tuple
             (let-s [{:keys [let-bindings args]} (compile-spliced-args args :tuple state)]
                    (if (= (count args) (count (:elements t)))
                      (let [{:keys [ctor]} (ct/intern-record! t state)]
                        (ok (wrap-let let-bindings (apply list ctor args))))
                      {:err ["Tuple constructor expected" (count (:elements t))
                             "arguments, got" (count args)]}))

             :struct
             (let-s [{:keys [let-bindings args]} (compile-spliced-args args :struct state)]
                    (if (= (count args) (count (:fields t)))
                      (let [{:keys [ctor]} (ct/intern-record! t state)]
                        (ok (wrap-let let-bindings (apply list ctor args))))
                      {:err ["Struct constructor expected" (count (:fields t))
                             "arguments, got" (count args)]}))

             :java
             (let-s [{:keys [let-bindings args]} (compile-spliced-args args :tuple state)]
                    (ok (wrap-let let-bindings
                                  (apply list 'new (symbol (:class t)) args))))

             {:err ["Cannot instantiate type with new:" t]}))))

(defmethod compile-form "d0.core/call" [[_ cls-expr method-expr & args]]
  (fn [state]
    (let-s [cls-name (ct/eval-const cls-expr state)
            method-name (ct/eval-const method-expr state)
            {:keys [let-bindings args]} (compile-spliced-args args :tuple state)]
           (let [cls-str (str cls-name)
                 method-str (str method-name)
                 va (ct/varargs-call-info cls-str method-str (count args) args)
                 call-form (if va
                             (let [{:keys [fixed-count component-sym]} va
                                   fixed-args (take fixed-count args)
                                   rest-args (vec (drop fixed-count args))]
                               (apply list (symbol cls-str method-str)
                                      (concat fixed-args
                                              [`(into-array ~component-sym ~rest-args)])))
                             (apply list (symbol cls-str method-str) args))]
             (ok (wrap-let let-bindings call-form))))))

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
      (let-s [{:keys [let-bindings args]} (compile-spliced-args args :tuple state)]
             (ok (wrap-let let-bindings (apply list clj-op args)))))))

(defn- compile-expr [expr state]
  (let [bindings (:bindings state)]
    (cond
      (seq? expr)
      (let [head (first expr)]
        (cond
          (contains? (get-in state [:registry :method->decl]) head)
          (compile-method-call head (second expr) (drop 2 expr) state)

          (contains? (get-in state [:registry :const->decl]) head)
          (ct/eval-const expr state)

          :else
          ((compile-form expr) state)))

      (contains? bindings expr)
      (let [b (get bindings expr)]
        (if (fn? b)
          (b state)
          (ok b)))

      :else (ok expr))))

(defn compile
  ([tree src-ps d0-ps]
   (compile tree src-ps d0-ps "test"))
  ([tree src-ps d0-ps root-name]
   (let-s [{:keys [name node params expr]} (find-root-expr d0-ps root-name)]
          (let [fn-sym (symbol (if (symbol? name) (clojure.core/name name) (str name)))
                registry (dast/extract-registry d0-ps)
                [clj-params bindings used-names] (bind-params params #{})
                shared (atom {:records-by-key {}
                              :record-order []
                              :cyclic-frames {}
                              :emitted-fns []
                              :used-fn-names #{fn-sym}})
                state {:tree tree
                       :src-ps src-ps
                       :d0-ps d0-ps
                       :registry registry
                       :nodes {node tree}
                       :bindings bindings
                       :binding-types {}
                       :used-names used-names
                       :local-impls []
                       :call-stack #{}
                       :shared shared}]
            (let-s [body (compile-expr expr state)]
                   (let [record-forms (ct/emitted-record-forms state)
                         fn-entries (:emitted-fns @shared)
                         declare-forms (mapv #(list 'clojure.core/declare (:fn-sym %)) fn-entries)
                         defn-forms (mapv :form fn-entries)]
                     (ok (vec (concat record-forms
                                      declare-forms
                                      defn-forms
                                      [`(defn ~fn-sym ~clj-params
                                          ~body)])))))))))
