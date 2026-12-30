(ns d0.llvm.neutrino
  "End-to-end Neutrino compiler pipeline:
  Neutrino `.neut` source -> y0 static & linear type-check -> D0 monomorphized
  Clojure subset -> textual LLVM IR -> native machine code binary."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [d0.compile-time :as ct]
            [d0.compiler :as compiler]
            [d0.llvm.codegen :as codegen]
            [d0.llvm.toolchain :as tc]
            [y0.builtins :refer [add-builtins]]
            [y0.config :refer [*y0-path* language-map-from-config]]
            [y0.polyglot-loader :refer [eval-mstore load-with-deps]]
            [y0.rules :refer [*skip-recoverable-assertions* apply-statements]]
            [y0.status :refer [let-s ok]]))

(def ^:private repo-root
  (let [cwd (.getCanonicalFile (io/file "."))]
    (if (.exists (io/file cwd "y0_test" "neutrino.y0"))
      cwd
      (.getCanonicalFile (io/file cwd "..")))))

(defn- evaluate-statements [ps statements _is-main]
  (apply-statements statements ps {}))

(defn- resolve-neutrino-module [search-dirs mod-name]
  (let [rel (str (clojure.string/replace mod-name "." "/") ".neut")]
    (if-let [found (some (fn [d]
                           (let [f (io/file d rel)]
                             (when (.exists f) (.getAbsolutePath (.getCanonicalFile f)))))
                         search-dirs)]
      (ok found)
      {:err ["Could not find path for module" mod-name]})))

