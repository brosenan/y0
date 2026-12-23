(ns d0.neutrino-cli-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [d0.llvm.cli :as cli]
            [d0.llvm.toolchain :as tc]
            [midje.sweet :refer [fact facts => truthy]]))

(facts "Neutrino CLI compiler driver"
  (fact "prints help with exit 0"
    (let [r (cli/run-cli ["--help"])]
      (:exit r) => 0
      (str/includes? (:out r) "Neutrino-to-LLVM") => true))

  (fact "compiles standalone .neut file to native binary for both run_asserts and run_main, plus --emit-ll and --sanitize"
    (let [tmp-dir (java.nio.file.Files/createTempDirectory
                   "neut-cli-test-"
                   (into-array java.nio.file.attribute.FileAttribute []))
          dir-f (.toFile tmp-dir)
          src-f (io/file dir-f "greeter.neut")
          asserts-bin (io/file dir-f "greeter_asserts")
          main-bin (io/file dir-f "greeter_main")]
      (try
        (spit src-f
              "declare fact_iter(int64, int64) -> int64;
               fn fact_iter(n, acc) = if n <= 1 { acc } else { fact_iter(n - 1, acc * n) };
               assert fact_iter(6, 1) == 720;

               declare main(io) -> io;
               fn main(w) = let << {
                   (w1, _) = io_print(w, \"Hi!\");
                   (w2, res) = io_input(w1);
                   case res {
                       ok(s) => let << {
                           (w3, _) = io_print(w2, \"Echo: \" + s);
                           w3
                       };
                       error(_) => w2;
                   }
               };")
        ;; 1. --emit-ll
        (let [r-ll (cli/run-cli ["--emit-ll" (.getAbsolutePath src-f)])]
          (:exit r-ll) => 0
          (str/includes? (:out r-ll) "define i64 @fn_run_asserts()") => true)
        ;; 2. --entry run_asserts -o <bin> --sanitize
        (let [r-build (cli/run-cli ["-o" (.getAbsolutePath asserts-bin)
                                    "--entry" "run_asserts"
                                    "--sanitize"
                                    (.getAbsolutePath src-f)])]
          (:exit r-build) => 0
          (.exists asserts-bin) => true
          (:exit (tc/exec-binary (.getAbsolutePath asserts-bin))) => 0)
        ;; 3. --entry run_main -o <bin> -O2 (slab) + execute with stdin
        (let [r-build (cli/run-cli ["-o" (.getAbsolutePath main-bin)
                                    "--entry" "run_main"
                                    "-O" "O2"
                                    "--allocator" "slab"
                                    (.getAbsolutePath src-f)])
              r-exec (tc/exec-binary (.getAbsolutePath main-bin) "Neutrino CLI\n")]
          (:exit r-build) => 0
          (:exit r-exec) => 0
          (:out r-exec) => "Hi!\nEcho: Neutrino CLI\n")
        (finally
          (doseq [f [asserts-bin main-bin src-f dir-f]]
            (when (.exists f) (.delete f))))))))
