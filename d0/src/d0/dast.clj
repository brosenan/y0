(ns d0.dast
  (:require [clojure.string :as str]
            [d0.pattern :as pattern]
            [y0.predstore :refer [match-rule]]
            [y0.rules :refer [satisfy-goal]]
            [y0.status :refer [ok]]
            [y0.unify :refer [reify-term]]))

(defn pred-facts
  "Return a sequence of reified ground fact heads stored in `ps` for predicate
  `pred-name` (a string, e.g. \"d0.pred/trait\") with `arity`."
  [ps pred-name arity]
  (let [pd (get ps {:name pred-name :arity arity})]
    (for [[k v] pd
          :when (and (not= k {}) (fn? v))]
      (reify-term (:head (meta v))))))

(defn parse-flat-defs
  "Parse a sequence of `deftype`, `defmethod`, and `defconst` forms into
  `{:methods {...} :types {...} :consts {...}}`."
  [defs]
  (reduce
   (fn [acc form]
     (if (seq? form)
       (case (str (first form))
         "d0.core/defmethod"
         (let [[_ mname params expr] form]
           (assoc-in acc [:methods mname] {:name mname :params params :expr expr}))

         "d0.core/deftype"
         (let [[_ tname texpr] form]
           (assoc-in acc [:types tname] texpr))

         "d0.core/defconst"
         (let [[_ cname cexpr] form]
           (assoc-in acc [:consts cname] cexpr))

         acc)
       acc))
   {:methods {} :types {} :consts {}}
   defs))

(defn parse-impl-defs
  "Parse the body `defs` of an `impl` block (including any `match-def` clauses
  and `:no-default-defs`) into a structured map."
  [defs]
  (loop [ds defs
         match-defs []
         default-forms []
         no-defaults? false]
    (if (empty? ds)
      {:match-defs match-defs
       :no-default-defs? no-defaults?
       :defaults (parse-flat-defs default-forms)}
      (let [[d & more] ds]
        (cond
          (= d :no-default-defs)
          (recur more match-defs default-forms true)

          (and (seq? d) (= (str (first d)) "d0.core/match-def"))
          (let [[_ vars def-pattern & sub-defs] d]
            (recur more
                   (conj match-defs {:vars vars
                                     :free-vars (set vars)
                                     :pattern def-pattern
                                     :defs (parse-flat-defs sub-defs)})
                   default-forms
                   no-defaults?))

          :else
          (recur more match-defs (conj default-forms d) no-defaults?))))))

(defn extract-registry
  "Extract all D0 traits, declarations, and global `impl` definitions from
  `d0-ps` into a structured compiler registry."
  [d0-ps]
  (let [traits (into {}
                     (for [[_ tr-name params decls] (pred-facts d0-ps "d0.pred/trait" 3)]
                       [tr-name {:name tr-name :params params :decls decls}]))
        method->decl (into {}
                           (for [[_ mname tr-name params ret] (pred-facts d0-ps "d0.pred/declmethod" 4)]
                             [mname {:name mname :trait tr-name :params params :ret ret}]))
        type->decl (into {}
                         (for [[_ tname tr-name] (pred-facts d0-ps "d0.pred/decltype" 2)]
                           [tname {:name tname :trait tr-name}]))
        const->decl (into {}
                          (for [[_ cname tr-name] (pred-facts d0-ps "d0.pred/declconst" 2)]
                            [cname {:name cname :trait tr-name}]))
        impl-list (for [[_ key vars tr-args pattern defs] (pred-facts d0-ps "d0.pred/impl" 5)]
                    {:trait (:trait key)
                     :pattern-map (:pattern key)
                     :vars vars
                     :free-vars (set vars)
                     :tr-args (vec tr-args)
                     :pattern pattern
                     :defs defs
                     :parsed-defs (parse-impl-defs defs)})
        impls (group-by :trait impl-list)]
    {:traits traits
     :method->decl method->decl
     :type->decl type->decl
     :const->decl const->decl
     :impls impls}))

(defn- find-match-in-atom
  "Look up `trait-sym` in a node's `:matches` map: exact qualified symbol first,
  then fallback to matching unqualified `(name ...)`."
  [matches-map trait-sym]
  (if (contains? matches-map trait-sym)
    (get matches-map trait-sym)
    (let [target-name (name trait-sym)]
      (some (fn [[k v]]
              (when (and (symbol? k) (= (name k) target-name))
                v))
            matches-map))))

(defn- find-src-pred-name
  "Find a predicate name (symbol or string) in `src-ps` with `arity` matching
  `trait-sym` (exact qualified name first, then unqualified suffix)."
  [src-ps trait-sym arity]
  (let [exact-sym trait-sym
        exact-str (str trait-sym)
        plain-sym (symbol (name trait-sym))
        plain-str (name trait-sym)
        suffix (str "/" plain-str)]
    (cond
      (contains? src-ps {:name exact-sym :arity arity}) exact-sym
      (contains? src-ps {:name exact-str :arity arity}) exact-str
      (contains? src-ps {:name plain-sym :arity arity}) plain-sym
      (contains? src-ps {:name plain-str :arity arity}) plain-str
      :else (some (fn [k]
                    (when (and (map? k)
                               (= (:arity k) arity)
                               (some? (:name k))
                               (let [nm (str (:name k))]
                                 (or (= nm plain-str)
                                     (str/ends-with? nm suffix))))
                      (:name k)))
                  (keys src-ps)))))

(defn- pred-name->symbol
  "Convert a predicate name string like `\"/path/to/mod.y0/pred\"` into a symbol
  splitting at the LAST `/` (matching y0's `edn_parser` qualified symbols)."
  [pred-name]
  (if (symbol? pred-name)
    pred-name
    (let [s (str pred-name)
          idx (str/last-index-of s "/")]
      (if (and idx (pos? idx))
        (symbol (subs s 0 idx) (subs s (inc idx)))
        (symbol s)))))

(defn query-dast-match
  "Query the DAST `:matches` decoration on `ast-node` (falling back to querying
  `src-ps` or returning empty args for 0-param traits) for `trait-sym` with
  `trait-arity` trait parameters. Returns `{:args [...] :def ...}` or nil."
  [ast-node trait-sym trait-arity src-ps]
  (let [ast-node (reify-term ast-node)
        matches-atom (when (instance? clojure.lang.IObj ast-node)
                       (:matches (meta ast-node)))
        from-decor (when (instance? clojure.lang.IDeref matches-atom)
                     (find-match-in-atom @matches-atom trait-sym))]
    (if (and from-decor (= (count (:args from-decor)) trait-arity))
      {:args (mapv reify-term (:args from-decor))
       :def (reify-term (:def from-decor))}
      (if (zero? trait-arity)
        {:args [] :def (when from-decor (reify-term (:def from-decor)))}
        (when src-ps
          (when-let [pred-name (find-src-pred-name src-ps trait-sym (inc trait-arity))]
            (let [vs (repeatedly trait-arity #(atom nil))
                  goal (apply list (pred-name->symbol pred-name) ast-node vs)
                  res (satisfy-goal src-ps goal nil)]
              (when (contains? res :ok)
                (let [rule-res (match-rule src-ps goal)
                      def-node (when (contains? rule-res :ok)
                                 (-> (:ok rule-res) meta :def reify-term))]
                  {:args (mapv reify-term vs)
                   :def def-node})))))))))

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
        dast-match (query-dast-match ast-node trait-sym trait-arity (:src-ps state))]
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
