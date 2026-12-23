(ns d0.llvm-test
  (:require [clojure.string :as str]
            [d0.compile-time :as ct]
            [d0.compiler :as compiler]
            [d0.d0-spec-analyzer :refer [analyze-d0 analyze-c0]]
            [d0.llvm.codegen :as codegen]
            [d0.llvm.toolchain :as tc]
            [midje.sweet :refer [fact facts => contains truthy]]))

(defn- run-both
  "Run `forms` under both the default `-O2` slab allocator and ASan/LSan
  (`:sanitize? true`), asserting identical clean output and exit code 0."
  [forms opts]
  (let [r-slab (tc/compile-and-exec forms (assoc opts :allocator :slab :sanitize? false :opt "O2"))
        r-asan (tc/compile-and-exec forms (assoc opts :sanitize? true :opt "O1"))]
    (when-not (zero? (:exit r-slab))
      (throw (ex-info (str "Slab run failed: " (:err r-slab)) r-slab)))
    (when-not (zero? (:exit r-asan))
      (throw (ex-info (str "ASan/LSan run failed: " (:err r-asan)) r-asan)))
    (when-not (= (:out r-slab) (:out r-asan))
      (throw (ex-info (str "Slab vs ASan output mismatch: " (pr-str (:out r-slab))
                           " vs " (pr-str (:out r-asan)))
                      {:slab r-slab :asan r-asan})))
    (str/trim (:out r-asan))))

