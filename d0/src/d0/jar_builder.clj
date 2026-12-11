(ns d0.jar-builder
  "AOT-compile generated Clojure forms into `.class` files and assemble a
  self-contained executable `.jar` embedding the Clojure runtime."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [d0.compile-time :as ct]
            [d0.compiler :as compiler]
            [d0.loader :as loader]
            [y0.status :refer [let-s ok]])
  (:import [java.io File FileOutputStream StringWriter]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.util.jar Attributes$Name JarEntry JarFile JarOutputStream Manifest]))

(defn format-form-with-meta
  "Render a Clojure form to source text while preserving `:tag` metadata on
  symbols, vectors, and lists (unlike `clojure.pprint/pprint`, which omits
  metadata on vectors and lists)."
  [form]
  (letfn [(fmt [x]
            (let [tag (when (instance? clojure.lang.IObj x) (:tag (meta x)))
                  prefix (if tag (str "^" (pr-str tag) " ") "")
                  body (cond
                         (vector? x) (str "[" (str/join " " (map fmt x)) "]")
                         (seq? x)    (str "(" (str/join " " (map fmt x)) ")")
                         (map? x)    (str "{" (str/join ", " (map (fn [[k v]] (str (fmt k) " " (fmt v))) x)) "}")
                         (set? x)    (str "#{" (str/join " " (map fmt x)) "}")
                         :else       (pr-str x))]
              (str prefix body)))]
    (fmt form)))

(defn render-clj-source
  "Render a sequence of Clojure top-level forms into a `.clj` source string."
  [forms]
  (str (str/join "\n" (map format-form-with-meta forms)) "\n"))

