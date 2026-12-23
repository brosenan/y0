(ns d0.llvm.cli
  "Command-line compiler driver for Neutrino (`.neut` -> native machine code via D0 + LLVM IR).

  Usage:
    lein run -m d0.llvm.cli [options] <file.neut>

  Examples:
    lein run -m d0.llvm.cli -o ./hello --entry run_main hello.neut
    lein run -m d0.llvm.cli --run --sanitize tests.neut
    lein run -m d0.llvm.cli --emit-ll program.neut"
  (:require [clojure.java.io :as io]
            [clojure.pprint :as pp]
            [clojure.string :as str]
            [clojure.tools.cli :refer [parse-opts]]
            [d0.llvm.neutrino :as neut]
            [d0.llvm.toolchain :as tc]
            [y0.explanation :refer [explanation-to-str]]
            [y0.status :refer [let-s ok]])
  (:gen-class))

(def ^:private cli-options
  [["-o" "--output PATH" "Output native executable path (default: input stem without .neut)"]
   ["-I" "--import-dir DIR" "Additional directory for resolving `import` modules (repeatable)"
    :default []
    :assoc-fn (fn [m k v] (update m k conj v))]
   ["-e" "--entry ENTRY" "Entry point: `run_asserts` or `run_main`"
    :default "run_asserts"
    :validate [#(#{"run_asserts" "run_main"} %) "Must be `run_asserts` or `run_main`"]]
   ["-O" "--opt LEVEL" "Optimization level: O0, O1, O2, O3"
    :default "O2"
    :validate [#(#{"O0" "O1" "O2" "O3"} %) "Must be O0, O1, O2, or O3"]]
   ["-a" "--allocator ALLOC" "Allocator backend: slab, malloc, mimalloc"
    :default :slab
    :parse-fn keyword
    :validate [#(#{:slab :malloc :mimalloc} %) "Must be slab, malloc, or mimalloc"]]
   [nil "--sanitize" "Link with AddressSanitizer + LeakSanitizer (-fsanitize=address,leak)"]
   [nil "--emit-ll" "Print generated LLVM IR (.ll) to stdout instead of linking a binary"]
   [nil "--emit-clj" "Print D0-emitted typed Clojure subset to stdout instead of linking"]
   [nil "--keep-ll" "Write `<output>.ll` alongside the compiled executable"]
   [nil "--run" "Compile and immediately execute the binary (forwarding stdin)"]
   ["-h" "--help" "Show this help message"]])

(defn- default-output-path [input-path]
  (let [f (io/file input-path)
        nm (.getName f)
        stem (if (str/ends-with? nm ".neut")
               (subs nm 0 (- (count nm) 5))
               (str nm ".out"))]
    (.getPath (io/file (.getParentFile (.getCanonicalFile f)) stem))))

(defn- format-err [err]
  (if (vector? err)
    (try
      (explanation-to-str err)
      (catch Throwable _
        (pr-str err)))
    (pr-str err)))

(defn run-cli
  "Programmatic entry point for the Neutrino compiler CLI.
  Returns `{:exit int :out str :err str}` without calling `System/exit`."
  [args]
  (let [{:keys [options arguments errors summary]} (parse-opts args cli-options)]
    (cond
      (:help options)
      {:exit 0
       :out (str "Neutrino-to-LLVM Native Compiler (via y0 + D0)\n\n"
                 "Usage: lein run -m d0.llvm.cli [options] <file.neut>\n\n"
                 summary "\n")
       :err ""}

      (seq errors)
      {:exit 1
       :out ""
       :err (str (str/join "\n" errors) "\n\n" summary "\n")}

      (not= (count arguments) 1)
      {:exit 1
       :out ""
       :err (str "Expected exactly one `.neut` source file.\n\n" summary "\n")}

      :else
      (let [src-path (first arguments)
            src-file (io/file src-path)]
        (if-not (.exists src-file)
          {:exit 1 :out "" :err (str "Source file not found: " src-path "\n")}
          (let [{:keys [output import-dir entry opt allocator sanitize
                        emit-ll emit-clj keep-ll run]} options
                res (let-s [analyzed (neut/analyze-neutrino-file src-path {:extra-dirs import-dir})
                            compiled (neut/compile-to-ll analyzed {:entry entry})]
                           (ok compiled))]
            (if (:err res)
              {:exit 1 :out "" :err (str "Compilation error:\n" (format-err (:err res)) "\n")}
              (let [{:keys [forms ll]} (:ok res)]
                (cond
                  emit-clj
                  {:exit 0
                   :out (with-out-str (doseq [f forms] (pp/pprint f)))
                   :err ""}

                  emit-ll
                  {:exit 0 :out ll :err ""}

                  run
                  (let [tmp-dir (java.nio.file.Files/createTempDirectory
                                 "neut-cli-run-"
                                 (into-array java.nio.file.attribute.FileAttribute []))
                        bin-path (.getAbsolutePath (io/file (.toFile tmp-dir) "prog"))]
                    (try
                      (tc/compile-ll-to-binary! ll bin-path {:opt opt
                                                             :allocator allocator
                                                             :sanitize? (boolean sanitize)})
                      (tc/exec-binary bin-path)
                      (finally
                        (.delete (io/file bin-path))
                        (.delete (.toFile tmp-dir)))))

                  :else
                  (let [out-path (or output (default-output-path src-path))]
                    (tc/compile-ll-to-binary! ll out-path {:opt opt
                                                           :allocator allocator
                                                           :sanitize? (boolean sanitize)
                                                           :keep-ll? (boolean keep-ll)})
                    {:exit 0 :out "" :err ""}))))))))))

(defn -main [& args]
  (let [{:keys [exit out err]} (run-cli args)]
    (when (seq out) (print out) (flush))
    (when (seq err) (binding [*out* *err*] (print err) (flush)))
    (System/exit exit)))
