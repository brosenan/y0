(ns d0.main
  (:require [clojure.java.io :as io]
            [clojure.pprint :as pprint]
            [clojure.string :as str]
            [clojure.term.colors :refer [blue green red]]
            [d0.compiler :as compiler]
            [d0.d0-spec-analyzer :refer [analyze-d0 analyze-c0
                                         process-d0-spec-file wrap-callback
                                         d0-test]]
            [y0.explanation :refer [all-unique-locations code-location
                                    explanation-to-str]]
            [y0.status :refer [let-s ok]])
  (:gen-class))

(defn render-location [location]
  (if (nil? location)
    ""
    (let [start (:start location)
          row (quot start 1000000)]
      (str (:path location) ":" row ": "))))

(defn- print-error [err]
  (let [message (explanation-to-str err)
        location (code-location err)]
    (binding [*out* *err*]
      (println (str (render-location location) (red "Error") ":") message)
      (doseq [[term loc] (all-unique-locations err)]
        (println (str (render-location loc) (blue "Note") ":") (pr-str term))))))

(defn- parse-compile-args [args]
  (loop [xs args
         pos []
         opts {:root "test"}]
    (if (empty? xs)
      (if (= (count pos) 3)
        (ok (assoc opts
                   :d0-file (nth pos 0)
                   :src-lang (nth pos 1)
                   :src-file (nth pos 2)))
        {:err ["Usage: --compile <d0-file> <src-lang> <src-file> [--root <name>] [--ns <ns-name>]"]})
      (let [[x & more] xs]
        (case x
          "--root" (if (seq more)
                     (recur (rest more) pos (assoc opts :root (first more)))
                     {:err ["--root requires a value"]})
          "--ns"   (if (seq more)
                     (recur (rest more) pos (assoc opts :ns-name (first more)))
                     {:err ["--ns requires a value"]})
          (recur more (conj pos x) opts))))))

(defn- default-ns-name [src-file]
  (let [base (.getName (io/file src-file))
        stem (str/replace base #"\.[^.]+$" "")
        clean (str/replace stem #"[^a-zA-Z0-9_\-]" "-")]
    (if (empty? clean) "compiled" clean)))

(defn compile-files
  "Compile `src-file` (in `src-lang`) using the D0 semantics in `d0-file` for
  entry point `root-name`. Returns a status `{:ok forms}` including the leading
  `(ns ...)` and `(set! *warn-on-reflection* true)` forms."
  [{:keys [d0-file src-lang src-file root ns-name]}]
  (if (not= src-lang "c0")
    {:err ["Unsupported source language:" src-lang "(currently supported: c0)"]}
    (let-s [d0-ps (analyze-d0 (slurp d0-file))
            [src-ps root-expr] (analyze-c0 (slurp src-file) root)
            compiled (compiler/compile root-expr src-ps d0-ps root)]
           (let [ns-sym (symbol (or ns-name (default-ns-name src-file)))]
             (ok (concat [`(ns ~ns-sym)
                          `(set! *warn-on-reflection* true)]
                         compiled))))))

(defn main
  "Process the given d0 spec `files` in sequence, running every translation
  example through [[d0-test]]. Reports the total number of successful examples,
  or, if any example failed, the errors (with locations) followed by a summary."
  [files]
  (let [callback (wrap-callback d0-test)
        states (mapv #(process-d0-spec-file callback %) files)
        success (reduce + 0 (map #(:success % 0) states))
        errors (mapcat :errors states)]
    (cond
      (seq errors) (do
                     (doseq [err errors]
                       (print-error err))
                     (println (count errors) (red "Failed")
                              (if (pos? success)
                                (str "but " success " succeeded")
                                ""))
                     (System/exit 1))
      (pos? success) (println success (green "Succeeded"))
      :else (println (blue "No tests ran")))))

(defn- print-form-with-meta
  "Print `form` preserving `:tag` metadata on symbols, vectors, and lists
  (unlike `clojure.pprint/pprint`, which omits metadata on vectors and lists)."
  [form]
  (letfn [(fmt [x]
            (let [tag (when (instance? clojure.lang.IObj x) (:tag (meta x)))
                  prefix (if tag (str "^" tag " ") "")
                  body (cond
                         (vector? x) (str "[" (str/join " " (map fmt x)) "]")
                         (seq? x)    (str "(" (str/join " " (map fmt x)) ")")
                         (map? x)    (str "{" (str/join ", " (map (fn [[k v]] (str (fmt k) " " (fmt v))) x)) "}")
                         (set? x)    (str "#{" (str/join " " (map fmt x)) "}")
                         :else       (pr-str x))]
              (str prefix body)))]
    (println (fmt form))))

(defn -main [& args]
  (if (= (first args) "--compile")
    (let [res (let-s [opts (parse-compile-args (rest args))]
                     (compile-files opts))]
      (if (:err res)
        (do
          (print-error (:err res))
          (System/exit 1))
        (doseq [form (:ok res)]
          (print-form-with-meta form))))
    (main args)))
