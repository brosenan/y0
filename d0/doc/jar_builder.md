* [Executable JAR Compilation (`d0.loader`, `d0.jar-builder`,-`d0.cli`)](#executable-jar-compilation-(`d0.loader`,-`d0.jar-builder`,-`d0.cli`))
  * [Single-File-C0-Program-Compiled to a Standalone Executable JAR](#single-file-c0-program-compiled-to a standalone executable jar)
  * [Multi-File-C0-Program-with Cross-File-Imports](#multi-file-c0-program-with-cross-file-imports)
  * [Language Directory Packaged as a `.zip` Archive](#language-directory-packaged-as-a `.zip` archive)
  * [Language-Agnostic-Compilation-(Custom-Mini-Language-with-CLI-Arguments)](#language-agnostic-compilation-(custom-mini-language-with-cli-arguments))
  * [CLI Validation & Static Error Reporting](#cli-validation-&-static-error reporting)
  * [C0 CLI Arguments (`main([]string args)`) & Java Interop in Executable JARs](#c0-cli-arguments-(`main([]string-args)`) & java interop in executable jars)
  * [AOT Compilation of D0 Lambdas (`Fn`, `fn`, `apply`) into Executable JARs](#aot-compilation-of-d0-lambdas (`fn`, `fn`, `apply`) into executable jars)
  * [Runtime Libraries (`:runtime-clj`,-`:runtime-classes`,-`:runtime-jars`)-&-`:stdlib-dirs`](#runtime-libraries-(`:runtime-clj`,-`:runtime-classes`,-`:runtime-jars`)-&-`:stdlib-dirs`)
```clojure
(ns d0.jar-builder-test
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.java.shell :refer [sh]]
            [clojure.string :as str]
            [d0.cli :as cli]
            [d0.loader :as loader]
            [midje.sweet :refer [fact =>]])
  (:import [java.io File FileOutputStream]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.util.jar JarEntry JarOutputStream]
           [java.util.zip ZipEntry ZipOutputStream]
           [javax.tools ToolProvider]))

(defn- make-temp-dir [prefix]
  (.toFile (Files/createTempDirectory prefix (into-array FileAttribute []))))

(defn- zip-dir! [^File src-dir ^File zip-file]
  (let [root-path (.toPath src-dir)]
    (with-open [zos (ZipOutputStream. (FileOutputStream. zip-file))]
      (doseq [^File f (file-seq src-dir)
              :when (.isFile f)]
        (let [rel (str (.relativize root-path (.toPath f)))]
          (.putNextEntry zos (ZipEntry. rel))
          (with-open [is (io/input-stream f)]
            (io/copy is zos))
          (.closeEntry zos))))))

(defn- run-jar [jar-path & args]
  (apply sh "java" "-jar" jar-path args))

(def ^:private c0-lang-dir
  (.getAbsolutePath (io/file "examples/c0-lang")))

```
# Executable JAR Compilation (`d0.loader`, `d0.jar-builder`, `d0.cli`)

## Single-File C0 Program Compiled to a Standalone Executable JAR

```clojure
(fact "compiles a C0 program with while/if/structs into a standalone executable JAR and runs it"
      (let [tmp (make-temp-dir "d0-jar-c0-")]
        (try
          (let [src (io/file tmp "collatz.c0")
                out (io/file tmp "collatz.jar")]
            (spit src
                  "int64 collatz_steps(int64 start) {
                     int64 n = start;
                     int64 steps = 0;
                     while (n != 1) {
                       if (n % 2 == 0) {
                         n = n / 2;
                       } else {
                         n = 3 * n + 1;
                       }
                       steps = steps + 1;
                     }
                     return steps;
                   }
                   int64 main([]string args) {
                     return collatz_steps(27);
                   }")
            (let [res (cli/run-cli ["--language-dir" c0-lang-dir
                                    (.getAbsolutePath src)
                                    "-o" (.getAbsolutePath out)])]
              (:exit-code res) => 0
              (.exists out) => true
              (let [{:keys [exit out err]} (run-jar (.getAbsolutePath out))]
                exit => 0
                (str/trim out) => "111"
                err => "")))
          (finally
            (loader/delete-recursively! tmp)))))

```
## Multi-File C0 Program with Cross-File Imports

```clojure
(fact "compiles a multi-file C0 program using imports into an executable JAR"
      (let [tmp (make-temp-dir "d0-jar-multi-")]
        (try
          (let [lib (io/file tmp "mathlib.c0")
                app (io/file tmp "app.c0")
                out (io/file tmp "app.jar")]
            (spit lib
                  "type Pair = struct { int64 a; int64 b; };
                   int64 dot(Pair p) {
                     return p.a * p.a + p.b * p.b;
                   }")
            (spit app
                  "import mathlib;
                   int64 main([]string args) {
                     Pair p = { 3, 4 };
                     return dot(p);
                   }")
            (let [res (cli/run-cli ["--language-dir" c0-lang-dir
                                    (.getAbsolutePath lib)
                                    (.getAbsolutePath app)
                                    "-o" (.getAbsolutePath out)])]
              (:exit-code res) => 0
              (let [{:keys [exit out err]} (run-jar (.getAbsolutePath out))]
                exit => 0
                (str/trim out) => "25"
                err => "")))
          (finally
            (loader/delete-recursively! tmp)))))

```
## Language Directory Packaged as a `.zip` Archive

```clojure
(fact "accepts a .zip archive as --language-dir"
      (let [tmp (make-temp-dir "d0-jar-zip-")]
        (try
          (let [zip-file (io/file tmp "c0-lang.zip")
                src (io/file tmp "hello.c0")
                out (io/file tmp "hello.jar")]
            (zip-dir! (io/file c0-lang-dir) zip-file)
            (spit src "int64 main([]string args) { return 42; }")
            (let [res (cli/run-cli ["--language-dir" (.getAbsolutePath zip-file)
                                    (.getAbsolutePath src)
                                    "-o" (.getAbsolutePath out)])]
              (:exit-code res) => 0
              (let [{:keys [exit out err]} (run-jar (.getAbsolutePath out))]
                exit => 0
                (str/trim out) => "42"
                err => "")))
          (finally
            (loader/delete-recursively! tmp)))))

```
## Language-Agnostic Compilation (Custom Mini-Language with CLI Arguments)

```clojure
(fact "compiles a custom non-C0 language from its own language directory and passes CLI args"
      (let [tmp (make-temp-dir "d0-jar-custom-")]
        (try
          (let [lang-dir (io/file tmp "mini-lang")
                src (io/file tmp "prog.mini")
                out (io/file tmp "prog.jar")]
            (.mkdirs lang-dir)
            (spit (io/file lang-dir "lang-conf.edn")
                  "{\"mini\" {:parser :edn
                             :root-refer-map :root-symbols
                             :root-symbols [defmain add entry]
                             :root-namespace \"mini.core\"
                             :resolver :prefix-list
                             :relative-path-resolution :dots
                             :file-ext \"mini\"
                             :y0-modules [\"mini\"]
                             :d0-modules [\"mini\"]
                             :d0-entry {:code \"(ns d0_entry) (entry [:entry])\"
                                        :extract [:last 1]}
                             :reader :slurp
                             :decorate :true
                             :stylesheet [{}]}}")
            (spit (io/file lang-dir "mini.y0")
                  "(ns mini (:declare mini.core))
                   (all [x e] (main-body x e ! \"No defmain defined\"))
                   (all [e] (mini.core/defmain e) =>
                        (fact (main-body [:entry] e)))
                   (all [k] (mini.core/entry k) =>
                        (assert (exist [e] (main-body k e))))")
            (spit (io/file lang-dir "mini.d0")
                  "(ns mini (:declare mini.core))
                   (deftrait mini-expr []
                     (declmethod eval-m [] Int64))
                   (deftrait main-body [e]
                     (declmethod run-main [(java \"java.lang.Object\")] String))
                   (impl [n] (mini-expr) n
                     (defmethod eval-m [] (literal n)))
                   (impl [a b] (mini-expr) (mini.core/add a b)
                     (defmethod eval-m [] (+ (eval-m a) (eval-m b))))
                   (impl [e x] (main-body e) x
                     (defmethod run-main [args]
                       (call \"java.lang.String\" \"format\" \"%s:%d\"
                             (call \"clojure.lang.RT\" \"first\" args)
                             (eval-m e))))
                   (root-expr main [node args]
                     (run-main node args))")
            (spit src "(ns prog) (defmain (add 20 22))")
            (let [res (cli/run-cli ["--language-dir" (.getAbsolutePath lang-dir)
                                    (.getAbsolutePath src)
                                    "-o" (.getAbsolutePath out)])]
              ;; Verify compilation succeeds or inspect error
              (:err res) => nil
              (:exit-code res) => 0
              (let [{:keys [exit out err]} (run-jar (.getAbsolutePath out) "answer")]
                exit => 0
                (str/trim out) => "answer:42"
                err => "")))
          (finally
            (loader/delete-recursively! tmp)))))

```
## CLI Validation & Static Error Reporting

```clojure
(fact "CLI reports clear errors on missing flags or invalid source programs"
      (:exit-code (cli/run-cli ["-h"])) => 0
      (:exit-code (cli/run-cli ["-o" "/tmp/out.jar" "a.c0"])) => 1
      (:exit-code (cli/run-cli ["--language-dir" c0-lang-dir "a.c0"])) => 1
      (let [tmp (make-temp-dir "d0-jar-err-")]
        (try
          (let [bad-src (io/file tmp "bad.c0")
                out (io/file tmp "bad.jar")]
            (spit bad-src "int64 main([]string args) { bool x = 1; return 0; }")
            (let [res (cli/run-cli ["--language-dir" c0-lang-dir
                                    (.getAbsolutePath bad-src)
                                    "-o" (.getAbsolutePath out)])]
              (:exit-code res) => 1
              (some? (:err res)) => true
              (.exists out) => false))
          (finally
            (loader/delete-recursively! tmp))))

      ;; `main` without a `[]string` parameter is rejected statically
      (let [tmp (make-temp-dir "d0-jar-bad-main-")]
        (try
          (let [bad-src (io/file tmp "bad_main.c0")
                out (io/file tmp "bad_main.jar")]
            (spit bad-src "int64 main() { return 0; }")
            (let [res (cli/run-cli ["--language-dir" c0-lang-dir
                                    (.getAbsolutePath bad-src)
                                    "-o" (.getAbsolutePath out)])]
              (:exit-code res) => 1
              (some? (:err res)) => true
              (.exists out) => false))
          (finally
            (loader/delete-recursively! tmp)))))

```
## C0 CLI Arguments (`main([]string args)`) & Java Interop in Executable JARs

```clojure
(fact "passes CLI arguments as a native String[] to C0 main and interoperates with java_func & java_type"
      (let [tmp (make-temp-dir "d0-jar-cli-args-")]
        (try
          (let [interop (io/file tmp "jinterop.c0")
                app (io/file tmp "sum_args.c0")
                out (io/file tmp "sum_args.jar")]
            (spit interop
                  "java_type InputStream = java.io.InputStream;
                   java_func int64 parse_long(string) = java.lang.Long.parseLong;
                   java_func string arrays_to_str([]string) = java.util.Arrays.toString;
                   java_func InputStream empty_stream() = java.io.InputStream.nullInputStream;")
            (spit app
                  "import jinterop;
                   int64 main([]string args) {
                     uint64 i = 0;
                     int64 total = 0;
                     while (i < len(args)) {
                       total = total + parse_long(args[i]);
                       i = i + 1;
                     }
                     InputStream is = empty_stream();
                     if (is != null && arrays_to_str(args) == \"[10, 20, 12]\") {
                       return total;
                     }
                     return -1;
                   }")
            (let [res (cli/run-cli ["--language-dir" c0-lang-dir
                                    (.getAbsolutePath interop)
                                    (.getAbsolutePath app)
                                    "-o" (.getAbsolutePath out)])]
              (:err res) => nil
              (:exit-code res) => 0
              (let [{:keys [exit out err]} (run-jar (.getAbsolutePath out) "10" "20" "12")]
                exit => 0
                (str/trim out) => "42"
                err => "")))
          (finally
            (loader/delete-recursively! tmp))))

      ;; `void main([]string args)` prints no spurious return value
      (let [tmp (make-temp-dir "d0-jar-void-main-")]
        (try
          (let [src (io/file tmp "void_app.c0")
                out (io/file tmp "void_app.jar")]
            (spit src
                  "java_func void run_gc() = java.lang.System.gc;
                   void main([]string args) {
                     if (len(args) == 0) {
                       run_gc();
                     }
                   }")
            (let [res (cli/run-cli ["--language-dir" c0-lang-dir
                                    (.getAbsolutePath src)
                                    "-o" (.getAbsolutePath out)])]
              (:err res) => nil
              (:exit-code res) => 0
              (let [{:keys [exit out err]} (run-jar (.getAbsolutePath out))]
                exit => 0
                out => ""
                err => "")))
          (finally
            (loader/delete-recursively! tmp)))))

```
## AOT Compilation of D0 Lambdas (`Fn`, `fn`, `apply`) into Executable JARs

```clojure
(fact "AOT-compiles D0 Fn interfaces and reify lambdas into a standalone executable JAR"
      (let [tmp (make-temp-dir "d0-jar-lambda-")]
        (try
          (let [lang-dir (io/file tmp "lam-lang")
                src (io/file tmp "prog.lam")
                out (io/file tmp "prog.jar")]
            (.mkdirs lang-dir)
            (spit (io/file lang-dir "lang-conf.edn")
                  "{\"lam\" {:parser :edn
                             :root-refer-map :root-symbols
                             :root-symbols [defmain entry]
                             :root-namespace \"lam.core\"
                             :resolver :prefix-list
                             :relative-path-resolution :dots
                             :file-ext \"lam\"
                             :y0-modules [\"lam\"]
                             :d0-modules [\"lam\"]
                             :d0-entry {:code \"(ns d0_entry) (entry [:entry])\"
                                        :extract [:last 1]}
                             :reader :slurp
                             :decorate :true
                             :stylesheet [{}]}}")
            (spit (io/file lang-dir "lam.y0")
                  "(ns lam (:declare lam.core))
                   (all [x n] (main-val x n ! \"No defmain\"))
                   (all [n] (lam.core/defmain n) =>
                        (fact (main-val [:entry] n)))
                   (all [k] (lam.core/entry k) =>
                        (assert (exist [n] (main-val k n))))")
            (spit (io/file lang-dir "lam.d0")
                  "(ns lam (:declare lam.core))
                   (deftrait main-val [n]
                     (declmethod make-adder [Int64] (Fn [Int64] Int64))
                     (declmethod run-main [] Int64))
                   (impl [n x] (main-val n) x
                     (defmethod make-adder [k]
                       (fn [v] (+ v k)))
                     (defmethod run-main []
                       (let [add-n (make-adder x (literal n))]
                         (apply add-n 32))))
                   (root-expr main [node]
                     (run-main node))")
            (spit src "(ns prog) (defmain 10)")
            (let [res (cli/run-cli ["--language-dir" (.getAbsolutePath lang-dir)
                                    (.getAbsolutePath src)
                                    "-o" (.getAbsolutePath out)])]
              (:err res) => nil
              (:exit-code res) => 0
              (let [{:keys [exit out err]} (run-jar (.getAbsolutePath out))]
                exit => 0
                (str/trim out) => "42"
                err => "")))
          (finally
            (loader/delete-recursively! tmp)))))

(fact "AOT-compiles a C0 program using lambdas, closures, higher-order functions, and CLI args into an executable JAR"
      (let [tmp (make-temp-dir "d0-jar-c0-lambda-")]
        (try
          (let [src (io/file tmp "lambda_app.c0")
                out (io/file tmp "lambda_app.jar")]
            (spit src
                  "java_func int64 parse_long(string) = java.lang.Long.parseLong;

                   type IntOp = (int64) -> int64;

                   int64 apply_twice(IntOp f, int64 x) {
                     return f(f(x));
                   }

                   (int64) -> int64 make_adder(int64 k) {
                     return lambda(int64 x) {
                       return x + k;
                     };
                   }

                   int64 main([]string args) {
                     int64 base = parse_long(args[0]);
                     var step = parse_long(args[1]);
                     var adder = make_adder(step);
                     return apply_twice(adder, base);
                   }")
            (let [res (cli/run-cli ["--language-dir" c0-lang-dir
                                    (.getAbsolutePath src)
                                    "-o" (.getAbsolutePath out)])]
              (:err res) => nil
              (:exit-code res) => 0
              (let [{:keys [exit out err]} (run-jar (.getAbsolutePath out) "22" "10")]
                exit => 0
                (str/trim out) => "42"
                err => "")))
          (finally
            (loader/delete-recursively! tmp)))))

```
## Runtime Libraries (`:runtime-clj`, `:runtime-classes`, `:runtime-jars`) & `:stdlib-dirs`

```clojure
(defn- copy-c0-lang-with-overrides! [^File dest-dir c0-overrides]
  (.mkdirs dest-dir)
  (let [src-dir (io/file c0-lang-dir)
        conf (edn/read-string (slurp (io/file src-dir "lang-conf.edn")))
        conf' (-> conf
                  (update "c0" dissoc :runtime-clj :runtime-jars :runtime-classes :stdlib-dirs)
                  (update "c0" merge c0-overrides))]
    (spit (io/file dest-dir "lang-conf.edn") (pr-str conf'))
    (io/copy (io/file src-dir "c0.y0") (io/file dest-dir "c0.y0"))
    (io/copy (io/file src-dir "c0.d0") (io/file dest-dir "c0.d0"))
    dest-dir))

(defn- compile-java-to-dir! [^File java-src-file ^File out-classes-dir]
  (.mkdirs out-classes-dir)
  (let [jc (ToolProvider/getSystemJavaCompiler)
        rc (.run jc nil nil nil
                 (into-array String ["-d" (.getAbsolutePath out-classes-dir)
                                     (.getAbsolutePath java-src-file)]))]
    (when-not (zero? rc)
      (throw (ex-info "javac failed in test" {:file (.getAbsolutePath java-src-file) :rc rc})))))

(defn- jar-dir! [^File classes-dir ^File jar-file]
  (.mkdirs (.getParentFile jar-file))
  (let [root-path (.toPath classes-dir)]
    (with-open [jos (JarOutputStream. (FileOutputStream. jar-file))]
      (doseq [^File f (file-seq classes-dir)
              :when (.isFile f)]
        (let [rel (-> (.relativize root-path (.toPath f))
                      str
                      (str/replace File/separator "/"))]
          (.putNextEntry jos (JarEntry. rel))
          (with-open [is (io/input-stream f)]
            (io/copy is jos))
          (.closeEntry jos))))))

(fact "AOT-compiles native Clojure runtime namespaces (:runtime-clj) and resolves bundled :stdlib-dirs modules"
      (let [tmp (make-temp-dir "d0-jar-rt-clj-")]
        (try
          (let [lang-dir (copy-c0-lang-with-overrides!
                          (io/file tmp "c0-rt-lang")
                          {:runtime-clj ["runtime"]
                           :stdlib-dirs ["stdlib"]})
                fmt-clj (io/file lang-dir "runtime/c0rt/fmt.clj")
                io-clj (io/file lang-dir "runtime/c0rt/io.clj")
                std-fmt (io/file lang-dir "stdlib/std/fmt.c0")
                std-io (io/file lang-dir "stdlib/io.c0")
                app (io/file tmp "app.c0")
                out (io/file tmp "app.jar")]
            (.mkdirs (.getParentFile fmt-clj))
            (.mkdirs (.getParentFile std-fmt))
            (spit fmt-clj
                  "(ns c0rt.fmt)
                   (defn tag_msg ^String [^String prefix ^String msg]
                     (str \"[\" prefix \"] \" msg))")
            (spit io-clj
                  "(ns c0rt.io
                     (:require [c0rt.fmt :as fmt]))
                   (defn log_msg [^String prefix ^String msg]
                     (println (fmt/tag_msg prefix msg))
                     nil)
                   (defn add_scaled ^long [^long a ^long b]
                     (+ (* a 10) b))")
            (spit std-fmt
                  "java_func string tag_msg(string, string) = c0rt.fmt.tag_msg;")
            (spit std-io
                  "import std.fmt;
                   java_func void log_msg(string, string) = c0rt.io.log_msg;
                   java_func int64 add_scaled(int64, int64) = c0rt.io.add_scaled;
                   void log_cli(string msg) {
                     log_msg(\"INFO\", tag_msg(\"CLI\", msg));
                   }")
            (spit app
                  "import io;
                   int64 main([]string args) {
                     log_cli(args[0]);
                     return add_scaled(4, 2);
                   }")
            (let [res (cli/run-cli ["--language-dir" (.getAbsolutePath lang-dir)
                                    (.getAbsolutePath app)
                                    "-o" (.getAbsolutePath out)])]
              (:err res) => nil
              (:exit-code res) => 0
              (let [{:keys [exit out err]} (run-jar (.getAbsolutePath out) "hello")]
                exit => 0
                (str/trim out) => "[INFO] [CLI] hello\n42"
                err => "")))
          (finally
            (loader/delete-recursively! tmp)))))

(fact "bundles precompiled :runtime-classes and :runtime-jars (including varargs reflection) and works in a .zip pack"
      (let [tmp (make-temp-dir "d0-jar-rt-jvm-")]
        (try
          (let [lang-dir (copy-c0-lang-with-overrides!
                          (io/file tmp "c0-jvm-rt")
                          {:runtime-classes ["classes"]
                           :runtime-jars ["lib"]
                           :runtime-clj ["runtime"]
                           :stdlib-dirs ["stdlib"]})
                java-src-dir (io/file tmp "java-src")
                cls-java (io/file java-src-dir "myrt/ClsHelper.java")
                jar-java (io/file java-src-dir "myrt/JarHelper.java")
                jar-build-classes (io/file tmp "jar-build-classes")
                rt-classes-dir (io/file lang-dir "classes")
                rt-jar-file (io/file lang-dir "lib/helper.jar")
                rt-clj (io/file lang-dir "runtime/myrt/clj_rt.clj")
                std-rt (io/file lang-dir "stdlib/myrt_std.c0")
                zip-file (io/file tmp "c0-jvm-rt.zip")
                app (io/file tmp "app.c0")
                out (io/file tmp "app.jar")]
            (.mkdirs (.getParentFile cls-java))
            (spit cls-java
                  "package myrt;
                   public class ClsHelper {
                     public static long triple(long x) { return x * 3L; }
                   }")
            (spit jar-java
                  "package myrt;
                   public class JarHelper {
                     public static String joinAll(String sep, String... parts) {
                       return String.join(sep, parts);
                     }
                   }")
            (compile-java-to-dir! cls-java rt-classes-dir)
            (compile-java-to-dir! jar-java jar-build-classes)
            (jar-dir! jar-build-classes rt-jar-file)

            (.mkdirs (.getParentFile rt-clj))
            (spit rt-clj
                  "(ns myrt.clj_rt)
                   (defn wrap_result ^String [^String s ^long n]
                     (str s \"=\" n))")

            (.mkdirs (.getParentFile std-rt))
            (spit std-rt
                  "java_func int64 triple(int64) = myrt.ClsHelper.triple;
                   java_func string join2(string, string, string) = myrt.JarHelper.joinAll;
                   java_func string wrap_result(string, int64) = myrt.clj_rt.wrap_result;")

            (zip-dir! lang-dir zip-file)

            (spit app
                  "import myrt_std;
                   string main([]string args) {
                     string joined = join2(\"-\", args[0], args[1]);
                     return wrap_result(joined, triple(14));
                   }")
            (let [res (cli/run-cli ["--language-dir" (.getAbsolutePath zip-file)
                                    (.getAbsolutePath app)
                                    "-o" (.getAbsolutePath out)])]
              (:err res) => nil
              (:exit-code res) => 0
              (let [{:keys [exit out err]} (run-jar (.getAbsolutePath out) "a" "b")]
                exit => 0
                (str/trim out) => "a-b=42"
                err => "")))
          (finally
            (loader/delete-recursively! tmp)))))

(fact "reports clear errors for missing runtime/stdlib paths or reflection warnings in :runtime-clj"
      (let [tmp (make-temp-dir "d0-jar-rt-err-")]
        (try
          (let [missing-lang (copy-c0-lang-with-overrides!
                              (io/file tmp "missing-lang")
                              {:runtime-jars ["lib/does-not-exist.jar"]})
                warn-lang (copy-c0-lang-with-overrides!
                           (io/file tmp "warn-lang")
                           {:runtime-clj ["runtime"]})
                bad-clj (io/file warn-lang "runtime/badrt/core.clj")
                src (io/file tmp "app.c0")
                out (io/file tmp "app.jar")]
            (spit src "int64 main([]string args) { return 0; }")
            (let [res (cli/run-cli ["--language-dir" (.getAbsolutePath missing-lang)
                                    (.getAbsolutePath src)
                                    "-o" (.getAbsolutePath out)])]
              (:exit-code res) => 1
              (some? (:err res)) => true
              (.exists out) => false)

            (.mkdirs (.getParentFile bad-clj))
            (spit bad-clj
                  "(ns badrt.core)
                   (defn unhinted [s] (.length s))")
            (let [res (cli/run-cli ["--language-dir" (.getAbsolutePath warn-lang)
                                    (.getAbsolutePath src)
                                    "-o" (.getAbsolutePath out)])]
              (:exit-code res) => 1
              (some? (:err res)) => true
              (.exists out) => false))
          (finally
            (loader/delete-recursively! tmp)))))

(fact "built-in C0 io standard library provides println out of the box"
      (let [tmp (make-temp-dir "d0-jar-c0-io-")]
        (try
          (let [src (io/file tmp "greet.c0")
                out (io/file tmp "greet.jar")]
            (spit src
                  "import io;
                   void main([]string args) {
                     uint64 i = 0;
                     while (i < len(args)) {
                       println(args[i]);
                       i = i + 1;
                     }
                   }")
            (let [res (cli/run-cli ["--language-dir" c0-lang-dir
                                    (.getAbsolutePath src)
                                    "-o" (.getAbsolutePath out)])]
              (:err res) => nil
              (:exit-code res) => 0
              (let [{:keys [exit out err]} (run-jar (.getAbsolutePath out) "hello" "world")]
                exit => 0
                out => "hello\nworld\n"
                err => "")))
          (finally
            (loader/delete-recursively! tmp)))))

(fact "compiles scoped imports (m::func, m::Type), pointers, slices, ranges, and numeric casts into an executable JAR"
      (let [tmp (make-temp-dir "d0-jar-c0-scoped-")]
        (try
          (let [lib (io/file tmp "geom.c0")
                app (io/file tmp "app.c0")
                out (io/file tmp "app.jar")]
            (spit lib
                  "type Vec2 = struct { int64 x; int64 y; };
                   int64 sum_vec(*Vec2 v) {
                     return v.x + v.y;
                   }")
            (spit app
                  "import g = geom;
                   import myio = io;
                   int64 main([]string args) {
                     [4]int64 a = {1, 10, 20, 100};
                     []int64 mid = a[1:3];
                     g::Vec2 v = { mid[0], mid[1] };
                     int64 extra = int64{12.9};
                     myio::println(args[0]);
                     return g::sum_vec(&v) + extra;
                   }")
            (let [res (cli/run-cli ["--language-dir" c0-lang-dir
                                    (.getAbsolutePath lib)
                                    (.getAbsolutePath app)
                                    "-o" (.getAbsolutePath out)])]
              (:err res) => nil
              (:exit-code res) => 0
              (let [{:keys [exit out err]} (run-jar (.getAbsolutePath out) "ok")]
                exit => 0
                out => "ok\n42\n"
                err => "")))
          (finally
            (loader/delete-recursively! tmp)))))

(fact "built-in C0 math standard library wraps java.lang.Math cleanly without reflection"
      (let [tmp (make-temp-dir "d0-jar-c0-math-")]
        (try
          (let [src (io/file tmp "math_app.c0")
                out (io/file tmp "math_app.jar")]
            (spit src
                  "import math;
                   int64 main([]string args) {
                     float64 h = hypot(3, 4);
                     float64 p = pow(2, 5);
                     float64 s = sqrt(16);
                     int64 r = round(fabs(-3.6));
                     float64 trig = sin(pi() / 2.0) + cos(0.0);
                     int64 m = max(abs(-5), min(10, 2));
                     int64 fd = floor_div(-7, 2);
                     if (h == 5.0 && trig == 2.0 && fd == -4 && floor(log10(1000.0)) == 3.0) {
                       return int64{p} + int64{s} + r + m - 3;
                     }
                     return 0;
                   }")
            (let [res (cli/run-cli ["--language-dir" c0-lang-dir
                                    (.getAbsolutePath src)
                                    "-o" (.getAbsolutePath out)])]
              (:err res) => nil
              (:exit-code res) => 0
              (let [{:keys [exit out err]} (run-jar (.getAbsolutePath out))]
                exit => 0
                (str/trim out) => "42"
                err => "")))
          (finally
            (loader/delete-recursively! tmp)))))
```

