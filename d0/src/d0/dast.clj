(ns d0.dast
  (:require [clojure.string :as str]
            [y0.predstore :refer [match-rule]]
            [y0.rules :refer [satisfy-goal]]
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
  "Find a predicate name in `src-ps` with `arity` matching `trait-sym`
  (exact qualified name first, then unqualified suffix)."
  [src-ps trait-sym arity]
  (let [exact (str trait-sym)
        suffix (str "/" (name trait-sym))
        plain (name trait-sym)]
    (cond
      (contains? src-ps {:name exact :arity arity}) exact
      (contains? src-ps {:name plain :arity arity}) plain
      :else (some (fn [k]
                    (when (and (map? k)
                               (= (:arity k) arity)
                               (string? (:name k))
                               (str/ends-with? (:name k) suffix))
                      (:name k)))
                  (keys src-ps)))))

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
                  goal (apply list (symbol pred-name) ast-node vs)
                  res (satisfy-goal src-ps goal nil)]
              (when (contains? res :ok)
                (let [rule-res (match-rule src-ps goal)
                      def-node (when (contains? rule-res :ok)
                                 (-> (:ok rule-res) meta :def reify-term))]
                  {:args (mapv reify-term vs)
                   :def def-node})))))))))
