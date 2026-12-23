* [Validating $y_0$ Programs Using `y0.y0`](#validating-$y_0$-programs-using-`y0.y0`)
  * [Real-World-Language-Definitions-and Self-Hosting](#real-world-language-definitions-and-self-hosting)
  * [Predicate Dispatch, Ordering, and Scoping Checks](#predicate-dispatch,-ordering,-and-scoping checks)
```clojure
(ns y0.y0-self-test
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [edamame.core :refer [parse-string-all]]
   [midje.sweet :refer [=> fact]]
   [y0.builtins :refer [add-builtins]]
   [y0.config :refer [*y0-path* language-map-from-config]]
   [y0.explanation :refer [explanation-to-str]]
   [y0.polyglot-loader :refer [eval-mstore load-with-deps]]
   [y0.rules :refer [*skip-recoverable-assertions* apply-statements]]
   [y0.status :refer [let-s ok ok?]]))

```
# Validating $y_0$ Programs Using `y0.y0`
This test suite loads `y0_test/y0.y0` via the `"y0-lang"` configuration in
`lang-conf.edn` and validates real-world $y_0$ language definitions—including
`c0.y0`, `d0.y0`, `neutrino.y0`, `y0.y0` itself (self-hosting), and standalone tutorial
modules—as well as targeted positive and negative test cases.

```clojure
(defn- make-lang-map [y0-dirs]
  (let [conf (-> (io/file "lang-conf.edn") slurp parse-string-all first)]
    (binding [*y0-path* y0-dirs]
      (language-map-from-config conf))))

(defn- check-y0-file
  "Validate the `.y0` file at `file-path` using `y0.y0` under `\"y0-lang\"`.
  Returns `:ok` on success or `{:err <string>}` on failure."
  [file-path]
  (let [abs-path (.getAbsolutePath (io/file file-path))
        parent-dir (.getParent (io/file abs-path))
        y0-test-dir (.getAbsolutePath (io/file "y0_test"))
        lang-map (make-lang-map [y0-test-dir])
        lang-map (assoc-in lang-map ["y0-lang" :resolve]
                           (fn [mod-name]
                             (let [rel (str (str/replace mod-name "." "/") ".y0")
                                   cand (io/file parent-dir rel)]
                               (if (.exists cand)
                                 (ok (.getAbsolutePath cand))
                                 {:err ["Could not find module" mod-name]}))))
        status (let-s [mstore (load-with-deps [{:lang "y0-lang"
                                                :path abs-path}]
                                              lang-map)
                       ps (ok (add-builtins {}))]
                      (eval-mstore mstore
                                   (fn [ps statements is-main]
                                     (binding [*skip-recoverable-assertions* (not is-main)]
                                       (apply-statements statements ps {})))
                                   ps))]
    (if (ok? status)
      :ok
      {:err (explanation-to-str (:err status))})))

(defn- check-y0-str
  "Validate an inline `.y0` snippet using `y0.y0` under `\"y0-lang\"`."
  [code]
  (let [y0-test-dir (.getAbsolutePath (io/file "y0_test"))
        lang-map (make-lang-map [y0-test-dir])
        lang-map (update lang-map "y0-lang"
                         #(assoc % :resolve (fn [n] (ok n))))
        status (let-s [mstore (load-with-deps [{:lang "y0-lang"
                                                :path "example"
                                                :text code}]
                                              lang-map)
                       ps (ok (add-builtins {}))]
                      (eval-mstore mstore
                                   (fn [ps statements is-main]
                                     (binding [*skip-recoverable-assertions* (not is-main)]
                                       (apply-statements statements ps {})))
                                   ps))]
    (if (ok? status)
      :ok
      {:err (explanation-to-str (:err status))})))

(defn- err-contains? [code substr]
  (let [res (check-y0-str code)]
    (and (map? res)
         (string? (:err res))
         (str/includes? (:err res) substr))))

```
## Real-World Language Definitions and Self-Hosting

```clojure
(fact "c0.y0 passes validation against y0.y0"
      (check-y0-file "y0_test/c0.y0") => :ok)

(fact "d0.y0 passes validation against y0.y0"
      (check-y0-file "d0/d0.y0") => :ok)

(fact "neutrino.y0 passes validation against y0.y0"
      (check-y0-file "y0_test/neutrino.y0") => :ok)

(fact "y0.y0 passes self-hosting validation against itself"
      (let [y0-test-dir (.getAbsolutePath (io/file "y0_test"))
            lang-map (make-lang-map [y0-test-dir])
            ;; Use a distinct virtual module path so mstore loads both meta-y0.y0
            ;; (under "y0") and object-y0.y0 (under "y0-lang").
            lang-map (assoc-in lang-map ["y0-lang" :resolve]
                               (fn [n] (ok (str "self:" n))))
            status (let-s [mstore (load-with-deps [{:lang "y0-lang"
                                                    :path "self:y0"
                                                    :text (slurp "y0_test/y0.y0")}]
                                                  lang-map)
                           ps (ok (add-builtins {}))]
                          (eval-mstore mstore
                                       (fn [ps statements is-main]
                                         (binding [*skip-recoverable-assertions* (not is-main)]
                                           (apply-statements statements ps {})))
                                       ps))]
        (if (ok? status)
          :ok
          {:err (explanation-to-str (:err status))})) => :ok)

(fact "standalone tutorial .y0 modules pass validation against y0.y0"
      (check-y0-file "y0_test/hello.y0") => :ok
      (check-y0-file "y0_test/builtins.y0") => :ok
      (check-y0-file "y0_test/conditions.y0") => :ok
      (check-y0-file "y0_test/util.y0") => :ok)

```
## Predicate Dispatch, Ordering, and Scoping Checks

```clojure
(fact "predicate dispatch rules are enforced"
      (err-contains? "(ns example) (fact (foo 1))"
                     "without first defining a base rule") => true
      (err-contains? "(ns example) (fact (flag))"
                     "requires at least one argument") => true
      (check-y0-str "(ns example) (fact (flag?)) (assert (flag?))") => :ok
      (err-contains? "(ns example) (all [x] (walk x)) (fact (walk ())) (all [h t] (walk (h & t)))"
                     "must be defined before rule") => true
      (err-contains? "(ns example) (all [x] (c x)) (fact (c :a)) (fact (c :a))"
                     "conflicts with a previous rule") => true
      (err-contains? "(ns example) (all [x] (e x)) (all [r] (e (f & r))) (all [a b] (e (a b)))"
                     "ambiguous generalizations") => true)

(fact "syntax, built-ins, explanations, and statements are checked"
      (err-contains? "(ns example) (all [x] (f x) -> (g x))"
                     "Invalid rule operator") => true
      (err-contains? "(ns example) (all [x] (f x)) (all [x] (f (x &)))"
                     "& must be followed by a single element") => true
      (err-contains? "(ns example) (all [exist] (f exist))"
                     "Cannot bind reserved y0 keyword") => true
      (err-contains? "(ns example) (all [x y] (= x y))"
                     "Cannot redefine built-in predicate") => true
      (err-contains? "(ns example) (all [p x] (p x))"
                     "cannot be a free variable bound by the same rule") => true
      (err-contains? "(ns example) (assert (= 1 2 3))"
                     "expects 2 arguments, but 3 were given") => true
      (err-contains? "(ns example) (assert (inspect 1 :nope))"
                     "is not a valid inspect kind") => true
      (err-contains? "(ns example) (assert (undef 1))"
                     "Undefined predicate") => true
      (err-contains? "(ns example) (all [x] (f x)) (all [x] (g x) <- (f !?))"
                     "!? can only be used inside a why-not explanation") => true
      (err-contains? "(ns example) (all [x] (f x)) (assert (f ?))"
                     "? can only be used inside a rule where a subject is in scope") => true
      (err-contains? "(ns example) (unknown-stmt 1 2)"
                     "No rules are defined to translate statement") => true
      (err-contains? "(ns example) (with-meta [$x] (assert (= 1 1)))"
                     "even number of elements") => true
      (err-contains? "(ns example) (? a b)"
                     "? debug statement takes 0 or 1 argument") => true
      (err-contains? "(ns example) (all [x] (p x)) (all [x] (def-p x) => (fact (p x)))"
                     "defined dynamically without an on-conflict handler") => true
      (err-contains? "(ns example) (all [x] (p x)) (all [x] (q x) <- (given (fact (p x)) (p x)))"
                     "defined dynamically without an on-conflict handler") => true
      (err-contains? "(ns example) (all [x] (p x ! ?prev))"
                     "?prev can only be used inside an on-conflict explanation") => true
      (check-y0-str "(ns example) (all [x] (p x)) (on-conflict [x] (p x) ! \"Dup\" x \"prev:\" ?prev) (all [x] (def-p x) => (fact (p x)))") => :ok
      (err-contains? "(ns example) (all [frame] (f frame))"
                     "Cannot bind reserved y0 keyword") => true
      (err-contains? "(ns example) (all [x] (p x)) (all [x] (q x) <- (frame (given (fact (p x)) (p x))))"
                     "defined dynamically without an on-conflict handler") => true
      (check-y0-str "(ns example) (all [x] (p x)) (on-conflict [x] (p x) ! \"Dup\" x) (all [x] (q x) <- (frame (given (fact (p x)) (p x)))) (assert (frame (q 1)))") => :ok)
```

