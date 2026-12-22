(ns y0.predstore
  (:require [y0.core :refer [&]]
            [y0.status :refer [let-s ok ->s]]
            [y0.term-utils :refer [ground?]]
            [y0.unify :refer [reify-term]]
            [clojure.string :refer [ends-with?]]
            [clojure.set :refer [union]]))

(defn pred-key [[name-sym & args]]
  (let [name-sym (cond
                   (instance? clojure.lang.Atom name-sym) @name-sym
                   :else name-sym)]
    {:name (str name-sym)
     :arity (count args)}))

(defn- free-var? [v]
  (and (instance? clojure.lang.Atom v)
       (nil? @v)))

(defn- has-tail? [l]
  (cond
    (< (count l) 2) false
    (> (count l) 2) (recur (rest l))
    (= (first l) 'y0.core/&) (free-var? (second l))
    :else false))

(declare arg-key)

(defn- sequential-key [arg attr]
  (let [seq-key (if (has-tail? arg)
                  {attr :any}
                  {attr (count arg)})]
    (if (or (nil? (first arg))
            (sequential? (first arg)))
      seq-key
      (merge seq-key (arg-key (first arg))))))

(defn arg-key [arg]
  (cond
    (symbol? arg) {:symbol (str arg)}
    (keyword? arg) {:keyword (str arg)}
    (free-var? arg) {}
    (instance? clojure.lang.Atom arg) (recur @arg)
    (seq? arg) (sequential-key arg :list)
    (vector? arg) (sequential-key arg :vec)
    (map? arg) {:value (reify-term arg)}
    :else {:value arg}))

(defn generalize-arg [key]
  (let [keys []
        keys (if (and (= (:list key) :any) (= (count key) 1)) (conj keys (dissoc key :list)) keys)
        keys (if (and (= (:vec key) :any) (= (count key) 1)) (conj keys (dissoc key :vec)) keys)
        keys (if (contains? key :symbol) (conj keys (dissoc key :symbol)) keys)
        keys (if (contains? key :keyword) (conj keys (dissoc key :keyword)) keys)
        keys (if (contains? key :value) (conj keys (dissoc key :value)) keys)
        keys (if (int? (:list key)) (conj keys (assoc key :list :any)) keys)
        keys (if (int? (:vec key)) (conj keys (assoc key :vec :any)) keys)]
    keys))

(defn conflict-arg-key [arg]
  (cond
    (instance? clojure.lang.Atom arg) (if (nil? @arg) {} (recur @arg))
    (map? arg) (if (ground? arg)
                 {:value (reify-term arg)}
                 {:map :any})
    :else (arg-key arg)))

(defn- conflict-generalize-arg [key]
  (let [keys []
        keys (if (and (= (:list key) :any) (= (count key) 1)) (conj keys (dissoc key :list)) keys)
        keys (if (and (= (:vec key) :any) (= (count key) 1)) (conj keys (dissoc key :vec)) keys)
        keys (if (contains? key :symbol) (conj keys (dissoc key :symbol)) keys)
        keys (if (contains? key :keyword) (conj keys (dissoc key :keyword)) keys)
        keys (if (contains? key :value)
               (conj keys (if (map? (:value key))
                            (-> key (dissoc :value) (assoc :map :any))
                            (dissoc key :value)))
               keys)
        keys (if (contains? key :map) (conj keys (dissoc key :map)) keys)
        keys (if (int? (:list key)) (conj keys (assoc key :list :any)) keys)
        keys (if (int? (:vec key)) (conj keys (assoc key :vec :any)) keys)]
    keys))

(defn- conflict-arg-keys-generalizations [keys used]
  (if (empty? keys)
    keys
    (lazy-seq (concat keys (conflict-arg-keys-generalizations (->> keys
                                                                   (mapcat conflict-generalize-arg))
                                                              (union used keys))))))

(defn conflict-arg-key-generalizations [key]
  (distinct (conflict-arg-keys-generalizations [key] #{})))

(defn- arg-keys-generalizations [keys used]
  (if (empty? keys)
    keys
    (lazy-seq (concat keys (arg-keys-generalizations (->> keys
                                                          (mapcat generalize-arg)) (union used keys))))))

(defn arg-key-generalizations [key]
  (distinct (arg-keys-generalizations [key] #{})))

(defn new-frame [ps]
  {:parent ps})

(defn lookup-pd [ps k]
  (loop [ps ps]
    (cond
      (nil? ps) nil
      (contains? ps k) (get ps k)
      :else (recur (:parent ps)))))

(defn- pd-has-key? [pd key]
  (loop [pd pd]
    (cond
      (nil? pd) false
      (contains? pd key) true
      :else (recur (:parent pd)))))

(defn pd-check-base
  ([pd head keys]
   (pd-check-base pd head keys (-> head first str (ends-with? "?"))))
  ([pd head keys allow-partial?]
   (loop [pd pd
          keys keys
          found-in-parent? false]
     (if (empty? keys)
       (if (or allow-partial? found-in-parent?)
         {:ok pd}
         {:err ["A specific rule for" head
                "is defined without first defining a base rule for the predicate with a free variable as its first argument"]})
       (let [[key & keys] keys]
         (if (contains? pd key)
           {:ok pd}
           (recur (assoc pd key {:overriden-by head})
                  keys
                  (or found-in-parent?
                      (pd-has-key? (:parent pd) key)))))))))

(defn- pd-check-generalizations [pd head keys allow-partial?]
  (if (empty? keys)
    {:ok pd}
    (pd-check-base pd head keys allow-partial?)))

(defn- check-exclusion-marker [pd marker arg]
  (if (contains? pd marker)
    (let [other (get pd marker)]
      {:err ["A rule with the pattern" arg
             "cannot coexist with a rule with the pattern" other
             "within the same predicate due to ambiguous generalizations"]})
    (ok pd)))

(defn- pd-update-tags [pd arg]
  (cond (seq? arg) (cond
                     (free-var? (first arg)) (->s
                                              (ok pd)
                                              (check-exclusion-marker :variadic-form-list arg)
                                              (ok assoc :fixed-size-list arg))
                     (has-tail? arg) (ok pd assoc :variadic-form-list arg)
                     :else (ok pd))
        (vector? arg) (cond
                        (free-var? (first arg)) (ok pd assoc :fixed-size-vec arg)
                        (has-tail? arg) (ok pd assoc :variadic-form-vec arg)
                        :else (ok pd))
        :else (ok pd)))

(defn pd-store-rule
  ([pd head body]
   (pd-store-rule pd head body (-> head first str (ends-with? "?"))))
  ([pd head body allow-partial?]
   (let-s [arg (ok head second)
           [key & keys] (ok (arg-key arg) arg-key-generalizations)
           pd (pd-check-generalizations pd head keys allow-partial?)]
          (if (contains? pd key)
            (let [existing (get pd key)]
              (cond
                (map? existing) {:err ["Rule" head "must be defined before rule"
                                       (:overriden-by existing) "because it is more generic"]}
                (fn? existing) (with-meta
                                 {:err ["The rule for" head
                                        "conflicts with a previous rule defining"
                                        (-> existing meta :head)]}
                                 {:conflict? true
                                  :conflict {:existing existing :new body}})))
            (->s
             (ok pd)
             (pd-update-tags arg)
             (ok assoc key (vary-meta body #(assoc % :head head))))))))

(defn pd-match [pd goal]
  (let [all-keys (-> goal second arg-key arg-key-generalizations)]
    (loop [pd pd]
      (when (some? pd)
        (or (loop [keys all-keys]
              (let [[key & keys] keys]
                (cond (nil? key) nil
                      (and (contains? pd key)
                           (fn? (get pd key))) (get pd key)
                      :else (recur keys))))
            (recur (:parent pd)))))))

(defn- format-pred-err [err {:keys [name arity]} label]
  (let [last-slash (.lastIndexOf name "/")
        ns (if (> last-slash 0)
             (.substring name 0 last-slash)
             nil)
        n (if (> last-slash 0)
            (.substring name (inc last-slash))
            name)]
    (concat err [label (symbol ns n) "with arity" arity])))

(defn- pd-store-conflict-rule [pd head body]
  (let-s [arg (ok head second)
          [key & keys] (ok (conflict-arg-key arg) conflict-arg-key-generalizations)
          pd (pd-check-generalizations pd head keys true)]
         (if (contains? pd key)
           (let [existing (get pd key)]
             (cond
               (map? existing) {:err ["Rule" head "must be defined before rule"
                                      (:overriden-by existing) "because it is more generic"]}
               (fn? existing) {:err ["The rule for" head
                                     "conflicts with a previous rule defining"
                                     (-> existing meta :head)]}))
           (->s
            (ok pd)
            (pd-update-tags arg)
            (ok assoc key (vary-meta body #(assoc % :head head)))))))

(defn- get-or-derive-pd [ps k]
  (if (contains? ps k)
    (get ps k)
    (when-let [parent-pd (lookup-pd (:parent ps) k)]
      {:parent parent-pd})))

(defn store-conflict-rule [ps head handler]
  (let [pk (pred-key head)
        ck {:on-conflict pk}
        cpd (get-or-derive-pd ps ck)
        status (pd-store-conflict-rule cpd head handler)]
    (if (contains? status :ok)
      {:ok (assoc ps ck (:ok status))}
      {:err (format-pred-err (:err status) pk "in on-conflict for predicate")})))

(defn match-conflict-rules [ps head]
  (when-let [cpd (lookup-pd ps {:on-conflict (pred-key head)})]
    (let [keys (-> head second conflict-arg-key conflict-arg-key-generalizations)]
      (loop [cpd cpd
             acc []]
        (if (nil? cpd)
          (seq acc)
          (let [matches (keep #(let [v (get cpd %)]
                                 (when (fn? v) v))
                              keys)]
            (recur (:parent cpd) (into acc matches))))))))

(defn store-rule [ps head body]
  (let [pk (pred-key head)
        pd (get-or-derive-pd ps pk)
        {:keys [ok err] :as status} (pd-store-rule pd head body)]
    (if (contains? status :ok)
      {:ok (assoc ps pk ok)}
      (if-let [{:keys [existing new]} (:conflict (meta status))]
        (if-let [custom-err (some #(% head existing new)
                                  (match-conflict-rules ps head))]
          (with-meta {:err custom-err} {:conflict? true})
          (with-meta {:err (format-pred-err err pk "in predicate")}
            {:conflict? true}))
        {:err (format-pred-err err pk "in predicate")}))))

(defn match-rule [ps goal]
  (let [pd (lookup-pd ps (pred-key goal))]
    (if (nil? pd)
      {:err ["Undefined predicate" (first goal)
             "with arity" (-> goal count dec)]}
      (ok (pd-match pd goal)))))

(defn store-translation-rule [ps head body]
  (let [key {:translations (arg-key head)}
        body (vary-meta body assoc :head head)]
    {:ok (merge-with union ps {key #{body}})}))

(defn store-statement [ps statement]
  (let [key {:statements (arg-key statement)}]
    {:ok (merge-with union ps {key #{statement}})}))

(defn get-rules-to-match [ps statement]
  (let [keys (-> statement arg-key arg-key-generalizations)]
    (loop [ps ps
           acc #{}]
      (if (nil? ps)
        acc
        (let [here (->> keys
                        (map #(get ps {:translations %} #{}))
                        (apply union))]
          (recur (:parent ps) (union acc here)))))))

(defn get-statements-to-match [ps head]
  (let [key {:statements (arg-key head)}]
    (loop [ps ps
           acc #{}]
      (if (nil? ps)
        acc
        (recur (:parent ps) (union acc (get ps key #{})))))))

(defn store-export [ps module keys value]
  (->> (for [key keys]
         [{:export-from module
           :key key} #{value}])
       (into {})
       (merge-with union ps)))

(defn get-exports [ps module key]
  (let [k {:export-from module :key key}]
    (loop [ps ps
           acc nil]
      (if (nil? ps)
        acc
        (let [here (get ps k)]
          (recur (:parent ps)
                 (cond
                   (nil? here) acc
                   (nil? acc) here
                   :else (union acc here))))))))