(defn default-ns-for-output
  "Derive a valid package-qualified Clojure namespace symbol (e.g. `d0app.prog`)
  from an output jar or source file path."
  [path]
  (let [base (.getName (io/file path))
        stem (str/replace base #"\.[^.]+$" "")
        clean (-> stem
                  (str/replace #"[^a-zA-Z0-9_]" "_")
                  (str/replace #"^([0-9])" "p_$1"))
        clean (if (empty? clean) "app" clean)]
    (symbol (str "d0app." clean))))

(defn build-runnable-forms
  "Wrap compiled `forms` with `(ns <ns-sym> ... (:gen-class))`,
  `(set! clojure.core/*warn-on-reflection* true)`, and a Java-callable `-main`
  entry point invoking `root-fn-sym` (passing CLI args if `param-count` > 0 and
  printing any non-nil return value). Optional `runtime-clj-namespaces` are
  added as `(:require ...)` clauses."
  ([ns-sym root-fn-sym param-count forms]
   (build-runnable-forms ns-sym root-fn-sym param-count forms nil))
  ([ns-sym root-fn-sym param-count forms runtime-clj-namespaces]
   (let [args-sym (symbol (str "args__" (subs (ct/sha256-hex8 (str ns-sym "/-main/args")) 0 6)))
         res-sym  (symbol (str "res__" (subs (ct/sha256-hex8 (str ns-sym "/-main/res")) 0 6)))
         call-form (cond
                     (zero? param-count)
                     (list root-fn-sym)

                     (= param-count 1)
                     (list root-fn-sym `(clojure.core/into-array java.lang.String ~args-sym))

                     :else
                     (apply list root-fn-sym
                            (map (fn [i] `(clojure.core/nth ~args-sym ~i nil))
                                 (range param-count))))
         ns-clauses (cond-> []
                      (contains? (ns-publics 'clojure.core) root-fn-sym)
                      (conj `(:refer-clojure :exclude [~root-fn-sym]))

                      (seq runtime-clj-namespaces)
                      (conj (apply list :require (mapv vector runtime-clj-namespaces)))

                      true
                      (conj '(:gen-class)))
         ns-form (apply list 'clojure.core/ns ns-sym ns-clauses)
         main-form `(clojure.core/defn ~'-main [& ~args-sym]
                      (clojure.core/let [~res-sym ~call-form]
                        (clojure.core/when (clojure.core/some? ~res-sym)
                          (clojure.core/println ~res-sym))))]
     (vec (concat [ns-form
                   `(set! clojure.core/*warn-on-reflection* true)]
                  forms
                  [main-form])))))

(defn- ns->clj-rel-path [ns-sym]
  (str (str/replace (clojure.lang.Compiler/munge (str ns-sym)) "." File/separator) ".clj"))

(defn- resource-jar-file
  "Resolve the JAR `File` backing a classpath resource path, or nil if not
  loaded from a JAR."
  [res-path]
  (when-let [url (io/resource res-path)]
    (when (= (.getProtocol url) "jar")
      (let [conn (.openConnection url)
            jar-url (.getJarFileURL ^java.net.JarURLConnection conn)]
        (io/file (.toURI jar-url))))))

(defn- clojure-runtime-jars
  "Return the deduplicated sequence of JAR `File`s providing the Clojure runtime
  (either `d0-compile.jar` itself when running as an uberjar, or the individual
  Clojure/spec JARs when running under Leiningen)."
  []
  (let [probes ["clojure/lang/RT.class"
                "clojure/spec/alpha.clj"
                "clojure/core/specs/alpha.clj"]]
    (->> probes
         (keep resource-jar-file)
         (map #(.getCanonicalFile ^File %))
         distinct
         vec)))

(defn- copy-clojure-runtime! [^JarOutputStream jos seen-entries]
  (doseq [^File jar-file (clojure-runtime-jars)]
    (with-open [jf (JarFile. jar-file)]
      (doseq [^JarEntry entry (enumeration-seq (.entries jf))]
        (let [ename (.getName entry)]
          (when (and (not (.isDirectory entry))
                     (str/starts-with? ename "clojure/")
                     (not (contains? @seen-entries ename)))
            (swap! seen-entries conj ename)
            (.putNextEntry jos (JarEntry. ename))
            (with-open [is (.getInputStream jf entry)]
              (io/copy is jos))
            (.closeEntry jos)))))))

(defn- jar-meta-signature? [ename]
  (let [u (str/upper-case ename)]
    (and (str/starts-with? u "META-INF/")
         (or (= u "META-INF/MANIFEST.MF")
             (str/ends-with? u ".SF")
             (str/ends-with? u ".DSA")
             (str/ends-with? u ".RSA")
             (str/ends-with? u ".EC")))))

(defn- copy-jar-entries! [^File jar-file ^JarOutputStream jos seen-entries]
  (with-open [jf (JarFile. jar-file)]
    (doseq [^JarEntry entry (enumeration-seq (.entries jf))]
      (let [ename (.getName entry)]
        (when (and (not (.isDirectory entry))
                   (not (jar-meta-signature? ename))
                   (not (contains? @seen-entries ename)))
          (swap! seen-entries conj ename)
          (.putNextEntry jos (JarEntry. ename))
          (with-open [is (.getInputStream jf entry)]
            (io/copy is jos))
          (.closeEntry jos))))))

(defn- copy-classes-dir! [^File classes-dir ^JarOutputStream jos seen-entries]
  (let [root-path (.toPath classes-dir)]
    (doseq [^File f (file-seq classes-dir)
            :when (.isFile f)]
      (let [rel-name (-> (.relativize root-path (.toPath f))
                         str
                         (str/replace File/separator "/"))]
        (when-not (contains? @seen-entries rel-name)
          (swap! seen-entries conj rel-name)
          (.putNextEntry jos (JarEntry. rel-name))
          (with-open [is (io/input-stream f)]
            (io/copy is jos))
          (.closeEntry jos))))))

(defn- make-compile-classloader
  [^File src-dir ^File classes-dir runtime]
  (let [t (Thread/currentThread)
        parent-cl (or (.getContextClassLoader t) (.getClassLoader clojure.lang.RT))
        dcl (clojure.lang.DynamicClassLoader. parent-cl)]
    (.addURL dcl (.toURL (.toURI src-dir)))
    (.addURL dcl (.toURL (.toURI classes-dir)))
    (doseq [^File dir (:classes runtime)]
      (.addURL dcl (.toURL (.toURI dir))))
    (doseq [^File jar (:jars runtime)]
      (.addURL dcl (.toURL (.toURI jar))))
    (doseq [^File clj-dir (:clj-dirs runtime)]
      (.addURL dcl (.toURL (.toURI clj-dir))))
    dcl))

(defn- with-compile-classloader [dcl f]
  (let [t (Thread/currentThread)
        prev-tccl (.getContextClassLoader t)]
    (try
      (.setContextClassLoader t dcl)
      (clojure.lang.Var/pushThreadBindings {clojure.lang.Compiler/LOADER dcl})
      (try
        (f)
        (finally
          (clojure.lang.Var/popThreadBindings)))
      (finally
        (.setContextClassLoader t prev-tccl)))))

(defn- cleanup-loaded-namespaces! [pre-loaded ns-syms]
  (let [loaded-ref @#'clojure.core/*loaded-libs*]
    (doseq [ns-sym ns-syms]
      (when-not (contains? pre-loaded ns-sym)
        (try
          (remove-ns ns-sym)
          (catch Throwable _ nil))
        (try
          (dosync (alter loaded-ref disj ns-sym))
          (catch Throwable _ nil))))))

(defn- compile-namespaces-with-dcl!
  [ns-syms ^File classes-dir dcl]
  (let [err-sw (StringWriter.)]
    (try
      (with-compile-classloader dcl
        (fn []
          (binding [*compile-path* (.getAbsolutePath classes-dir)
                    *warn-on-reflection* true
                    *err* err-sw]
            (doseq [ns-sym ns-syms]
              (when-not (contains? @@#'clojure.core/*loaded-libs* ns-sym)
                (clojure.core/compile ns-sym))))))
      (let [warnings (str err-sw)]
        (if (seq warnings)
          {:err ["Reflection warning during AOT compilation:" warnings]}
          (ok classes-dir)))
      (catch Throwable e
        {:err ["AOT compilation failed:" (.getMessage e)]}))))

(defn aot-compile-to-dir!
  "Write `clj-source` for `ns-sym` into `src-dir` and AOT-compile it into
  `classes-dir` using an isolated `DynamicClassLoader`. Fails if compilation
  throws or emits any reflection warnings."
  ([ns-sym clj-source ^File src-dir ^File classes-dir]
   (aot-compile-to-dir! ns-sym clj-source src-dir classes-dir nil))
  ([ns-sym clj-source ^File src-dir ^File classes-dir runtime]
   (let [clj-file (io/file src-dir (ns->clj-rel-path ns-sym))
         pre-loaded @@#'clojure.core/*loaded-libs*
         dcl (make-compile-classloader src-dir classes-dir runtime)]
     (.mkdirs (.getParentFile clj-file))
     (spit clj-file clj-source)
     (try
       (compile-namespaces-with-dcl!
        (conj (vec (:clj-namespaces runtime)) ns-sym)
        classes-dir dcl)
       (finally
         (cleanup-loaded-namespaces! pre-loaded (conj (vec (:clj-namespaces runtime)) ns-sym)))))))

(defn build-jar-from-classes!
  "Package all `.class` files in `classes-dir`, any runtime `:classes` dirs and
  `:jars`, the Clojure runtime, and a `Main-Class` manifest entry into
  `output-jar-path`."
  ([ns-sym ^File classes-dir output-jar-path]
   (build-jar-from-classes! ns-sym classes-dir output-jar-path nil))
  ([ns-sym ^File classes-dir output-jar-path runtime]
   (let [out-file (io/file output-jar-path)
         main-class (clojure.lang.Compiler/munge (str ns-sym))
         manifest (Manifest.)
         attrs (.getMainAttributes manifest)
         seen-entries (atom #{"META-INF/MANIFEST.MF"})]
     (when-let [parent (.getParentFile (.getAbsoluteFile out-file))]
       (.mkdirs parent))
     (.put attrs Attributes$Name/MANIFEST_VERSION "1.0")
     (.put attrs Attributes$Name/MAIN_CLASS main-class)
     (with-open [jos (JarOutputStream. (FileOutputStream. out-file) manifest)]
       (copy-classes-dir! classes-dir jos seen-entries)
       (doseq [^File rt-dir (:classes runtime)]
         (copy-classes-dir! rt-dir jos seen-entries))
       (doseq [^File rt-jar (:jars runtime)]
         (copy-jar-entries! rt-jar jos seen-entries))
       (copy-clojure-runtime! jos seen-entries))
     (ok (.getAbsolutePath out-file)))))

(defn compile-to-jar!
  "End-to-end compilation from a language directory and source files to a
  standalone executable `.jar` file.
  Options:
  - `:language-dir` — directory or `.zip` containing `lang-conf.edn`, `.y0`, `.d0`
  - `:source-files` — seq of source file paths
  - `:output`       — output `.jar` path
  - `:language`     — optional language name in `lang-conf.edn`
  - `:root`         — root-expr / entry function name (default \"main\")
  - `:ns`           — optional Clojure namespace symbol/string
  - `:emit-clj`     — optional path to also write the generated `.clj` source"
  [{:keys [output root ns emit-clj]
    :or {root "main"}
    :as opts}]
  (if (str/blank? output)
    {:err ["Output jar path (-o) is required"]}
    (loader/with-loaded-project opts
      (fn [{:keys [d0-ps src-ps root-node runtime]}]
        (let [tmp-dir (.toFile (Files/createTempDirectory "d0-aot-" (into-array FileAttribute [])))
              src-dir (io/file tmp-dir "src")
              classes-dir (io/file tmp-dir "classes")
              pre-loaded @@#'clojure.core/*loaded-libs*
              ns-sym (if ns (symbol (str ns)) (default-ns-for-output output))
              rt-clj-ns (:clj-namespaces runtime)]
          (.mkdirs src-dir)
          (.mkdirs classes-dir)
          (let [dcl (make-compile-classloader src-dir classes-dir runtime)]
            (try
              (let-s [_ (if (seq rt-clj-ns)
                          (compile-namespaces-with-dcl! rt-clj-ns classes-dir dcl)
                          (ok classes-dir))
                      root-info (compiler/find-root-expr d0-ps root)
                      compiled-forms (with-compile-classloader dcl
                                       #(compiler/compile root-node src-ps d0-ps root))]
                     (let [root-fn-sym (symbol (if (symbol? (:name root-info))
                                                 (name (:name root-info))
                                                 (str (:name root-info))))
                           param-count (count (:params root-info))
                           runnable-forms (build-runnable-forms
                                           ns-sym root-fn-sym param-count compiled-forms rt-clj-ns)
                           clj-source (render-clj-source runnable-forms)
                           clj-file (io/file src-dir (ns->clj-rel-path ns-sym))]
                       (when emit-clj
                         (let [ef (io/file emit-clj)]
                           (when-let [p (.getParentFile (.getAbsoluteFile ef))]
                             (.mkdirs p))
                           (spit ef clj-source)))
                       (.mkdirs (.getParentFile clj-file))
                       (spit clj-file clj-source)
                       (let-s [_ (compile-namespaces-with-dcl! [ns-sym] classes-dir dcl)
                               jar-path (build-jar-from-classes! ns-sym classes-dir output runtime)]
                              (ok {:jar-path jar-path
                                   :ns ns-sym
                                   :main-class (clojure.lang.Compiler/munge (str ns-sym))
                                   :clj-source clj-source}))))
              (finally
                (cleanup-loaded-namespaces! pre-loaded (conj (vec rt-clj-ns) ns-sym))
                (loader/delete-recursively! tmp-dir)))))))))
