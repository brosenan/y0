(ns d0.loader
  "Generic loader for D0 language directories (or .zip archives) and multi-file
  source programs.

  A language directory contains:
  - `lang-conf.edn` — language configuration (y0 parser/resolver/y0-modules,
    plus optional `:d0-modules`, `:d0-entry`, `:stdlib-dirs`, `:runtime-jars`,
    `:runtime-classes`, and `:runtime-clj` keys)
  - `<mod>.y0` — static semantics definitions listed in `:y0-modules`
  - `<mod>.d0` — dynamic semantics definitions listed in `:d0-modules`
    (defaults to `[lang]`)"
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [edamame.core :refer [parse-string-all]]
            [y0.builtins :refer [add-builtins]]
            [y0.config :refer [*y0-path* cwd language-map-from-config]]
            [y0.polyglot-loader :refer [decorate-tree eval-mstore load-with-deps]]
            [y0.resolvers :refer [prefix-list-resolver qname-to-rel-path-resolver]]
            [y0.rules :refer [*skip-recoverable-assertions* apply-statements]]
            [y0.status :refer [let-s ok]])
  (:import [java.io File PushbackReader]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.util.zip ZipInputStream]))

(defn- read-edn-str [s]
  (first (parse-string-all s)))

(defn- read-builtin-d0-resource
  "Read a bundled D0 file (`lang-conf.edn` or `d0.y0`) from classpath resources
  first (for uberjar execution), falling back to relative paths on disk during
  development."
  [res-path disk-paths]
  (if-let [url (io/resource res-path)]
    {:url (str url) :text (slurp url)}
    (if-let [f (first (filter #(.exists (io/file %)) disk-paths))]
      (let [af (.getAbsolutePath (io/file f))]
        {:url af :text (slurp af)})
      (throw (ex-info (str "Could not locate built-in D0 resource: " res-path)
                      {:res-path res-path :disk-paths disk-paths})))))

(defn- evaluate-all-statements [ps statements _is-main]
  (binding [*skip-recoverable-assertions* false]
    (apply-statements statements ps {})))

(def ^:private builtin-d0-lang-map
  "Lazily constructed y0 language map for the `d0` language itself, loaded from
  bundled classpath resources so it works from any working directory inside an
  uberjar."
  (delay
   (let [{conf-text :text} (read-builtin-d0-resource
                            "d0/lang-conf.edn"
                            ["lang-conf.edn" "d0/lang-conf.edn"])
         {y0-url :url y0-text :text} (read-builtin-d0-resource
                                      "d0/d0.y0"
                                      ["d0.y0" "d0/d0.y0"])
         conf (read-edn-str conf-text)
         ;; Build y0 language map using a temporary y0-def that resolves "d0" to
         ;; the bundled d0.y0 resource/path.
         d0-y0-id y0-url
         lang-map (binding [*y0-path* [(cwd)]]
                    (let [base-map (language-map-from-config
                                    (assoc-in conf ["d0" :y0-modules] []))
                          d0-def (get base-map "d0")
                          base-parse (:parse d0-def)
                          wrapped-parse (fn [path text resolve]
                                          (let-s [[stmts deps] (base-parse path text resolve)]
                                                 (ok [stmts (vec (conj deps d0-y0-id))])))]
                      (-> base-map
                          (assoc-in ["d0" :parse] wrapped-parse)
                          (assoc-in ["y0" :resolve]
                                    (fn [mod-name]
                                      (if (= (str mod-name) "d0")
                                        (ok d0-y0-id)
                                        {:err ["Unknown built-in y0 module:" mod-name]})))
                          (assoc-in ["y0" :read]
                                    (fn [p]
                                      (if (= p d0-y0-id)
                                        y0-text
                                        (slurp p)))))))]
     lang-map)))

(defn- unzip-to-temp-dir! [^File zip-file]
  (let [tmp-dir (.toFile (Files/createTempDirectory "d0-lang-" (into-array FileAttribute [])))]
    (with-open [zis (ZipInputStream. (io/input-stream zip-file))]
      (loop []
        (when-let [entry (.getNextEntry zis)]
          (let [out-file (io/file tmp-dir (.getName entry))
                canon-dir (.getCanonicalPath tmp-dir)
                canon-out (.getCanonicalPath out-file)]
            (when-not (str/starts-with? canon-out (str canon-dir File/separator))
              (throw (ex-info "Zip entry escapes target directory" {:entry (.getName entry)})))
            (if (.isDirectory entry)
              (.mkdirs out-file)
              (do
                (.mkdirs (.getParentFile out-file))
                (io/copy zis out-file))))
          (.closeEntry zis)
          (recur))))
    tmp-dir))

(defn delete-recursively! [^File f]
  (when (and f (.exists f))
    (when (.isDirectory f)
      (doseq [child (.listFiles f)]
        (delete-recursively! child)))
    (.delete f)))

(defn with-language-dir
  "Invoke `(f dir-file)` where `dir-file` is a directory `java.io.File`. If
  `lang-dir-path` points to a `.zip` file, extracts it to a temporary directory
  and cleans it up afterward."
  [lang-dir-path f]
  (let [path-file (io/file lang-dir-path)]
    (cond
      (not (.exists path-file))
      {:err ["Language directory does not exist:" lang-dir-path]}

      (.isDirectory path-file)
      (f path-file)

      (str/ends-with? (str/lower-case (.getName path-file)) ".zip")
      (let [tmp (unzip-to-temp-dir! path-file)]
        (try
          (f tmp)
          (finally
            (delete-recursively! tmp))))

      :else
      {:err ["Language path must be a directory or .zip archive:" lang-dir-path]})))

(defn- detect-language [lang-conf requested-lang source-files]
  (cond
    (some? requested-lang)
    (if (contains? lang-conf requested-lang)
      (ok requested-lang)
      {:err ["Language" requested-lang "not found in lang-conf.edn. Available:"
             (vec (keys lang-conf))]})

    (= (count lang-conf) 1)
    (ok (first (keys lang-conf)))

    :else
    (let [first-src (first source-files)
          matches (for [[lname cfg] lang-conf
                        :let [ext (:file-ext cfg)]
                        :when (and ext first-src (str/ends-with? first-src (str "." ext)))]
                    lname)]
      (if (= (count matches) 1)
        (ok (first matches))
        {:err ["Could not uniquely determine language from lang-conf.edn. Specify --language from:"
               (vec (keys lang-conf))]}))))

(defn- resolve-d0-module-paths [^File lang-dir lang-entry lang-name]
  (let [mods (or (:d0-modules lang-entry) [lang-name])
        paths (mapv (fn [m]
                      (let [rel (if (str/ends-with? (str m) ".d0")
                                  (str m)
                                  (str (str/replace (str m) "." File/separator) ".d0"))]
                        (io/file lang-dir rel)))
                    mods)
        missing (filter #(not (.exists ^File %)) paths)]
    (if (seq missing)
      {:err ["Missing .d0 definition file(s) in language directory:"
             (mapv #(.getAbsolutePath ^File %) missing)]}
      (ok (mapv #(.getAbsolutePath ^File %) paths)))))

(defn analyze-d0-files
  "Load and analyze one or more `.d0` files using the bundled `d0` language
  definition, returning `{:ok d0-predstore}`."
  [d0-file-paths lang-dir-path]
  (let [d0-resolver (prefix-list-resolver (constantly [lang-dir-path])
                                          (qname-to-rel-path-resolver "d0"))
        lm (assoc-in @builtin-d0-lang-map ["d0" :resolve] d0-resolver)
        ms (mapv (fn [p] {:lang "d0" :path p}) d0-file-paths)]
    (let-s [mstore (load-with-deps ms lm)
            mstore (eval-mstore mstore evaluate-all-statements (add-builtins {}))]
           (ok (-> mstore (get (last d0-file-paths)) :predstore)))))

(defn- extract-entry-node
  "Extract the root AST node from `stmts` following `extract-path` (a vector of
  non-negative integer indices or `:last`, defaulting to `[:last]`)."
  [stmts extract-path]
  (let [path (if (seq extract-path) extract-path [:last])]
    (loop [cur stmts
           ks path]
      (if (empty? ks)
        (ok cur)
        (let [k (first ks)]
          (cond
            (and (= k :last) (sequential? cur) (seq cur))
            (recur (last cur) (rest ks))

            (and (integer? k) (sequential? cur) (< -1 k (count cur)))
            (recur (nth cur k) (rest ks))

            :else
            {:err ["Failed to extract entry node at step" k "in" cur]}))))))

(defn- build-entry-module
  "Parse the synthetic entry module described by `:d0-entry` in `lang-entry`,
  importing all user `source-paths` and invoking `root-name`."
  [lang lang-entry lang-def source-paths root-name]
  (let [d0-entry (:d0-entry lang-entry)]
    (if-not (map? d0-entry)
      {:err ["Language config for" lang "is missing a :d0-entry map (e.g. {:import \"import %s;\\n\" :code \"...\" :extract [...]})"]}
      (let [{:keys [import code extract]} d0-entry
            src-aliases (map-indexed (fn [i p] [(str "src_" i) p]) source-paths)
            alias-map (into {} src-aliases)
            imports-str (if import
                          (apply str (map (fn [[a _]] (format import a)) src-aliases))
                          "")
            entry-code (str imports-str
                            (if (and code (str/includes? code "%s"))
                              (format code root-name)
                              (or code "")))
            base-resolve (:resolve lang-def)
            entry-path "d0_entry"
            entry-resolve (fn [dep]
                            (let [d (str dep)]
                              (cond
                                (= d entry-path) (ok entry-path)
                                (contains? alias-map d) (ok (get alias-map d))
                                :else (base-resolve dep))))]
        (let-s [[stmts deps] ((:parse lang-def) entry-path entry-code entry-resolve)]
               (let [stmts (if (:decorate lang-def)
                             (decorate-tree stmts)
                             stmts)
                     ;; Always depend on all user source files even if :import was omitted
                     all-deps (vec (distinct (concat deps source-paths)))]
                 (let-s [root-node (extract-entry-node stmts extract)]
                        (ok {:module {:lang lang
                                      :path entry-path
                                      :statements stmts
                                      :deps all-deps}
                             :root-node root-node}))))))))

(defn- resolve-lang-path [^File lang-dir p]
  (let [f (io/file (str p))]
    (if (.isAbsolute f)
      f
      (io/file lang-dir (str p)))))

(defn- resolve-existing-dirs [^File lang-dir key-kw paths]
  (let [files (mapv #(resolve-lang-path lang-dir %) (or paths []))
        bad (filter #(not (and (.exists ^File %) (.isDirectory ^File %))) files)]
    (if (seq bad)
      {:err [(str "Missing or non-directory " key-kw " path(s):")
             (mapv #(.getAbsolutePath ^File %) bad)]}
      (ok files))))

(defn- resolve-runtime-jars [^File lang-dir paths]
  (loop [ps (or paths [])
         acc []]
    (if (empty? ps)
      (ok (vec (distinct acc)))
      (let [^File f (resolve-lang-path lang-dir (first ps))]
        (cond
          (not (.exists f))
          {:err ["Missing :runtime-jars path:" (.getAbsolutePath f)]}

          (.isDirectory f)
          (let [jars (->> (file-seq f)
                          (filter #(and (.isFile ^File %)
                                        (str/ends-with? (str/lower-case (.getName ^File %)) ".jar")))
                          (sort-by #(.getAbsolutePath ^File %)))]
            (recur (rest ps) (into acc jars)))

          (str/ends-with? (str/lower-case (.getName f)) ".jar")
          (recur (rest ps) (conj acc f))

          :else
          {:err [":runtime-jars entry must be a .jar file or directory:" (.getAbsolutePath f)]})))))

(defn- read-clj-ns-sym [^File f]
  (try
    (with-open [r (PushbackReader. (io/reader f))]
      (binding [*read-eval* false]
        (let [form (read r nil ::eof)]
          (if (and (seq? form)
                   (= (first form) 'ns)
                   (symbol? (second form)))
            (ok (second form))
            {:err ["Expected (ns <name> ...) at top of Clojure runtime file:"
                   (.getAbsolutePath f)]}))))
    (catch Throwable e
      {:err ["Failed to read namespace declaration from Clojure runtime file:"
             (.getAbsolutePath f) (.getMessage e)]})))

(defn- discover-clj-namespaces [clj-dirs]
  (let [clj-files (->> clj-dirs
                       (mapcat (fn [^File d]
                                 (->> (file-seq d)
                                      (filter #(and (.isFile ^File %)
                                                    (str/ends-with? (.getName ^File %) ".clj")))
                                      (sort-by #(.getAbsolutePath ^File %))))))]
    (loop [fs clj-files
           acc []]
      (if (empty? fs)
        (ok (vec (distinct acc)))
        (let-s [ns-sym (read-clj-ns-sym (first fs))]
               (recur (rest fs) (conj acc ns-sym)))))))

(defn- resolve-runtime-config [^File lang-dir lang-entry]
  (let-s [jars (resolve-runtime-jars lang-dir (:runtime-jars lang-entry))
          classes (resolve-existing-dirs lang-dir :runtime-classes (:runtime-classes lang-entry))
          clj-dirs (resolve-existing-dirs lang-dir :runtime-clj (:runtime-clj lang-entry))
          clj-namespaces (discover-clj-namespaces clj-dirs)
          stdlib-dirs (resolve-existing-dirs lang-dir :stdlib-dirs (:stdlib-dirs lang-entry))]
         (ok {:jars jars
              :classes classes
              :clj-dirs clj-dirs
              :clj-namespaces clj-namespaces
              :stdlib-dirs stdlib-dirs})))

(defn with-loaded-project
  "Load a language from `language-dir` (directory or `.zip`), analyze
  `source-files` together with the language's `.y0`, `.d0`, and `:stdlib-dirs`
  definitions, and invoke `(f project-map)` while any extracted `.zip` language
  directory is still alive on disk.
  `project-map` contains `{:d0-ps :src-ps :root-node :lang :lang-entry :lang-dir :runtime}`."
  [{:keys [language-dir source-files language root]
    :or {root "main"}}
   f]
  (if (empty? source-files)
    {:err ["At least one source file must be specified"]}
    (let [abs-sources (mapv #(.getAbsolutePath (io/file %)) source-files)
          missing-src (filter #(not (.exists (io/file %))) abs-sources)]
      (if (seq missing-src)
        {:err ["Source file(s) not found:" (vec missing-src)]}
        (with-language-dir language-dir
          (fn [^File lang-dir]
            (let [conf-file (io/file lang-dir "lang-conf.edn")]
              (if-not (.exists conf-file)
                {:err ["Missing lang-conf.edn in language directory:" (.getAbsolutePath lang-dir)]}
                (let [lang-conf (read-edn-str (slurp conf-file))
                      lang-dir-abs (.getAbsolutePath lang-dir)]
                  (let-s [lang (detect-language lang-conf language abs-sources)
                          lang-entry (ok (get lang-conf lang))
                          runtime (resolve-runtime-config lang-dir lang-entry)
                          d0-paths (resolve-d0-module-paths lang-dir lang-entry lang)
                          d0-ps (analyze-d0-files d0-paths lang-dir-abs)]
                         (let [stdlib-abs (mapv #(.getAbsolutePath ^File %) (:stdlib-dirs runtime))
                               src-dirs (vec (distinct (concat (map #(.getParent (io/file %)) abs-sources)
                                                               stdlib-abs
                                                               [(cwd)])))
                               file-ext (:file-ext lang-entry)
                               src-lang-map (binding [*y0-path* [lang-dir-abs]]
                                              (language-map-from-config lang-conf))
                               src-lang-map (if file-ext
                                              (assoc-in src-lang-map [lang :resolve]
                                                        (prefix-list-resolver
                                                         (constantly src-dirs)
                                                         (qname-to-rel-path-resolver file-ext)))
                                              src-lang-map)
                               lang-def (get src-lang-map lang)]
                           (let-s [{:keys [module root-node]}
                                   (build-entry-module lang lang-entry lang-def abs-sources root)
                                   src-modules (ok (conj (mapv (fn [p] {:lang lang :path p}) abs-sources)
                                                         module))
                                   mstore (load-with-deps src-modules src-lang-map)
                                   mstore (eval-mstore mstore evaluate-all-statements (add-builtins {}))]
                                  (f {:d0-ps d0-ps
                                      :src-ps (-> mstore (get (:path module)) :predstore)
                                      :root-node root-node
                                      :lang lang
                                      :lang-entry lang-entry
                                      :lang-dir lang-dir
                                      :runtime runtime})))))))))))))

(defn load-project
  "Load a language from `language-dir` (directory or `.zip`) and analyze
  `source-files` together with the language's `.y0` and `.d0` definitions.
  Returns `{:ok {:d0-ps :src-ps :root-node :lang :lang-entry}}`."
  [opts]
  (with-loaded-project opts #(ok %)))
