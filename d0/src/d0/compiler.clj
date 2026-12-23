(ns d0.compiler
  (:require [clojure.string :as str]
            [d0.compile-time :as ct]
            [d0.core]
            [d0.dast :as dast]
            [d0.pattern :as pattern]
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

(defn- alloc-temp-name!
  "Allocate a collision-free compiler-synthesized local symbol `<prefix>__<hex6>`
  using a per-compilation sequence counter in `(:shared state)` hashed into a
  deterministic 6-hex-char suffix so generated names never collide with user
  locals or nested expressions."
  [prefix state]
  (let [shared (:shared state)
        idx (:next-temp-id (swap! shared update :next-temp-id (fnil inc 0)))
        hex (subs (ct/sha256-hex8 (str prefix "#" idx)) 0 6)
        sym (symbol (str prefix "__" hex))]
    (if (contains? (:used-names state) sym)
      (recur prefix state)
      [sym (conj (:used-names state) sym)])))

(defn- canonical-node-key
  "Compute a deterministic identity key for an AST node (combining source
  location metadata with structural value so wrapper nodes sharing the same
  source span, e.g. `[:expr [:int 10]]` vs `[:int 10]`, remain distinct while
  reified copies of the exact same node agree). For synthetic composite node
  vectors without source metadata, recurses on elements to preserve sub-node
  source-location identity."
  [node]
  (let [n (reify-term node)
        m (when (instance? clojure.lang.IObj n) (meta n))]
    (cond
      (and (:path m) (:start m)) [:loc (:path m) (:start m) (:end m) n]
      (vector? n)                [:vec (mapv canonical-node-key n)]
      :else                      [:val n])))

(defn- node-param-type? [t]
  (= t 'd0.core/Node))

(defn- partition-method-args
  "Split method parameters and call-site argument expressions into compile-time
  `Node` parameters (bound to AST nodes in `:nodes`) and runtime value
  parameters."
  [decl-param-types member-params arg-exprs state method-sym]
  (loop [pts decl-param-types
         mps member-params
         aes arg-exprs
         node-bindings {}
         node-arg-vals []
         val-params []
         val-param-types []
         val-arg-exprs []]
    (if (empty? mps)
      (ok {:node-bindings node-bindings
           :node-arg-vals node-arg-vals
           :val-params val-params
           :val-param-types val-param-types
           :val-arg-exprs val-arg-exprs})
      (let [[pt & pts'] pts
            [mp & mps'] mps
            [ae & aes'] aes]
        (if (node-param-type? pt)
          (let [nres (ct/resolve-node-expr ae state)]
            (if (:ok nres)
              (let [ast-val (:ok nres)]
                (recur pts' mps' aes'
                       (assoc node-bindings mp ast-val)
                       (conj node-arg-vals ast-val)
                       val-params val-param-types val-arg-exprs))
              {:err ["Unknown tree node" ae "passed as Node argument to method" method-sym]}))
          (recur pts' mps' aes'
                 node-bindings node-arg-vals
                 (conj val-params mp)
                 (conj val-param-types pt)
                 (conj val-arg-exprs ae)))))))

(defn- make-frame-id
  "Construct an extensible frame identifier for inlining cycle detection,
  including canonical keys for any `Node` method arguments."
  [method-sym ast-node def-node used-match-def? impl node-arg-vals]
  {:method method-sym
   :node-key (canonical-node-key (if (and used-match-def? (some? def-node))
                                   def-node
                                   ast-node))
   :node-arg-keys (mapv canonical-node-key node-arg-vals)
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
                      (let [[_ bindings & body-forms] x]
                        (loop [bs bindings
                               b bound]
                          (if (empty? bs)
                            (doseq [bf body-forms] (walk bf b))
                            (let [[var vexpr & more] bs]
                              (walk vexpr b)
                              (recur more (conj b var))))))

                      (= h 'clojure.core/reify)
                      (doseq [spec (rest x)]
                        (when (seq? spec)
                          (let [[_mname mparams & mbody] spec
                                b' (into bound mparams)]
                            (doseq [bf mbody]
                              (walk bf b')))))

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
                    :captured-hinted-locals (:hinted-locals state)
                    :captured-local-d0-types (:local-d0-types state)
                    :captured-virtual-tuples (:virtual-tuples state)
                    :captured-call-stack (:call-stack state)}]
    (if (and (symbol? pat)
             (not (contains? free-vars pat))
             (contains? (:nodes state) pat))
      (assoc base-entry :concrete-node (get (:nodes state) pat))
      (assoc base-entry :pattern pat))))

(def ^:private float-prim-names #{'d0.core/Float32 'd0.core/Float64})
(def ^:private int-prim-names
  #{'d0.core/Int8 'd0.core/Int16 'd0.core/Int32 'd0.core/Int64
    'd0.core/UInt8 'd0.core/UInt16 'd0.core/UInt32 'd0.core/UInt64})
(def ^:private arith-ops
  #{"d0.core/+" "d0.core/-" "d0.core/*" "d0.core//"
    "d0.core/rem" "d0.core/min" "d0.core/max"})
(def ^:private bool-ops
  #{"d0.core/=" "d0.core/not=" "d0.core/>" "d0.core/<"
    "d0.core/>=" "d0.core/<=" "d0.core/and" "d0.core/or" "d0.core/not"})

(defn- infer-const-type [v]
  (cond
    (nil? v)     (ok {:kind :java :class "java.lang.Void"})
    (integer? v) (ok {:kind :primitive :name 'd0.core/Int64})
    (number? v)  (ok {:kind :primitive :name 'd0.core/Float64})
    (boolean? v) (ok {:kind :primitive :name 'd0.core/Bool})
    (string? v)  (ok {:kind :primitive :name 'd0.core/String})
    :else {:err ["Cannot infer type of constant value:" v]}))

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

(defn- infer-arith-type [args state]
  (let [[prefix suffix] (split-amp-args args)
        prefix-res (mapv #(infer-expr-type % state) prefix)
        suffix-elems (when suffix
                       (let [sr (infer-expr-type suffix state)]
                         (when (and (:ok sr) (= (:kind (:ok sr)) :tuple))
                           (:elements (:ok sr)))))]
    (if (and (every? :ok prefix-res)
             (or (nil? suffix) (some? suffix-elems)))
      (let [all-ts (concat (map :ok prefix-res) suffix-elems)]
        (cond
          (empty? all-ts) {:err ["Cannot infer type of 0-arg arithmetic op"]}
          (not (every? #(= (:kind %) :primitive) all-ts))
          {:err ["Non-primitive operand in arithmetic op"]}
          (some #(contains? float-prim-names (:name %)) all-ts)
          (ok {:kind :primitive :name 'd0.core/Float64})
          (every? #(contains? int-prim-names (:name %)) all-ts)
          (ok {:kind :primitive :name 'd0.core/Int64})
          :else {:err ["Cannot infer numeric type"]}))
      {:err ["Cannot infer operand types"]})))

(defn- java-object-type? [t]
  (and (= (:kind t) :java) (= (:class t) "java.lang.Object")))

(defn infer-expr-type
  "Infer the static D0 type descriptor of `expr` in `state` (used for `&`
  tuple/struct splicing and JVM type-hint generation)."
  [expr state]
  (cond
    (or (nil? expr) (= expr 'd0.core/null)) (ok {:kind :java :class "java.lang.Void"})
    (integer? expr) (ok {:kind :primitive :name 'd0.core/Int64})
    (number? expr)  (ok {:kind :primitive :name 'd0.core/Float64})
    (boolean? expr) (ok {:kind :primitive :name 'd0.core/Bool})
    (string? expr)  (ok {:kind :primitive :name 'd0.core/String})

    (contains? (:binding-types state) expr)
    (let [bt (get (:binding-types state) expr)]
      (if (fn? bt) (bt state) (ok bt)))

    (seq? expr)
    (let [head (first expr)
          head-str (str head)]
      (cond
        (= head-str "d0.core/new")
        (ct/eval-type (second expr) state)

        (or (= head-str "d0.core/literal")
            (= head-str "d0.core/literal-name")
            (= head-str "d0.core/const")
            (contains? (get-in state [:registry :const->decl]) head))
        (let-s [v (ct/eval-const expr state)]
               (infer-const-type v))

        (contains? bool-ops head-str)
        (ok {:kind :primitive :name 'd0.core/Bool})

        (contains? arith-ops head-str)
        (infer-arith-type (rest expr) state)

        (= head-str "d0.core/call")
        (let [[_ cls-expr method-expr & args] expr
              cls-res (ct/eval-const cls-expr state)
              m-res (ct/eval-const method-expr state)
              [prefix suffix] (split-amp-args args)
              n-args (if suffix
                       (let [sr (infer-expr-type suffix state)]
                         (when (and (:ok sr) (= (:kind (:ok sr)) :tuple))
                           (+ (count prefix) (count (:elements (:ok sr))))))
                       (count prefix))]
          (if (and (:ok cls-res) (:ok m-res) n-args)
            (if-let [intr-rt (get ct/*intrinsic-return-types* [(str (:ok cls-res)) (str (:ok m-res))])]
              (ok intr-rt)
              (if-let [rt (ct/java-static-return-type (str (:ok cls-res)) (str (:ok m-res)) n-args)]
                (ok rt)
                ;; For overloaded numeric static methods like Math/max, infer from arg types if uniform
                (infer-arith-type args state)))
            {:err ["Cannot infer return type of call:" expr]}))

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

        (= head-str "d0.core/let!")
        (infer-expr-type (nth expr 2) state)

        (= head-str "d0.core/if")
        (let [t-res (infer-expr-type (nth expr 2) state)]
          (if (:ok t-res)
            t-res
            (infer-expr-type (nth expr 3) state)))

        (= head-str "d0.core/with")
        (let [[_ impl-form body] expr
              entry (make-with-entry impl-form state)]
          (infer-expr-type body (update state :local-impls #(cons entry %))))

        (= head-str "d0.core/fn")
        (let [expected (:expected-type state)]
          (if (= (:kind expected) :fn)
            (ok expected)
            {:err ["Cannot infer Fn type for lambda expression without contextual expected type:" expr]}))

        (= head-str "d0.core/apply")
        (let-s [ft (infer-expr-type (second expr) (assoc state :expected-type nil))]
               (if (= (:kind ft) :fn)
                 (ok (:ret ft))
                 {:err ["apply expects a Fn expression, got:" ft]}))

        (= head-str "d0.core/get")
        (if (= (count expr) 2)
          (let-s [ttype (infer-expr-type (second expr) state)]
                 (if (= (:kind ttype) :mutable)
                   (ok (:inner ttype))
                   {:err ["1-arg get expects a mutable type, got:" ttype]}))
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

                     :else {:err ["Cannot get" k "from type" ttype]}))))

        (contains? (get-in state [:registry :method->decl]) head)
        (let [decl (get-in state [:registry :method->decl head])
              trait-sym (:trait decl)
              trait-info (get-in state [:registry :traits trait-sym])
              node-sym (second expr)
              node-res (ct/resolve-node-expr node-sym state)]
          (if (:err node-res)
            {:err ["Unknown tree node" node-sym "in method call" head]}
            (let [ast-node (:ok node-res)
                  arg-exprs (drop 2 expr)
                  node-arg-vals (vec (keep (fn [[pt ae]]
                                             (when (node-param-type? pt)
                                               (:ok (ct/resolve-node-expr ae state))))
                                           (map vector (:params decl) arg-exprs)))
                  dast-match (dast/query-dast-match ast-node trait-sym
                                                    (count (:params trait-info))
                                                    (:src-ps state))
                  tr-nodes (if dast-match
                             (zipmap (:params trait-info) (:args dast-match))
                             {})
                  decl-res (ct/eval-type (:ret decl)
                                         (assoc state :nodes (merge (:nodes state)
                                                                    tr-nodes
                                                                    {'d0.core/this ast-node})))
                  infer-key [head (canonical-node-key ast-node) (mapv canonical-node-key node-arg-vals)]
                  infer-stack (or (:infer-stack state) #{})]
              (cond
                (and (:ok decl-res)
                     (#{:tuple :struct :java :mutable :fn} (:kind (:ok decl-res)))
                     (not (java-object-type? (:ok decl-res))))
                decl-res

                (contains? infer-stack infer-key)
                decl-res

                :else
                (let [disp (dast/dispatch-impl trait-sym ast-node state)]
                  (if (:ok disp)
                    (let [{:keys [impl pat-bindings dast-match]} (:ok disp)
                          mem-res (dast/resolve-impl-member (:parsed-defs impl) :methods head
                                                            (:def dast-match) trait-sym ast-node)]
                      (if (:ok mem-res)
                        (let [{:keys [member def-bindings]} (:ok mem-res)
                              part-res (partition-method-args (:params decl) (:params member) arg-exprs state head)]
                          (if (:ok part-res)
                            (let [{:keys [node-bindings val-params val-arg-exprs]} (:ok part-res)
                                  callee-nodes (merge (:captured-nodes impl)
                                                      {'d0.core/this ast-node}
                                                      (zipmap (:tr-args impl) (:args dast-match))
                                                      pat-bindings
                                                      def-bindings
                                                      node-bindings)
                                  param-types (into {}
                                                    (map (fn [param arg-expr]
                                                           [param (fn [use-state]
                                                                    (infer-expr-type arg-expr
                                                                                     (assoc state
                                                                                            :local-impls (:local-impls use-state)
                                                                                            :infer-stack (:infer-stack use-state))))])
                                                         val-params
                                                         val-arg-exprs))
                                  callee-bt (merge (:captured-binding-types impl) param-types)
                                  body-res (infer-expr-type (:expr member)
                                                            (assoc state
                                                                   :nodes callee-nodes
                                                                   :binding-types callee-bt
                                                                   :infer-stack (conj infer-stack infer-key)))]
                              (cond
                                (and (:ok decl-res) (java-object-type? (:ok decl-res)) (:ok body-res))
                                body-res

                                (and (:ok body-res) (#{:tuple :struct :mutable :fn} (:kind (:ok body-res))))
                                body-res

                                :else decl-res))
                            decl-res))
                        decl-res))
                    decl-res))))))

        :else {:err ["Cannot infer type of expression:" expr]}))

    :else {:err ["Cannot infer type of expression:" expr]}))

(defn- hint-if-needed
  "Attach `{:tag ref-tag}` to `compiled-form` when `ref-tag` is non-nil and
  `compiled-form` does not already carry that static type in Clojure."
  [compiled-form ref-tag state]
  (cond
    (nil? ref-tag) compiled-form
    (and (symbol? compiled-form)
         (= (get (:hinted-locals state) compiled-form) ref-tag)) compiled-form
    (and (seq? compiled-form)
         (= (first compiled-form) 'new)
         (= (second compiled-form) ref-tag)) compiled-form
    (and (string? compiled-form) (= ref-tag 'String)) compiled-form
    (and (instance? clojure.lang.IObj compiled-form)
         (= (:tag (meta compiled-form)) ref-tag)) compiled-form
    :else (ct/with-tag compiled-form ref-tag)))

(defn- resolve-virtual-tuple
  "If `expr` is a symbol bound to a variadic lambda's virtual tuple, return its
  `{:elements :forms}` descriptor; otherwise nil."
  [expr state]
  (when (symbol? expr)
    (get (:virtual-tuples state) expr)))

(defn- compile-let [d0-bindings expr state clj-bindings]
  (if (empty? d0-bindings)
    (let-s [expr' (compile-expr expr state)]
           (ok `(let ~(vec clj-bindings) ~expr')))
    (let [[var vexpr & others] d0-bindings
          [var' used'] (alloc-local-name (:used-names state) var)
          vstate (assoc state :expected-type nil)]
      (let-s [vexpr' (compile-expr vexpr vstate)]
             (let [vt-res (infer-expr-type vexpr vstate)
                   vt (:ok vt-res)
                   ref-tag (when vt (ct/d0-type->ref-tag vt state))
                   var-binding (-> var'
                                   (ct/with-tag ref-tag)
                                   (ct/with-d0-type vt state))
                   state' (-> state
                              (assoc :used-names used')
                              (update :bindings assoc var var')
                              (update :virtual-tuples dissoc var)
                              (cond-> vt
                                (-> (assoc-in [:binding-types var] vt)
                                    (assoc-in [:local-d0-types var'] vt)))
                              (cond-> ref-tag
                                (assoc-in [:hinted-locals var'] ref-tag)))]
               (compile-let others expr state' (conj clj-bindings var-binding vexpr')))))))

(defn- compile-exprs
  ([exprs state]
   (compile-exprs exprs nil state))
  ([exprs expected-types state]
   (loop [exprs exprs
          etypes expected-types
          acc []]
     (if (empty? exprs)
       (ok acc)
       (let [et (first etypes)]
         (let-s [e' (compile-expr (first exprs) (assoc state :expected-type et))]
                (recur (rest exprs) (rest etypes) (conj acc e'))))))))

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

(defn- deforest-new-expr
  "If `expr` (peeling off enclosing `clojure.core/let` forms) terminates in
  `(new RecName a0 ... a_{n-1})` with `n` args, return `[flat-bindings args]`
  so spliced tuple/struct construction avoids allocating a temporary
  intermediate record (essential under no-GC LLVM and faster on JVM too)."
  [expr n]
  (loop [e expr
         bindings []]
    (cond
      (and (seq? e) (= (first e) 'clojure.core/let) (= (count e) 3))
      (recur (nth e 2) (into bindings (second e)))

      (and (seq? e) (= (first e) 'new) (= (count (drop 2 e)) n))
      [bindings (vec (drop 2 e))]

      :else nil)))

(defn- protect-prefix-against-suffix-bindings
  "Ensure expressions in `prefix'` are evaluated before `suffix-bindings` and
  cannot be captured by any local bound in `suffix-bindings`."
  [prefix' prefix-types suffix-bindings state]
  (if (or (empty? suffix-bindings) (empty? prefix'))
    [[] prefix']
    (let [bound-in-suffix (set (take-nth 2 suffix-bindings))]
      (loop [ps prefix'
             pts prefix-types
             st state
             pre-bs []
             out-ps []]
        (if (empty? ps)
          [pre-bs out-ps]
          (let [p (first ps)
                pt (first pts)]
            (if (or (number? p) (string? p) (boolean? p) (nil? p)
                    (and (symbol? p) (not (contains? bound-in-suffix p))))
              (recur (rest ps) (rest pts) st pre-bs (conj out-ps p))
              (let [[tmp used'] (alloc-temp-name! "pre" st)
                    tmp-b (cond-> tmp
                            pt (ct/with-d0-type pt st))]
                (recur (rest ps) (rest pts) (assoc st :used-names used')
                       (conj pre-bs tmp-b p) (conj out-ps tmp))))))))))

(defn- compile-spliced-args
  "Compile `args` (possibly ending with `d0.core/& suffix-expr`). Returns a
  status with `{:let-bindings [...] :args [...] :arg-types [...]}` where
  `:let-bindings` is a flat vector `[tmp suffix']` if unpacking was needed."
  ([args expected-kind state]
   (compile-spliced-args args expected-kind nil state))
  ([args expected-kind expected-elem-types state]
   (let [[prefix suffix] (split-amp-args args)
         prefix-expected (mapv (fn [i]
                                 (when (and expected-elem-types (< i (count expected-elem-types)))
                                   (nth expected-elem-types i)))
                               (range (count prefix)))
         prefix-types (mapv (fn [expr et]
                              (:ok (infer-expr-type expr (assoc state :expected-type et))))
                            prefix prefix-expected)]
     (if (nil? suffix)
       (let-s [prefix' (compile-exprs prefix prefix-expected state)]
              (ok {:let-bindings [] :args prefix' :arg-types prefix-types}))
       (if-let [vt (when (#{:tuple :struct} expected-kind)
                     (resolve-virtual-tuple suffix state))]
         (let-s [prefix' (compile-exprs prefix prefix-expected state)]
                (ok {:let-bindings []
                     :args (into prefix' (:forms vt))
                     :arg-types (into prefix-types (:elements vt))}))
         (let-s [prefix' (compile-exprs prefix prefix-expected state)
                 suffix-type (infer-expr-type suffix (assoc state :expected-type nil))]
                (cond
                  (and (= expected-kind :tuple) (= (:kind suffix-type) :tuple))
                  (let [elems (:elements suffix-type)
                        n (count elems)]
                    (if (zero? n)
                      (ok {:let-bindings [] :args prefix' :arg-types prefix-types})
                      (let [[tmp used'] (alloc-temp-name! "rest" state)
                            ref-tag (ct/d0-type->ref-tag suffix-type state)
                            tmp-binding (-> tmp
                                            (ct/with-tag ref-tag)
                                            (ct/with-d0-type suffix-type state))]
                        (let-s [suffix' (compile-expr suffix (assoc state :used-names used' :expected-type nil))]
                               (if-let [[def-bs def-args] (when ct/*emit-d0-types*
                                                            (deforest-new-expr suffix' n))]
                                 (let [[pre-bs prefix''] (protect-prefix-against-suffix-bindings
                                                          prefix' prefix-types def-bs (assoc state :used-names used'))]
                                   (ok {:let-bindings (into pre-bs def-bs)
                                        :args (into prefix'' def-args)
                                        :arg-types (into prefix-types elems)}))
                                 (let [unpacked (mapv (fn [i elem-t]
                                                        (-> (list (symbol (str ".f" i)) tmp)
                                                            (ct/with-d0-type elem-t state)
                                                            (cond-> ct/*emit-d0-types*
                                                              (vary-meta assoc :d0/target-type (ct/d0-type->meta-type suffix-type state)))))
                                                      (range n) elems)]
                                   (ok {:let-bindings [tmp-binding suffix']
                                        :args (into prefix' unpacked)
                                        :arg-types (into prefix-types elems)})))))))

                  (and (= expected-kind :struct) (= (:kind suffix-type) :struct))
                  (let [fields (:fields suffix-type)
                        fnames (mapv :name fields)
                        ftypes (mapv :type fields)
                        n (count fnames)]
                    (if (empty? fnames)
                      (ok {:let-bindings [] :args prefix' :arg-types prefix-types})
                      (let [[tmp used'] (alloc-temp-name! "rest" state)
                            ref-tag (ct/d0-type->ref-tag suffix-type state)
                            tmp-binding (-> tmp
                                            (ct/with-tag ref-tag)
                                            (ct/with-d0-type suffix-type state))]
                        (let-s [suffix' (compile-expr suffix (assoc state :used-names used' :expected-type nil))]
                               (if-let [[def-bs def-args] (when ct/*emit-d0-types*
                                                            (deforest-new-expr suffix' n))]
                                 (let [[pre-bs prefix''] (protect-prefix-against-suffix-bindings
                                                          prefix' prefix-types def-bs (assoc state :used-names used'))]
                                   (ok {:let-bindings (into pre-bs def-bs)
                                        :args (into prefix'' def-args)
                                        :arg-types (into prefix-types ftypes)}))
                                 (let [unpacked (mapv (fn [fname ftype]
                                                        (-> (list (field-access-sym fname) tmp)
                                                            (ct/with-d0-type ftype state)
                                                            (cond-> ct/*emit-d0-types*
                                                              (vary-meta assoc :d0/target-type (ct/d0-type->meta-type suffix-type state)))))
                                                      fnames ftypes)]
                                   (ok {:let-bindings [tmp-binding suffix']
                                        :args (into prefix' unpacked)
                                        :arg-types (into prefix-types ftypes)})))))))

                  (and (= expected-kind :struct) (= (:kind suffix-type) :tuple))
                  (let [elems (:elements suffix-type)
                        n (count elems)]
                    (if (zero? n)
                      (ok {:let-bindings [] :args prefix' :arg-types prefix-types})
                      (let [[tmp used'] (alloc-temp-name! "rest" state)
                            ref-tag (ct/d0-type->ref-tag suffix-type state)
                            tmp-binding (-> tmp
                                            (ct/with-tag ref-tag)
                                            (ct/with-d0-type suffix-type state))]
                        (let-s [suffix' (compile-expr suffix (assoc state :used-names used' :expected-type nil))]
                               (if-let [[def-bs def-args] (when ct/*emit-d0-types*
                                                            (deforest-new-expr suffix' n))]
                                 (let [[pre-bs prefix''] (protect-prefix-against-suffix-bindings
                                                          prefix' prefix-types def-bs (assoc state :used-names used'))]
                                   (ok {:let-bindings (into pre-bs def-bs)
                                        :args (into prefix'' def-args)
                                        :arg-types (into prefix-types elems)}))
                                 (let [unpacked (mapv (fn [i elem-t]
                                                        (-> (list (symbol (str ".f" i)) tmp)
                                                            (ct/with-d0-type elem-t state)
                                                            (cond-> ct/*emit-d0-types*
                                                              (vary-meta assoc :d0/target-type (ct/d0-type->meta-type suffix-type state)))))
                                                      (range n) elems)]
                                   (ok {:let-bindings [tmp-binding suffix']
                                        :args (into prefix' unpacked)
                                        :arg-types (into prefix-types elems)})))))))

                  :else
                  {:err ["Incompatible type after &: expected" expected-kind
                         "but got" suffix-type]})))))))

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

(defn- eval-decl-types
  "Evaluate declared runtime parameter types (excluding compile-time `Node`
  parameters) and return type for `decl` using `trait-info`, `dast-match`, and
  the receiver `ast-node` (bound to `d0.core/this`)."
  [decl trait-info dast-match ast-node val-decl-param-types state]
  (let [tr-nodes (zipmap (:params trait-info) (:args dast-match))
        tstate (assoc state :nodes (merge (:nodes state) tr-nodes {'d0.core/this ast-node}))
        param-types (mapv #(let [r (ct/eval-type % tstate)] (:ok r)) val-decl-param-types)
        ret-type (:ok (ct/eval-type (:ret decl) tstate))]
    {:param-types param-types
     :ret-type ret-type}))

(defn- resolve-with-local-binding
  "If local `with` impl `entry` defines 0-arg method `mname` whose body is a
  symbol bound in `(:captured-bindings entry)`, resolve that binding to its
  compiled Clojure local symbol (or nil)."
  [entry mname state]
  (when-let [m (get-in entry [:parsed-defs :defaults :methods mname])]
    (let [mexpr (:expr m)]
      (when (and (empty? (:params m))
                 (symbol? mexpr)
                 (contains? (:captured-bindings entry) mexpr))
        (let [b (get (:captured-bindings entry) mexpr)
              resolved (if (fn? b)
                         (:ok (b (assoc state
                                        :bindings (:captured-bindings entry))))
                         b)]
          (when (symbol? resolved)
            resolved))))))

(defn- find-with-origin
  "If `local-sym` is the compiled result of an active concrete-node local `with`
  impl in `state`, return a descriptor `{:local :trait :concrete-node :method
  :orig-with-id}` so call sites that rebind that `(trait, concrete-node)` via a
  newer `with` pass the rebound local instead of the stale captured one."
  [local-sym state]
  (let [seen-keys (atom #{})]
    (some (fn [entry]
            (when (contains? entry :concrete-node)
              (let [cnode (:concrete-node entry)
                    k [(:trait entry) (canonical-node-key cnode)]]
                (when-not (contains? @seen-keys k)
                  (swap! seen-keys conj k)
                  (let [methods (get-in entry [:parsed-defs :defaults :methods])]
                    (when (= (count methods) 1)
                      (let [[mname _] (first methods)]
                        (when (= (resolve-with-local-binding entry mname state) local-sym)
                          {:local local-sym
                           :trait (:trait entry)
                           :concrete-node cnode
                           :method mname
                           :orig-with-id (:with-id entry)}))))))))
          (:local-impls state))))

(defn- resolve-extra-arg
  "Resolve one captured `extra-arg` spec at call site `call-state`. If the
  captured local originated from a concrete-node `with` impl and `call-state`
  has a newer matching `with` impl, return the newly bound local; otherwise
  return `(:local spec)`."
  [spec call-state]
  (if-let [tr (:trait spec)]
    (let [cnode (:concrete-node spec)
          matching (some (fn [entry]
                           (when (and (= (:trait entry) tr)
                                      (pattern/match-impl entry cnode))
                             entry))
                         (:local-impls call-state))]
      (if (and matching (not= (:with-id matching) (:orig-with-id spec)))
        (or (resolve-with-local-binding matching (:method spec) call-state)
            (:local spec))
        (:local spec)))
    (:local spec)))

(defn- snapshot-cyclic-state [s]
  {:cyclic-frames (:cyclic-frames s)
   :emitted-fns (:emitted-fns s)
   :used-fn-names (:used-fn-names s)})

(defn- restore-cyclic-state! [shared snap]
  (swap! shared merge snap))

(defn- guaranteed-prim-type
  "Conservatively returns `'long` or `'double` when Clojure is guaranteed to
  infer that exact primitive type for `form` given the sets of known primitive
  locals `long-locals` and `double-locals`, or `nil` otherwise."
  [form long-locals double-locals]
  (cond
    (symbol? form)
    (cond
      (contains? long-locals form) 'long
      (contains? double-locals form) 'double
      :else nil)

    (integer? form) 'long
    (float? form) 'double

    (seq? form)
    (let [op (first form)
          args (rest form)]
      (cond
        (= op 'clojure.lang.RT/longCast) 'long
        (= op 'clojure.lang.RT/doubleCast) 'double

        (and (#{'clojure.core/+ 'clojure.core/- 'clojure.core/* 'clojure.core/rem} op)
             (seq args))
        (let [arg-types (map #(guaranteed-prim-type % long-locals double-locals) args)]
          (cond
            (every? #(= % 'long) arg-types) 'long
            (and (not= op 'clojure.core/rem)
                 (every? #(#{'long 'double} %) arg-types)
                 (some #(= % 'double) arg-types)) 'double
            :else nil))

        :else nil))

    :else nil))

(defn- coerce-recur-arg [arg param-tag long-locals double-locals]
  (if ct/*emit-d0-types*
    arg
    (case param-tag
      long (if (= (guaranteed-prim-type arg long-locals double-locals) 'long)
             arg
             (list 'clojure.lang.RT/longCast arg))
      double (if (= (guaranteed-prim-type arg long-locals double-locals) 'double)
               arg
               (list 'clojure.lang.RT/doubleCast arg))
      arg)))

(defn- rewrite-self-tail-calls
  "Rewrite direct self-calls to `fn-sym` in tail position of `body` into
  Clojure `(recur ...)` forms so outlined loops and tail-recursive functions
  compile to O(1)-stack JVM jumps. Coerces arguments targeting primitive
  `^long`/`^double` parameters when not already provably primitive."
  [body fn-sym hinted-params]
  (let [arity (count hinted-params)
        param-tags (mapv #(:tag (meta %)) hinted-params)
        init-longs (set (keep #(when (= (:tag (meta %)) 'long) %) hinted-params))
        init-doubles (set (keep #(when (= (:tag (meta %)) 'double) %) hinted-params))]
    (letfn [(walk [form shadowed long-locals double-locals]
              (if-not (seq? form)
                form
                (let [op (first form)]
                  (cond
                    (= op 'if)
                    (let [[_ test then & more] form]
                      (if (seq more)
                        (list 'if test
                              (walk then shadowed long-locals double-locals)
                              (walk (first more) shadowed long-locals double-locals))
                        (list 'if test
                              (walk then shadowed long-locals double-locals))))

                    (and (#{'let 'clojure.core/let} op)
                         (>= (count form) 3)
                         (vector? (second form)))
                    (let [[_ bindings & body-forms] form
                          [shadowed' longs' doubles']
                          (reduce (fn [[sh ls ds] [b v]]
                                    (if (symbol? b)
                                      (let [pt (guaranteed-prim-type v ls ds)]
                                        [(conj sh b)
                                         (if (= pt 'long) (conj ls b) (disj ls b))
                                         (if (= pt 'double) (conj ds b) (disj ds b))])
                                      [sh ls ds]))
                                  [shadowed long-locals double-locals]
                                  (partition 2 bindings))
                          prefix (butlast body-forms)
                          tail (walk (last body-forms) shadowed' longs' doubles')]
                      (apply list op bindings (concat prefix [tail])))

                    (and (= op 'do) (>= (count form) 2))
                    (let [exprs (rest form)
                          prefix (butlast exprs)
                          tail (walk (last exprs) shadowed long-locals double-locals)]
                      (apply list 'do (concat prefix [tail])))

                    (and (= op fn-sym)
                         (not (contains? shadowed fn-sym))
                         (= (count (rest form)) arity))
                    (let [args' (map (fn [arg tag]
                                       (coerce-recur-arg arg tag long-locals double-locals))
                                     (rest form)
                                     param-tags)]
                      (apply list 'recur args'))

                    :else form))))]
      (walk body #{} init-longs init-doubles))))

(defn- outline-cyclic-frame!
  "Outline a cyclic method frame into a top-level Clojure `defn` (with JVM type
  hints from the D0 method declaration and lambda-lifting if the body captures
  outer Clojure locals). Restores any inner cyclic frames created during
  speculative or non-converged passes and iterates to a fixed point on captured
  locals so nested/mutually-recursive loops always call outer frames with their
  final lambda-lifted arity. Returns a status with the call form."
  [frame-id spec-snap method-sym ast-node decl trait-info dast-match member impl
   callee-nodes val-params val-decl-param-types val-arg-exprs state]
  (let [shared (:shared state)
        _ (restore-cyclic-state! shared spec-snap)
        fn-sym (alloc-fn-name! method-sym ast-node shared)
        base-snap (snapshot-cyclic-state @shared)
        outer-locals (:used-names state)
        [clj-params eager-bindings body-used] (bind-params val-params outer-locals)
        {:keys [param-types ret-type]} (eval-decl-types decl trait-info dast-match ast-node val-decl-param-types state)
        eager-param-types (into {}
                                (map (fn [param ptype arg-expr]
                                       [param (if (and ptype (not (java-object-type? ptype)))
                                                ptype
                                                (fn [_use-state]
                                                  (infer-expr-type arg-expr state)))])
                                     val-params
                                     param-types
                                     val-arg-exprs))
        param-hinted-locals (into {}
                                  (keep (fn [[p' ptype]]
                                          (when-let [rt (when ptype (ct/d0-type->ref-tag ptype state))]
                                            [p' rt]))
                                        (map vector clj-params param-types)))
        param-local-d0-types (into {}
                                   (keep (fn [[p' ptype]]
                                           (when ptype [p' ptype]))
                                         (map vector clj-params param-types)))
        body-state (assoc state
                          :nodes callee-nodes
                          :bindings (merge (:captured-bindings impl) eager-bindings)
                          :binding-types (merge (:captured-binding-types impl) eager-param-types)
                          :hinted-locals (merge (:captured-hinted-locals impl)
                                                (:hinted-locals state)
                                                param-hinted-locals)
                          :local-d0-types (merge (:captured-local-d0-types impl)
                                                 (:local-d0-types state)
                                                 param-local-d0-types)
                          :virtual-tuples (or (:captured-virtual-tuples impl) {})
                          :used-names body-used
                          :expected-type ret-type
                          :call-stack (conj (:call-stack state) frame-id))
        compile-outlined-body #(compile-expr (:expr member) body-state)
        effective-ret-type (if (and ret-type (not (java-object-type? ret-type)))
                             ret-type
                             (or (:ok (infer-expr-type (:expr member) body-state))
                                 ret-type))]
    (let-s [[free-caps extra-arg-specs final-body]
            (loop [extra-args []]
              (let [specs (mapv #(or (find-with-origin % state) {:local %}) extra-args)]
                (swap! shared assoc-in [:cyclic-frames frame-id]
                       {:fn-sym fn-sym
                        :emitted? false
                        :compiling? true
                        :extra-args extra-args
                        :extra-arg-specs specs})
                (let [body-res (compile-outlined-body)]
                  (if (:err body-res)
                    body-res
                    (let [body' (:ok body-res)
                          free-caps (free-locals-in body' outer-locals)]
                      (if (= free-caps extra-args)
                        (ok [free-caps specs body'])
                        (do
                          (restore-cyclic-state! shared base-snap)
                          (recur free-caps))))))))
            init-args' (compile-exprs val-arg-exprs param-types state)]
           (let [all-params (vec (concat free-caps clj-params))
                 allow-prim? (<= (count all-params) 4)
                 tag-fn (if allow-prim? ct/d0-type->fn-tag ct/d0-type->ref-tag)
                 cap-types (mapv #(get (:local-d0-types state) %) free-caps)
                 all-param-types (concat cap-types param-types)
                 hinted-params (mapv (fn [p pt]
                                       (-> p
                                           (ct/with-tag (when pt (tag-fn pt state)))
                                           (ct/with-d0-type pt state)))
                                     all-params
                                     all-param-types)
                 ret-tag (when effective-ret-type (tag-fn effective-ret-type state))
                 hinted-params-vec (-> hinted-params
                                       (ct/with-tag ret-tag)
                                       (ct/with-d0-type effective-ret-type state))
                 tail-body (rewrite-self-tail-calls final-body fn-sym hinted-params)
                 defn-form `(defn ~fn-sym ~hinted-params-vec ~tail-body)]
             (swap! shared (fn [s]
                             (-> s
                                 (assoc-in [:cyclic-frames frame-id :emitted?] true)
                                 (assoc-in [:cyclic-frames frame-id :compiling?] false)
                                 (assoc-in [:cyclic-frames frame-id :extra-args] free-caps)
                                 (assoc-in [:cyclic-frames frame-id :extra-arg-specs] extra-arg-specs)
                                 (update :emitted-fns conj {:fn-sym fn-sym
                                                            :form defn-form}))))
             (ok (apply list fn-sym (concat free-caps init-args')))))))

(defn- compile-method-call [method-sym node-sym arg-exprs state]
  (let [registry (:registry state)
        decl (get-in registry [:method->decl method-sym])
        trait-sym (:trait decl)
        trait-info (get-in registry [:traits trait-sym])
        node-res (ct/resolve-node-expr node-sym state)]
    (if (:err node-res)
      {:err ["Unknown tree node" node-sym "in call to method" method-sym]}
      (let [ast-node (:ok node-res)]
        (let-s [{:keys [impl pat-bindings dast-match]} (dast/dispatch-impl trait-sym ast-node state)
                {:keys [member def-bindings]} (dast/resolve-impl-member
                                               (:parsed-defs impl)
                                               :methods
                                               method-sym
                                               (:def dast-match)
                                               trait-sym
                                               ast-node)
                {:keys [node-bindings node-arg-vals val-params val-param-types val-arg-exprs]}
                (partition-method-args (:params decl) (:params member) arg-exprs state method-sym)]
               (let [used-match-def? (and (some? (:def dast-match))
                                          (seq (:match-defs (:parsed-defs impl))))
                     frame-id (make-frame-id method-sym ast-node (:def dast-match)
                                             used-match-def? impl node-arg-vals)
                     shared (:shared state)
                     cyclic-entry (get-in @shared [:cyclic-frames frame-id])
                     base-call-stack (if (contains? impl :captured-call-stack)
                                       (:captured-call-stack impl)
                                       (:call-stack state))]
                 (cond
                   ;; Already outlined or currently compiling its outlined body: emit direct call.
                   (and cyclic-entry (or (:emitted? cyclic-entry) (:compiling? cyclic-entry)))
                   (let [{:keys [param-types]} (eval-decl-types decl trait-info dast-match ast-node val-param-types state)]
                     (let-s [args' (compile-exprs val-arg-exprs param-types state)]
                            (let [resolved-extras (mapv #(resolve-extra-arg % state)
                                                        (:extra-arg-specs cyclic-entry))]
                              (ok (apply list (:fn-sym cyclic-entry)
                                         (concat resolved-extras args'))))))

                   ;; Cycle back-edge detected on active call stack: mark cyclic & emit direct call.
                   (contains? base-call-stack frame-id)
                   (let [{:keys [param-types]} (eval-decl-types decl trait-info dast-match ast-node val-param-types state)
                         fn-sym (if cyclic-entry
                                  (:fn-sym cyclic-entry)
                                  (let [s (alloc-fn-name! method-sym ast-node shared)]
                                    (swap! shared assoc-in [:cyclic-frames frame-id]
                                           {:fn-sym s
                                            :emitted? false
                                            :compiling? false
                                            :extra-args []
                                            :extra-arg-specs []})
                                    s))]
                     (let-s [args' (compile-exprs val-arg-exprs param-types state)]
                            (ok (apply list fn-sym args'))))

                   ;; Normal call: inline speculatively; if a cycle was discovered while inlining,
                   ;; outline this frame into a recursive Clojure function.
                   :else
                   (let [callee-nodes (merge (:captured-nodes impl)
                                             {'d0.core/this ast-node}
                                             (zipmap (:tr-args impl) (:args dast-match))
                                             pat-bindings
                                             def-bindings
                                             node-bindings)
                         {:keys [param-types ret-type]} (eval-decl-types decl trait-info dast-match ast-node val-param-types state)
                         param-thunks (into {}
                                            (map (fn [param ptype arg-expr]
                                                   [param (fn [use-state]
                                                            (compile-expr arg-expr
                                                                          (assoc state
                                                                                 :used-names (:used-names use-state)
                                                                                 :local-impls (:local-impls use-state)
                                                                                 :expected-type ptype
                                                                                 :hinted-locals (merge (:hinted-locals state)
                                                                                                       (:hinted-locals use-state))
                                                                                 :local-d0-types (merge (:local-d0-types state)
                                                                                                        (:local-d0-types use-state)))))])
                                                 val-params
                                                 param-types
                                                 val-arg-exprs))
                         param-type-map (into {}
                                              (map (fn [param ptype arg-expr]
                                                     [param (if (and ptype
                                                                     (#{:tuple :struct :java :mutable :fn} (:kind ptype))
                                                                     (not (java-object-type? ptype)))
                                                              ptype
                                                              (fn [use-state]
                                                                (let [r (infer-expr-type arg-expr
                                                                                         (assoc state
                                                                                                :local-impls (:local-impls use-state)
                                                                                                :expected-type ptype))]
                                                                  (if (:ok r) r (if ptype (ok ptype) r)))))])
                                                   val-params
                                                   param-types
                                                   val-arg-exprs))
                         param-vtuples (into {}
                                             (keep (fn [[param arg-expr]]
                                                     (when-let [vt (resolve-virtual-tuple arg-expr state)]
                                                       [param vt]))
                                                   (map vector val-params val-arg-exprs)))
                         callee-bindings (merge (:captured-bindings impl) param-thunks)
                         callee-binding-types (merge (:captured-binding-types impl) param-type-map)
                         callee-state (assoc state
                                             :nodes callee-nodes
                                             :bindings callee-bindings
                                             :binding-types callee-binding-types
                                             :virtual-tuples (merge (:captured-virtual-tuples impl) param-vtuples)
                                             :expected-type ret-type
                                             :hinted-locals (merge (:captured-hinted-locals impl)
                                                                   (:hinted-locals state))
                                             :local-d0-types (merge (:captured-local-d0-types impl)
                                                                    (:local-d0-types state))
                                             :call-stack (conj base-call-stack frame-id))]
                     (let [spec-snap (snapshot-cyclic-state @shared)]
                       (let-s [spec-res (compile-expr (:expr member) callee-state)]
                              (let [after-entry (get-in @shared [:cyclic-frames frame-id])]
                                (if (and after-entry (not (:emitted? after-entry)))
                                  (outline-cyclic-frame! frame-id spec-snap method-sym ast-node
                                                         decl trait-info dast-match
                                                         member impl callee-nodes
                                                         val-params val-param-types val-arg-exprs state)
                                  (ok spec-res)))))))))))))

(defmulti compile-form #(-> % first str) :default :default)

(defmethod compile-form :default [f]
  (constantly {:err ["Unsupported form" (first f)]}))

(defn- coerce-mutable-val [val-form cast-sym]
  (cond
    (nil? cast-sym) val-form
    (and (seq? val-form) (= (first val-form) cast-sym)) val-form
    (and (= cast-sym 'clojure.lang.RT/longCast) (integer? val-form)) val-form
    (and (= cast-sym 'clojure.lang.RT/doubleCast) (float? val-form)) val-form
    (and (= cast-sym 'clojure.lang.RT/booleanCast) (boolean? val-form)) val-form
    :else (list cast-sym val-form)))

(defn- compile-let! [d0-bindings expr state set-forms]
  (if (empty? d0-bindings)
    (let-s [expr' (compile-expr expr state)]
           (cond
             (empty? set-forms) (ok expr')
             (and (seq? expr') (= (first expr') 'do))
             (ok (apply list 'do (concat set-forms (rest expr'))))
             :else
             (ok (apply list 'do (concat set-forms [expr'])))))
    (let [[target vexpr & others] d0-bindings]
      (let-s [ttype (infer-expr-type target (assoc state :expected-type nil))
              target' (compile-expr target (assoc state :expected-type nil))]
             (if (= (:kind ttype) :mutable)
               (let-s [vexpr' (compile-expr vexpr (assoc state :expected-type (:inner ttype)))]
                      (let [{:keys [tag cast]} (ct/mutable-array-info (:inner ttype))
                            target'' (hint-if-needed target' tag state)
                            val-form (coerce-mutable-val vexpr' cast)
                            set-form (list 'clojure.lang.RT/aset target'' 0 val-form)]
                        (compile-let! others expr state (conj set-forms set-form))))
               {:err ["let! target must have a (mutable T) type, got:" ttype]})))))

(defmethod compile-form "d0.core/let" [[_let bindings expr]]
  (fn [state]
    (compile-let bindings expr state [])))

(defmethod compile-form "d0.core/let!" [[_let! bindings expr]]
  (fn [state]
    (compile-let! bindings expr state [])))

(defmethod compile-form "d0.core/if" [[_if cond then else]]
  (fn [state]
    (let-s [cond' (compile-expr cond (assoc state :expected-type nil))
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

(defmethod compile-form "d0.core/get" [[_ target-expr & more]]
  (fn [state]
    (if (empty? more)
      (let-s [ttype (infer-expr-type target-expr state)
              target' (compile-expr target-expr state)]
             (if (= (:kind ttype) :mutable)
               (let [ref-tag (ct/d0-type->ref-tag ttype state)
                     target'' (hint-if-needed target' ref-tag state)]
                 (ok (list 'clojure.lang.RT/aget target'' 0)))
               {:err ["1-arg get expects a mutable type, got:" ttype]}))
      (let [key-expr (first more)]
        (let-s [k (ct/eval-const key-expr state)]
               (if-let [vt (when (integer? k) (resolve-virtual-tuple target-expr state))]
                 (if (< -1 k (count (:forms vt)))
                   (ok (nth (:forms vt) k))
                   {:err ["Tuple index out of bounds:" k]})
                 (let-s [target' (compile-expr target-expr state)]
                        (let [ttype-res (infer-expr-type target-expr state)
                              ttype (:ok ttype-res)
                              ref-tag (when ttype
                                        (ct/d0-type->ref-tag ttype state))
                              target'' (hint-if-needed target' ref-tag state)
                              field-t (when ttype
                                        (cond
                                          (and (= (:kind ttype) :struct) (string? k))
                                          (some #(when (= (:name %) k) (:type %)) (:fields ttype))
                                          (and (= (:kind ttype) :tuple) (integer? k) (< -1 k (count (:elements ttype))))
                                          (nth (:elements ttype) k)))
                              attach-get-meta (fn [form]
                                                (-> form
                                                    (ct/with-d0-type field-t state)
                                                    (cond-> (and ct/*emit-d0-types* ttype)
                                                      (vary-meta assoc :d0/target-type (ct/d0-type->meta-type ttype state)))))]
                          (cond
                            (string? k) (ok (attach-get-meta (list (field-access-sym k) target'')))
                            (integer? k) (ok (attach-get-meta (list (symbol (str ".f" k)) target'')))
                            :else {:err ["get key must be a string field name or integer index, got:" k]})))))))))

(defmethod compile-form "d0.core/new" [[_ type-expr & args]]
  (fn [state]
    (let-s [t (ct/eval-type type-expr state)]
           (case (:kind t)
             :tuple
             (let-s [{:keys [let-bindings args]} (compile-spliced-args args :tuple (:elements t) state)]
                    (if (= (count args) (count (:elements t)))
                      (let [{:keys [name]} (ct/intern-record! t state)]
                        (ok (wrap-let let-bindings (ct/with-d0-type (apply list 'new name args) t state))))
                      {:err ["Tuple constructor expected" (count (:elements t))
                             "arguments, got" (count args)]}))

             :struct
             (let-s [{:keys [let-bindings args]} (compile-spliced-args args :struct (mapv :type (:fields t)) state)]
                    (if (= (count args) (count (:fields t)))
                      (let [{:keys [name]} (ct/intern-record! t state)]
                        (ok (wrap-let let-bindings (ct/with-d0-type (apply list 'new name args) t state))))
                      {:err ["Struct constructor expected" (count (:fields t))
                             "arguments, got" (count args)]}))

             :java
             (let-s [{:keys [let-bindings args]} (compile-spliced-args args :tuple state)]
                    (ok (wrap-let let-bindings
                                  (apply list 'new (symbol (:class t)) args))))

             :mutable
             (let-s [{:keys [let-bindings args]} (compile-spliced-args args :tuple [(:inner t)] state)]
                    (if (= (count args) 1)
                      (let [{:keys [tag ctor cast]} (ct/mutable-array-info (:inner t))
                            init' (first args)]
                        (if (= tag 'objects)
                          (let [[tmp _] (alloc-temp-name! "cell" state)
                                tmp-binding (ct/with-tag tmp 'objects)]
                            (ok (wrap-let let-bindings
                                          `(let [~tmp-binding (clojure.lang.RT/object_array 1)]
                                             (do
                                               (clojure.lang.RT/aset ~tmp 0 ~init')
                                               ~tmp)))))
                          (ok (wrap-let let-bindings
                                        (list ctor 1 (coerce-mutable-val init' cast))))))
                      {:err ["Mutable constructor expected 1 argument, got" (count args)]}))

             {:err ["Cannot instantiate type with new:" t]}))))

(defn- alloc-temp-names!
  "Allocate `n` unique compiler-synthesized local symbols with `prefix`."
  [prefix n state]
  (loop [i 0
         st state
         acc []]
    (if (= i n)
      [acc (:used-names st)]
      (let [[sym used'] (alloc-temp-name! prefix st)]
        (recur (inc i) (assoc st :used-names used') (conj acc sym))))))

(defmethod compile-form "d0.core/fn" [[_fn params body :as form]]
  (fn [state]
    (let [expected (:expected-type state)]
      (if (not= (:kind expected) :fn)
        {:err ["Cannot determine Fn type for lambda expression" form
               "from context; expected:" expected]}
        (let [[fixed-params rest-param] (split-amp-args params)
              expected-params (vec (:params expected))
              n-fixed (count fixed-params)
              n-expected (count expected-params)]
          (cond
            (and (nil? rest-param) (not= n-fixed n-expected))
            {:err ["Lambda expects" n-expected "parameter(s) for" expected
                   "but got" n-fixed ":" params]}

            (and (some? rest-param) (> n-fixed n-expected))
            {:err ["Variadic lambda has" n-fixed "fixed parameter(s) but" expected
                   "only has" n-expected "parameter(s)"]}

            :else
            (let [{:keys [name param-tags]} (ct/intern-fn-interface! expected state)
                  [this-sym used0] (alloc-temp-name! "this" state)
                  [fixed-clj fixed-bindings used1] (bind-params fixed-params used0)
                  rest-types (subvec expected-params n-fixed)
                  [rest-clj used2] (alloc-temp-names! "arg" (count rest-types) (assoc state :used-names used1))
                  all-clj (into fixed-clj rest-clj)
                  ;; Only mark params as already-hinted when definterface itself carries
                  ;; their concrete reference type tag (not Object for local records/fns).
                  param-hinted-locals (into {}
                                            (keep (fn [[p' iface-tag]]
                                                    (when (and iface-tag (not (contains? ct/primitive-tags iface-tag)))
                                                      [p' iface-tag]))
                                                  (map vector all-clj param-tags)))
                  rest-tuple-type (when rest-param
                                    {:kind :tuple :elements rest-types})
                  rest-bindings (if rest-param
                                  {rest-param (fn [use-state]
                                                (let [{rec-name :name} (ct/intern-record! rest-tuple-type use-state)]
                                                  (ok (apply list 'new rec-name rest-clj))))}
                                  {})
                  rest-btypes (if rest-param {rest-param rest-tuple-type} {})
                  base-vtuples (apply dissoc (:virtual-tuples state)
                                      (concat fixed-params (when rest-param [rest-param])))
                  vtuples (if rest-param
                            (assoc base-vtuples rest-param {:elements rest-types :forms rest-clj})
                            base-vtuples)
                  body-state (assoc state
                                    :bindings (merge (:bindings state) fixed-bindings rest-bindings)
                                    :binding-types (merge (:binding-types state)
                                                          (zipmap fixed-params (subvec expected-params 0 n-fixed))
                                                          rest-btypes)
                                    :virtual-tuples vtuples
                                    :hinted-locals (merge (:hinted-locals state)
                                                          param-hinted-locals)
                                    :local-d0-types (merge (:local-d0-types state)
                                                           (zipmap all-clj expected-params))
                                    :used-names used2
                                    :expected-type (:ret expected))]
              (let-s [body' (compile-expr body body-state)]
                     (ok (list 'clojure.core/reify name
                               (list 'call (into [this-sym] all-clj) body')))))))))))

(defn- coerce-apply-arg
  "Ensure an argument passed to `(.call ^fn-xxxx f ...)` matches the
  interface's JVM parameter type without reflection."
  [arg-form iface-tag state]
  (cond
    (= iface-tag 'boolean) (coerce-mutable-val arg-form 'clojure.lang.RT/booleanCast)
    (and (some? iface-tag) (not (contains? ct/primitive-tags iface-tag)))
    (hint-if-needed arg-form iface-tag state)
    :else arg-form))

(defmethod compile-form "d0.core/apply" [[_apply fn-expr & arg-exprs]]
  (fn [state]
    (let [fstate (assoc state :expected-type nil)]
      (let-s [f-type (infer-expr-type fn-expr fstate)]
             (if (not= (:kind f-type) :fn)
               {:err ["apply expects a Fn expression, got:" f-type]}
               (let [{:keys [name param-tags]} (ct/intern-fn-interface! f-type state)
                     expected-params (:params f-type)]
                 (let-s [fn' (compile-expr fn-expr fstate)
                         {:keys [let-bindings args]} (compile-spliced-args arg-exprs :tuple expected-params state)]
                        (if (not= (count args) (count expected-params))
                          {:err ["apply expected" (count expected-params)
                                 "argument(s) for" f-type "but got" (count args)]}
                          (let [fn'' (hint-if-needed fn' name state)
                                args' (mapv #(coerce-apply-arg %1 %2 state) args param-tags)]
                            (ok (wrap-let let-bindings (apply list '.call fn'' args'))))))))))))

(defn- hint-call-arg
  "Attach JVM type hints or sub-primitive casts to a `d0.core/call` argument so
  Java overload resolution compiles without reflection."
  [arg-form arg-type state]
  (if (nil? arg-type)
    arg-form
    (if (= (:kind arg-type) :primitive)
      (case (:name arg-type)
        d0.core/Int8    (coerce-mutable-val arg-form 'clojure.lang.RT/byteCast)
        d0.core/Int16   (coerce-mutable-val arg-form 'clojure.lang.RT/shortCast)
        d0.core/Int32   (coerce-mutable-val arg-form 'clojure.lang.RT/intCast)
        d0.core/Float32 (coerce-mutable-val arg-form 'clojure.lang.RT/floatCast)
        d0.core/Float64 (coerce-mutable-val arg-form 'clojure.lang.RT/doubleCast)
        d0.core/Bool    (coerce-mutable-val arg-form 'clojure.lang.RT/booleanCast)
        d0.core/String  (hint-if-needed arg-form 'String state)
        arg-form)
      (hint-if-needed arg-form (ct/d0-type->ref-tag arg-type state) state))))

(defmethod compile-form "d0.core/call" [[_ cls-expr method-expr & args]]
  (fn [state]
    (let-s [cls-name (ct/eval-const cls-expr state)
            method-name (ct/eval-const method-expr state)
            {:keys [let-bindings args arg-types]} (compile-spliced-args args :tuple state)]
           (let [cls-str (str cls-name)
                 method-str (str method-name)
                 args (if ct/*emit-d0-types*
                        args
                        (mapv #(hint-call-arg %1 %2 state) args arg-types))
                 va (when-not ct/*emit-d0-types*
                      (ct/varargs-call-info cls-str method-str (count args) args))
                 call-form (if va
                             (let [{:keys [fixed-count component-sym]} va
                                   fixed-args (take fixed-count args)
                                   rest-args (vec (drop fixed-count args))]
                               (apply list (symbol cls-str method-str)
                                      (concat fixed-args
                                              [`(into-array ~component-sym ~rest-args)])))
                             (apply list (symbol cls-str method-str) args))
                 intr-rt (when ct/*emit-d0-types*
                           (or (get ct/*intrinsic-return-types* [cls-str method-str])
                               (:expected-type state)))
                 call-form (ct/with-d0-type call-form intr-rt state)]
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

      (= expr 'd0.core/null)
      (ok nil)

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
                       :hinted-locals {}
                       :local-d0-types {}
                       :virtual-tuples {}
                       :used-names used-names
                       :local-impls []
                       :expected-type nil
                       :call-stack #{}
                       :shared shared}]
            (let-s [body (compile-expr expr state)]
                   (let [ret-res (infer-expr-type expr state)
                         ret-tag (when (:ok ret-res)
                                   (if (<= (count clj-params) 4)
                                     (ct/d0-type->fn-tag (:ok ret-res) state)
                                     (ct/d0-type->ref-tag (:ok ret-res) state)))
                         hinted-params (-> clj-params
                                           (ct/with-tag ret-tag)
                                           (ct/with-d0-type (:ok ret-res) state))
                         record-forms (ct/emitted-record-forms state)
                         fn-entries (:emitted-fns @shared)
                         declare-forms (mapv #(list 'clojure.core/declare (:fn-sym %)) fn-entries)
                         defn-forms (mapv :form fn-entries)]
                     (ok (vec (concat record-forms
                                      declare-forms
                                      defn-forms
                                      [`(defn ~fn-sym ~hinted-params
                                          ~body)])))))))))
