(ns d0.pattern
  (:require [y0.unify :refer [reify-term]]))

(defn- symbol-matches? [pat-sym node]
  (and (symbol? node)
       (or (= node pat-sym)
           (= (name node) (name pat-sym)))))

(defn- split-variadic
  "Split a pattern tail (seq or vec) into `[fixed-vars rest-var]`, where
  `rest-var` is nil if the pattern is not variadic."
  [tail]
  (loop [xs tail
         fixed []]
    (cond
      (empty? xs) [fixed nil]
      (= (first xs) 'd0.core/&) [fixed (second xs)]
      :else (recur (rest xs) (conj fixed (first xs))))))

(defn pattern-specificity
  "Return a comparable specificity vector for `pattern` with `free-vars` (a set
  of symbols). Higher vectors are more specific."
  [pattern free-vars]
  (cond
    (keyword? pattern) [4 0 0]
    (symbol? pattern) (if (contains? free-vars pattern)
                        [1 0 0]
                        [4 0 0])
    (and (seq? pattern) (empty? pattern)) [4 0 0]
    (and (vector? pattern) (empty? pattern)) [4 0 0]
    (or (seq? pattern) (vector? pattern))
    (let [head (first pattern)
          [fixed rest-var] (split-variadic (rest pattern))
          tier (if (contains? free-vars head) 2 3)
          exact? (if (nil? rest-var) 1 0)]
      [tier exact? (count fixed)])
    :else [0 0 0]))

(defn- inherit-matches-meta
  "Carry `:matches` decoration from a parent sequence node onto a variadic `&`
  tail slice so traits parameterized on a node (e.g. `(param-list t)` on
  `[:arg_defs & ps]`) remain available while recursing over `[p & ps]` and `[]`."
  [parent child]
  (if-let [matches (when (instance? clojure.lang.IObj parent)
                     (:matches (meta parent)))]
    (if (instance? clojure.lang.IObj child)
      (vary-meta child assoc :matches matches)
      child)
    child))

(defn- match-seq-elements
  [head tail free-vars node tail-ctor]
  (let [nhead (first node)
        ntail (rest node)
        head-bindings (cond
                        (contains? free-vars head) {head nhead}
                        (keyword? head) (when (= nhead head) {})
                        (symbol? head) (when (symbol-matches? head nhead) {})
                        :else nil)]
    (when head-bindings
      (let [[fixed rest-var] (split-variadic tail)
            nfixed (count fixed)
            ntail-count (count ntail)]
        (cond
          (some? rest-var)
          (when (>= ntail-count nfixed)
            (let [fixed-bindings (zipmap fixed (take nfixed ntail))
                  rest-val (inherit-matches-meta node (tail-ctor (drop nfixed ntail)))]
              {:bindings (assoc (merge head-bindings fixed-bindings) rest-var rest-val)}))

          (= ntail-count nfixed)
          {:bindings (merge head-bindings (zipmap fixed ntail))}

          :else nil)))))

(defn match-pattern
  "Match `pattern` (with `free-vars` set) against `node`. Returns
  `{:bindings {sym ast-node ...}}` on success, or nil on mismatch."
  [pattern free-vars node]
  (let [node (reify-term node)]
    (cond
      (keyword? pattern)
      (when (= node pattern) {:bindings {}})

      (symbol? pattern)
      (if (contains? free-vars pattern)
        {:bindings {pattern node}}
        (when (symbol-matches? pattern node) {:bindings {}}))

      (and (seq? pattern) (empty? pattern))
      (when (and (seq? node) (empty? node)) {:bindings {}})

      (and (vector? pattern) (empty? pattern))
      (when (and (vector? node) (empty? node)) {:bindings {}})

      (seq? pattern)
      (when (and (seq? node) (seq node))
        (match-seq-elements (first pattern) (rest pattern) free-vars node
                            #(apply list %)))

      (vector? pattern)
      (when (and (vector? node) (seq node))
        (match-seq-elements (first pattern) (rest pattern) free-vars node vec))

      :else nil)))

(defn match-concrete
  "Match a concrete target AST node (from a `with` pattern) against `node`."
  [target-node node]
  (when (= (reify-term target-node) (reify-term node))
    {:bindings {}}))

(defn match-impl
  "Match an impl entry against `node`. Supports both concrete-node impls
  (with `:concrete-node`) and pattern impls (`:pattern` + `:free-vars`).
  Returns `{:impl impl :bindings {...} :specificity [...]}` or nil."
  [impl node]
  (if (contains? impl :concrete-node)
    (when-let [m (match-concrete (:concrete-node impl) node)]
      (assoc m :impl impl :specificity [5 0 0]))
    (when-let [m (match-pattern (:pattern impl) (:free-vars impl) node)]
      (assoc m :impl impl
             :specificity (pattern-specificity (:pattern impl) (:free-vars impl))))))

(defn select-best-impl
  "Given a sequence of candidate impls and `node`, return the most specific
  match `{:impl ... :bindings ... :specificity ...}`, or nil if none match."
  [impls node]
  (let [matches (keep #(match-impl % node) impls)]
    (when (seq matches)
      (reduce (fn [best cand]
                (if (pos? (compare (:specificity cand) (:specificity best)))
                  cand
                  best))
              matches))))
