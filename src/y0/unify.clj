(ns y0.unify
  (:require [y0.core :refer [&]]
            [clojure.walk :as walk]))

(declare unify reify-term)

(defn- tail? [a]
  (and (= (count a) 2)
         (= (first a) 'y0.core/&)))

(defn- unify-all [a b constructor]
  (cond
    (tail? a) (unify (second a) (constructor b))
    (tail? b) (unify (second b) (constructor a))
    (empty? a) (empty? b)
    :else (let [[a & as] a
                [b & bs] b]
            (and (unify a b)
                 (recur as bs constructor)))))

(defn- resolve-var [a]
  (cond
    (not (instance? clojure.lang.Atom a)) a
    (nil? @a) a
    :else (recur @a)))

(defn- occurs? [v term]
  (let [term (resolve-var term)]
    (cond
      (identical? v term) true
      (instance? clojure.lang.Atom term) false
      (vector? term) (boolean (some #(occurs? v %) term))
      (seq? term) (boolean (some #(occurs? v %) term))
      (map? term) (boolean (some (fn [[k val]] (or (occurs? v k) (occurs? v val))) term))
      (set? term) (boolean (some #(occurs? v %) term))
      :else false)))

(defn unify [a b]
  (let [a (resolve-var a)
        b (resolve-var b)]
    (cond
      (identical? a b) true
      (instance? clojure.lang.Atom a) (let [b' (reify-term b)]
                                        (if (occurs? a b')
                                          false
                                          (do (reset! a b')
                                              true)))
      (instance? clojure.lang.Atom b) (let [a' (reify-term a)]
                                        (if (occurs? b a')
                                          false
                                          (do (reset! b a')
                                              true)))
      (seq? a) (and (seq? b)
                    (unify-all a b sequence))

      (vector? a) (and (vector? b)
                       (unify-all a b vec))
      (map? a) (and (map? b)
                    (= (count a) (count b))
                    (every? (fn [[k v]]
                              (and (contains? b k)
                                   (unify v (get b k)))) a))
      :else (= a b))))

(defn- valid-tail? [tail]
  (cond
    (sequential? tail) true
    (instance? clojure.lang.Atom tail) (recur @tail)
    :else false))

(defn- free-var? [tail]
  (and (instance? clojure.lang.Atom tail)
       (nil? @tail)))

(defn- reify-terms [ts]
  (cond (empty? ts) ts
        (tail? ts) (let [tail (second ts)]
                     (if (valid-tail? tail)
                       (reify-term tail)
                       ts))
        :else (let [[e & es] ts]
                (cons (reify-term e)
                      (reify-terms es)))))

(defn reify-term [t]
  (cond
    (instance? clojure.lang.Atom t) (let [r (resolve-var t)]
                                      (if (instance? clojure.lang.Atom r)
                                        r
                                        (reify-term r)))
    (vector? t) (with-meta (vec (reify-terms t)) (meta t))
    (seq? t) (if (empty? t)
               t
               (with-meta (seq (reify-terms t)) (meta t)))
    (map? t) (with-meta (->> (for [[k v] t]
                               [(reify-term k) (reify-term v)])
                             (into {})) (meta t))
    (set? t) (with-meta (->> (for [x t]
                               (reify-term x))
                             set) (meta t))
    :else t))