(ns d0.llvm.toolchain
  "Compile textual LLVM IR (`.ll`) into native executables and run them.
  Uses `clang` when available on PATH, otherwise invokes `ll_to_obj.py`
  (system `libLLVM` via LLVM-C API) and links with `gcc` and `runtime.c`."
  (:require [clojure.java.io :as io]
            [clojure.java.shell :as sh]
            [clojure.string :as str]
            [d0.llvm.codegen :as codegen])
  (:import [java.io File]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- command-exists? [cmd]
  (try
    (zero? (:exit (sh/sh "which" cmd)))
    (catch Throwable _ false)))

(defn- resource-file
  "Extract a classpath resource into a file under `dir` (or return its path directly
  if running from the source checkout)."
  [res-path ^File dir]
  (let [url (io/resource res-path)]
    (when-not url
      (throw (ex-info (str "Missing LLVM toolchain resource: " res-path) {:res res-path})))
    (if (= (.getProtocol url) "file")
      (io/file url)
      (let [dst (io/file dir (.getName (io/file res-path)))]
        (with-open [in (io/input-stream url)]
          (io/copy in dst))
        dst))))

(defn- create-temp-dir [prefix]
  (.toFile (Files/createTempDirectory prefix (into-array FileAttribute []))))

(defn- delete-tree! [^File f]
  (when (.exists f)
    (when (.isDirectory f)
      (doseq [c (.listFiles f)]
        (delete-tree! c)))
    (.delete f)))

(defn- allocator-flags [allocator sanitize?]
  (cond
    sanitize?                 ["-DNEUTRINO_USE_MALLOC"]
    (= allocator :malloc)     ["-DNEUTRINO_USE_MALLOC"]
    (= allocator :mimalloc)   ["-DNEUTRINO_USE_MIMALLOC"]
    :else                     []))

(defn- allocator-link-flags [allocator sanitize?]
  (if (and (not sanitize?) (= allocator :mimalloc))
    ["-lmimalloc"]
    []))

(defn compile-ll-to-binary!
  "Compile textual LLVM IR `ll-str` to a native executable at `out-path`.

  Options:
  - `:opt`       optimization level: \"O0\", \"O1\", \"O2\" (default), \"O3\"
  - `:allocator` `:slab` (default), `:malloc`, or `:mimalloc`
  - `:sanitize?` when true, links with `-fsanitize=address,leak -DNEUTRINO_USE_MALLOC -g`
  - `:keep-ll?`  when true, writes `<out-path>.ll` alongside the binary"
  [ll-str out-path {:keys [opt allocator sanitize? keep-ll?]
                    :or {opt "O2" allocator :slab sanitize? false keep-ll? false}}]
  (let [tmp-dir (create-temp-dir "d0-llvm-")]
    (try
      (let [ll-file (if keep-ll?
                      (io/file (str out-path ".ll"))
                      (io/file tmp-dir "module.ll"))
            obj-file (io/file tmp-dir "module.o")
            rt-file (resource-file "d0/llvm/runtime.c" tmp-dir)
            has-clang? (command-exists? "clang")
            cc (if has-clang? "clang" "gcc")]
        (spit ll-file ll-str)
        ;; Step 1: .ll -> .o
        (let [step1 (if has-clang?
                      (sh/sh "clang" "-c" (str "-" opt) "-fPIC"
                             (.getAbsolutePath ll-file)
                             "-o" (.getAbsolutePath obj-file))
                      (let [py-file (resource-file "d0/llvm/ll_to_obj.py" tmp-dir)]
                        (sh/sh "python3" (.getAbsolutePath py-file)
                               "--opt" opt
                               (.getAbsolutePath ll-file)
                               (.getAbsolutePath obj-file))))]
          (when-not (zero? (:exit step1))
            (throw (ex-info (str "Failed compiling LLVM IR to object:\n" (:err step1))
                            {:exit (:exit step1) :err (:err step1) :ll ll-str}))))
        ;; Step 2: link .o + runtime.c -> executable
        (let [cc-opt (if sanitize? "-O1" (str "-" opt))
              cmd (concat [cc cc-opt]
                          (when sanitize? ["-g" "-fsanitize=address,leak"])
                          (allocator-flags allocator sanitize?)
                          [(.getAbsolutePath obj-file)
                           (.getAbsolutePath rt-file)
                           "-o" (str out-path)]
                          (allocator-link-flags allocator sanitize?))
              step2 (apply sh/sh cmd)]
          (when-not (zero? (:exit step2))
            (throw (ex-info (str "Failed linking native binary:\n" (:err step2))
                            {:exit (:exit step2) :cmd cmd :err (:err step2)})))
          {:bin (str out-path) :ll ll-str}))
      (finally
        (delete-tree! tmp-dir)))))

(defn exec-binary
  "Execute native binary `bin-path`, optionally feeding `stdin` string.
  Returns `{:exit int :out str :err str}`."
  ([bin-path]
   (exec-binary bin-path nil))
  ([bin-path stdin-str]
   (if (some? stdin-str)
     (sh/sh (str bin-path) :in stdin-str)
     (sh/sh (str bin-path)))))

(defn compile-and-exec
  "Compile Clojure-subset `forms` to LLVM IR, build a native binary in a temp
  directory, execute it, and return `{:exit :out :err :ll}`."
  ([forms]
   (compile-and-exec forms {}))
  ([forms {:keys [entry-fn print-result? pass-io? opt allocator sanitize? stdin]
           :or {opt "O2" allocator :slab sanitize? false print-result? false pass-io? false}}]
   (let [ll-str (codegen/compile-forms forms {:entry-fn entry-fn
                                              :print-result? print-result?
                                              :pass-io? pass-io?})
         tmp-dir (create-temp-dir "d0-llvm-run-")]
     (try
       (let [bin-path (.getAbsolutePath (io/file tmp-dir "prog"))]
         (compile-ll-to-binary! ll-str bin-path {:opt opt
                                                 :allocator allocator
                                                 :sanitize? sanitize?})
         (assoc (exec-binary bin-path stdin) :ll ll-str))
       (finally
         (delete-tree! tmp-dir))))))