(defn- build-lang-map [extra-dirs]
  (let [d0-dir (io/file repo-root "d0")
        d0-conf (edn/read-string (slurp (io/file d0-dir "lang-conf.edn")))
        root-conf (edn/read-string (slurp (io/file repo-root "lang-conf.edn")))
        neut-conf (assoc (get root-conf "neutrino")
                         :y0-modules ["neutrino-d0"])
        merged (assoc d0-conf "neutrino" neut-conf)
        y0-dirs (into [(.getAbsolutePath d0-dir)
                       (.getAbsolutePath (io/file d0-dir "examples"))
                       (.getAbsolutePath (io/file repo-root "y0_test"))
                       (.getAbsolutePath (io/file d0-dir "examples" "neutrino-lang"))]
                      extra-dirs)
        neut-stdlib (.getAbsolutePath (io/file repo-root "d0" "examples" "neutrino-lang" "stdlib"))
        neut-search-dirs (into (vec extra-dirs) [(.getAbsolutePath (io/file ".")) neut-stdlib])
        lmap (binding [*y0-path* y0-dirs]
               (language-map-from-config merged))]
    (update lmap "neutrino" assoc :resolve #(resolve-neutrino-module neut-search-dirs %))))

(def ^:private d0-ps-cache
  (delay
    (let [d0-file (io/file repo-root "d0" "examples" "neutrino.d0")
          path (.getAbsolutePath d0-file)
          lmap (update (build-lang-map []) "d0" assoc :resolve (constantly (ok path)))
          res (let-s [mstore (load-with-deps [{:lang "d0" :path path :text (slurp d0-file)}] lmap)
                      mstore (eval-mstore mstore evaluate-statements (add-builtins {}))]
                     (ok (-> mstore (get path) :predstore)))]
      (if (:ok res)
        (:ok res)
        (throw (ex-info (str "Failed loading neutrino.d0: " (pr-str (:err res))) res))))))

(defn load-neutrino-d0
  "Load and cache the `neutrino.d0` predstore."
  []
  @d0-ps-cache)

(defn analyze-neutrino-source
  "Parse and type-check Neutrino source text `code` (plus any extra module files
  under `:extra-dirs`), returning `{:ok {:ps src-ps :tree root-tree}}` or `{:err ...}`."
  ([code]
   (analyze-neutrino-source code {}))
  ([code {:keys [extra-dirs module-name] :or {extra-dirs [] module-name "main"}}]
   (let [tmp-dir (java.nio.file.Files/createTempDirectory
                  "neut-src-"
                  (into-array java.nio.file.attribute.FileAttribute []))
         tmp-file (.toFile (.resolve tmp-dir (str module-name ".neut")))]
     (try
       (spit tmp-file code)
       (let [path (.getAbsolutePath tmp-file)
             lmap (build-lang-map (into [(.getAbsolutePath (.toFile tmp-dir))] extra-dirs))]
         (let-s [mstore (load-with-deps [{:lang "neutrino" :path path}] lmap)
                 mstore (eval-mstore mstore evaluate-statements (add-builtins {}))]
                (let [entry (get mstore path)]
                  (ok {:ps (:predstore entry)
                       :tree (into [:compilation_unit] (:statements entry))}))))
       (finally
         (.delete tmp-file)
         (.delete (.toFile tmp-dir)))))))

(defn analyze-neutrino-file
  "Parse and type-check a `.neut` file at `file-path` (resolving imports against
  its parent directory plus any `:extra-dirs`)."
  ([file-path]
   (analyze-neutrino-file file-path {}))
  ([file-path {:keys [extra-dirs] :or {extra-dirs []}}]
   (let [f (.getCanonicalFile (io/file file-path))
         path (.getAbsolutePath f)
         lmap (build-lang-map (into [(.getAbsolutePath (.getParentFile f))] extra-dirs))]
     (let-s [mstore (load-with-deps [{:lang "neutrino" :path path}] lmap)
             mstore (eval-mstore mstore evaluate-statements (add-builtins {}))]
            (let [entry (get mstore path)]
              (ok {:ps (:predstore entry)
                   :tree (into [:compilation_unit] (:statements entry))}))))))

(defn compile-to-clj
  "Compile an analyzed Neutrino `{:ps :tree}` to D0-emitted typed Clojure forms
  with `*emit-d0-types*` enabled. `entry` is `\"run_asserts\"` (default) or `\"run_main\"`."
  ([analyzed]
   (compile-to-clj analyzed "run_asserts"))
  ([{:keys [ps tree]} entry]
   (binding [ct/*emit-d0-types* true
             ct/*intrinsic-return-types* codegen/default-intrinsic-return-types]
     (compiler/compile tree ps (load-neutrino-d0) entry))))

(defn compile-to-ll
  "Compile an analyzed Neutrino `{:ps :tree}` all the way to textual LLVM IR."
  ([analyzed]
   (compile-to-ll analyzed {}))
  ([analyzed {:keys [entry] :or {entry "run_asserts"}}]
   (let-s [forms (compile-to-clj analyzed entry)]
          (let [entry-sym (symbol entry)
                ll (codegen/compile-forms forms {:entry-fn entry-sym
                                                 :print-result? false
                                                 :pass-io? (= entry "run_main")})]
            (ok {:forms forms :ll ll})))))

(defn compile-and-run-source
  "Full end-to-end pipeline from Neutrino source string to native binary execution.
  Returns `{:ok {:exit :out :err :ll :forms}}` or `{:err ...}`."
  ([code]
   (compile-and-run-source code {}))
  ([code {:keys [entry opt allocator sanitize? stdin extra-dirs]
          :or {entry "run_asserts" opt "O2" allocator :slab sanitize? false extra-dirs []}}]
   (let-s [analyzed (analyze-neutrino-source code {:extra-dirs extra-dirs})
           {:keys [forms ll]} (compile-to-ll analyzed {:entry entry})]
          (let [entry-sym (symbol entry)
                run-res (tc/compile-and-exec forms {:entry-fn entry-sym
                                                    :print-result? false
                                                    :pass-io? (= entry "run_main")
                                                    :opt opt
                                                    :allocator allocator
                                                    :sanitize? sanitize?
                                                    :stdin stdin})]
            (ok (assoc run-res :forms forms))))))