(facts "d0.llvm: primitives, arithmetic, booleans, and control flow"
  (fact "integer arithmetic, unary negation, min/max, rem"
    (let [forms ['(defn ^long main-fn []
                    (let [a (+ 10 20 5)
                          b (- a 3)
                          c (* (- 2) b)
                          d (rem (+ c 100) 7)]
                      (+ (max d 10) (min 3 9))))]]
      (run-both forms {:entry-fn 'main-fn :print-result? true}) => "13"))

  (fact "floating-point arithmetic and comparisons"
    (let [forms ['(defn ^double main-fn []
                    (let [x (+ 1.5 2.25)
                          y (* x 2.0)]
                      (if (> y 7.0)
                        (- y 0.5)
                        0.0)))]]
      (run-both forms {:entry-fn 'main-fn :print-result? true}) => "7"))

  (fact "short-circuit and/or/not"
    (let [forms ['(defn boom [^long x]
                    (llvm/assert_true false x)
                    true)
                 '(defn ^{:d0/type :bool} main-fn []
                    (and (not false)
                         (or true (boom 1))
                         (not (and false (boom 2)))))]]
      (run-both forms {:entry-fn 'main-fn :print-result? true}) => "true")))

(facts "d0.llvm: defrecord, heap allocation, field access, and explicit free"
  (fact "allocates, reads, and frees nested records with zero leaks under ASan/LSan"
    (let [forms ['(defrecord Point [^{:d0/type :i64} x ^{:d0/type :i64} y])
                 '(defrecord Segment [^{:d0/type [:record Point]} a
                                      ^{:d0/type [:record Point]} b])
                 '(defn ^long main-fn []
                    (let [p1 (new Point 3 4)
                          p2 (new Point 10 20)
                          seg (new Segment p1 p2)
                          qa (.a seg)
                          qb (.b seg)
                          sum (+ (.x qa) (.y qa) (.x qb) (.y qb))]
                      (do
                        (llvm/free seg)
                        (llvm/free qa)
                        (llvm/free qb)
                        sum)))]]
      (run-both forms {:entry-fn 'main-fn :print-result? true}) => "37"))

  (fact "LeakSanitizer detects an intentional missing free"
    (let [forms ['(defrecord Box [^{:d0/type :i64} v])
                 '(defn ^long main-fn []
                    (let [b (new Box 42)]
                      (.v b)))]
          res (tc/compile-and-exec forms {:entry-fn 'main-fn
                                          :print-result? true
                                          :sanitize? true})]
      (not= 0 (:exit res)) => true
      (:err res) => (contains "LeakSanitizer"))))

(facts "d0.llvm: recur loops and mutual recursion"
  (fact "1,000,000-iteration recur loop runs in O(1) stack with rapid alloc/free"
    (let [forms ['(defrecord Pair [^{:d0/type :i64} k ^{:d0/type :i64} v])
                 '(defn ^long loop-fn [^long n ^long acc]
                    (if (<= n 0)
                      acc
                      (let [p (new Pair n acc)
                            next-acc (+ (.v p) (.k p))]
                        (do
                          (llvm/free p)
                          (recur (- n 1) next-acc)))))
                 '(defn ^long main-fn []
                    (loop-fn 1000000 0))]]
      (run-both forms {:entry-fn 'main-fn :print-result? true}) => "500000500000"))

  (fact "mutual recursion works cleanly"
    (let [forms ['(declare is-odd)
                 '(defn ^{:d0/type :bool} is-even [^long n]
                    (if (= n 0) true (is-odd (- n 1))))
                 '(defn ^{:d0/type :bool} is-odd [^long n]
                    (if (= n 0) false (is-even (- n 1))))
                 '(defn ^{:d0/type :bool} main-fn []
                    (and (is-even 42) (is-odd 41) (not (is-even 17))))]]
      (run-both forms {:entry-fn 'main-fn :print-result? true}) => "true")))

(facts "d0.llvm: tagged unions, global sentinels, and &/* borrowing"
  (fact "tagged list with global nil sentinel sums and frees every cons node"
    (let [forms ['(defrecord Cons [^{:d0/type :i64} _tag
                                   ^{:d0/type :i64} head
                                   ^{:d0/type :ptr} tail])
                 '(defn ^{:d0/type :ptr} make-list [^long n ^{:d0/type :ptr} acc]
                    (if (<= n 0)
                      acc
                      (recur (- n 1) (llvm/as_ptr (new Cons 1 n acc)))))
                 '(defn ^long sum-and-free [^{:d0/type :ptr} xs ^long acc]
                    (if (= (llvm/load_tag xs) 0)
                      acc
                      (let [node ^{:d0/type [:record Cons]} (llvm/as_ptr xs)
                            h (.head node)
                            t (.tail node)]
                        (do
                          (llvm/free node)
                          (recur t (+ acc h))))))
                 '(defn ^long main-fn []
                    (let [xs (make-list 100 (llvm/sentinel 0))]
                      (sum-and-free xs 0)))]]
      (run-both forms {:entry-fn 'main-fn :print-result? true}) => "5050"))

  (fact "borrowing via field_addr and box_i64 inside a recur loop"
    (let [forms ['(defrecord Pair [^{:d0/type :i64} a ^{:d0/type :i64} b])
                 '(defn ^long add-refs [^{:d0/type :ptr} p1 ^{:d0/type :ptr} p2]
                    (+ (llvm/deref_i64 p1) (llvm/deref_i64 p2)))
                 '(defn ^long loop-borrow [^long n ^long acc]
                    (if (<= n 0)
                      acc
                      (let [pr (new Pair n 2)
                            ra (llvm/field_addr pr "a")
                            rb (llvm/box_i64 (.b pr))
                            s (add-refs ra rb)]
                        (do
                          (llvm/free pr)
                          (recur (- n 1) (+ acc s))))))
                 '(defn ^long main-fn []
                    (loop-borrow 10000 0))]]
      (run-both forms {:entry-fn 'main-fn :print-result? true}) => "50025000")))

(facts "d0.llvm: strings and stdin/stdout I/O"
  (fact "string literals, concat, eq, len, and print with zero leaks"
    (let [forms ['(defn ^{:d0/type :bool} main-fn []
                    (let [a "hello, "
                          b "neutrino!"
                          c (llvm/str_concat a b)
                          n (llvm/str_len c)
                          exp "hello, neutrino!"
                          ok? (and (= n 16) (llvm/str_eq c exp))]
                      (do
                        (llvm/str_free c)
                        (llvm/str_free exp)
                        ok?)))]]
      (run-both forms {:entry-fn 'main-fn :print-result? true}) => "true"))

  (fact "stdin input_str and stdout print_str with EOF handling"
    (let [forms ['(defn ^long main-fn []
                    (let [line (llvm/input_str)]
                      (if (llvm/is_null line)
                        0
                        (let [prefix "Hi "
                              msg (llvm/str_concat prefix line)]
                          (do
                            (llvm/print_str msg)
                            (recur))))))]
          res (tc/compile-and-exec forms {:entry-fn 'main-fn
                                          :sanitize? true
                                          :stdin "Alice\nBob\n"})]
      (:exit res) => 0
      (:out res) => "Hi Alice\nHi Bob\n")))

(facts "d0.llvm: end-to-end compilation from D0 with *emit-d0-types* true"
  (fact "compiles a D0 program with structs and llvm/free directly to native machine code"
    (let [d0-code "(ns test-llvm-d0)
                   (root-expr \"test\" [node]
                     (let [p (new (struct \"x\" Int64 \"y\" Int64) 19 23)
                           s (+ (get p \"x\") (get p \"y\"))
                           _ (call \"llvm\" \"free\" p)]
                       s))"
          d0-res (analyze-d0 d0-code)
          c0-res (analyze-c0 "int64 test() { return 0; }")
          [c0-ps tree] (:ok c0-res)
          compiled (binding [ct/*emit-d0-types* true
                             ct/*intrinsic-return-types* codegen/default-intrinsic-return-types]
                     (compiler/compile tree c0-ps (:ok d0-res) "test"))]
      (:ok compiled) => truthy
      (run-both (:ok compiled) {:entry-fn 'test :print-result? true}) => "42")))
