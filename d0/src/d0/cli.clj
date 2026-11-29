(ns d0.cli
  "CLI entry point for `d0-compile.jar`.

  Usage:
    java -jar d0-compile.jar --language-dir /path/to/lang-dir source-files... -o target.jar"
  (:require [clojure.string :as str]
            [clojure.term.colors :refer [blue red]]
            [clojure.tools.cli :refer [parse-opts]]
            [d0.jar-builder :as jar-builder]
            [y0.explanation :refer [all-unique-locations code-location
                                    explanation-to-str]])
  (:gen-class))

(def cli-options
  [["-L" "--language-dir DIR" "Directory (or .zip archive) containing lang-conf.edn, .y0, and .d0 definitions"]
   ["-o" "--output JAR" "Output executable .jar file path"]
   ["-l" "--language LANG" "Language name in lang-conf.edn (auto-detected if omitted)"]
   ["-r" "--root NAME" "Root expression / entry function name"
    :default "main"]
   ["-n" "--ns NS" "Generated Clojure namespace / Main-Class name (default: derived from -o)"]
   [nil "--emit-clj PATH" "Optional path to also write the generated Clojure source"]
   ["-h" "--help" "Show this help message"]])

(defn- render-location [location]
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

(defn- usage [options-summary]
  (str/join
   \newline
   ["Compile source files using a D0 language definition into an executable JAR."
    ""
    "Usage: java -jar d0-compile.jar --language-dir <dir> <source-files...> -o <target.jar>"
    ""
    "Options:"
    options-summary]))

(defn run-cli
  "Execute CLI parsing and compilation without calling `System/exit`. Returns
  `{:exit-code 0 :result ...}` or `{:exit-code 1 :error ...}`."
  [args]
  (let [{:keys [options arguments errors summary]} (parse-opts args cli-options)]
    (cond
      (:help options)
      {:exit-code 0 :message (usage summary)}

      (seq errors)
      {:exit-code 1 :errors errors}

      (str/blank? (:language-dir options))
      {:exit-code 1 :errors ["Missing required option: --language-dir DIR"]}

      (str/blank? (:output options))
      {:exit-code 1 :errors ["Missing required option: -o / --output JAR"]}

      (empty? arguments)
      {:exit-code 1 :errors ["At least one source file must be provided"]}

      :else
      (let [res (jar-builder/compile-to-jar!
                 {:language-dir (:language-dir options)
                  :source-files arguments
                  :output (:output options)
                  :language (:language options)
                  :root (:root options)
                  :ns (:ns options)
                  :emit-clj (:emit-clj options)})]
        (if (:err res)
          {:exit-code 1 :err (:err res)}
          {:exit-code 0 :result (:ok res)})))))

(defn -main [& args]
  (let [{:keys [exit-code message errors err]} (run-cli args)]
    (when message
      (println message))
    (when (seq errors)
      (binding [*out* *err*]
        (doseq [e errors]
          (println (str (red "Error") ":") e))))
    (when err
      (print-error err))
    (when (not= exit-code 0)
      (System/exit exit-code))))
