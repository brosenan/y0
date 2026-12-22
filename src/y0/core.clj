(ns y0.core)

(defmacro def-symbols [& symbols]
  `(do
     ~@(for [sym symbols]
         `(def ~sym (quote ~sym)))
     (def y0-symbols ~(vec symbols))))

(def-symbols
  all
  fact
  on-conflict
  assert
  assert!
  with-meta
  exist
  given
  frame
  export
  import
  trace
  &
  <-
  =>
  !
  ?
  ?prev
  !?
  ;; Built-ins
  =
  inspect
  replace-meta
  to-list
  to-vec
  symbolize
  length
  re-match
  symbol-name)

(def y0-root-refer-map
  (->> (for [sym y0-symbols]
         [(name sym) "y0.core"])
       (into {})))