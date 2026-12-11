(ns c0.rt.io
  (:refer-clojure :exclude [println]))

(defn println [^String s]
  (clojure.core/println s)
  nil)
