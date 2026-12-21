```clojure
(ns y0lsp.y0-lang-lsp-test
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [lsp4clj.server :as server]
   [midje.sweet :refer [=> fact truthy]]
   [y0.config :refer [lang-config-spec]]
   [y0.status :refer [ok]]
   [y0lsp.addon-utils :as addon-utils]
   [y0lsp.all-addons]
   [y0lsp.initializer :refer [initialize-context]]
   [y0lsp.initializer-test :refer [read-lang-config]]
   [y0lsp.location-utils :refer [to-lsp-pos]]
   [y0lsp.tree-index-test :refer [extract-marker]]
   [y0lsp.workspace :refer [add-module eval-with-deps]]))

(defn- y0-lsp-test []
  (let [notif-handlers (atom {})
        y0-test-dir (-> "y0_test/" io/resource io/file)
        ctx (-> (initialize-context
                 (read-lang-config)
                 [y0-test-dir]
                 (for [n ["init" "find-def" "highlight" "hover" "sem-tokens" "diag"]]
                   (get @addon-utils/addons n)))
                (update-in [:lang-map "y0-lang"]
                           assoc :resolve (fn [mod-name]
                                            (ok (str "/virtual/" mod-name ".y0"))))
                (assoc :notify (fn [method params]
                                 (when (contains? @notif-handlers method)
                                   ((get @notif-handlers method) params)))))
        ;; Re-bind workspace loader with updated lang-map
        ctx (assoc ctx :ws (atom (y0lsp.workspace/new-workspace
                                  (y0lsp.initializer/module-loader ctx)
                                  (y0lsp.initializer/module-evaluator y0.rules/apply-statements))))
        add-y0 (fn [path text]
                 (swap! (:ws ctx) add-module {:path path
                                              :text text
                                              :is-open true})
                 (swap! (:ws ctx) eval-with-deps path)
                 (-> @(:ws ctx) :ms (get path)))]
    {:send (fn [name req] (server/receive-request name ctx req))
     :add-y0 add-y0
     :add-y0-with-pos (fn [path text]
                        (let [[text pos] (extract-marker text "$")]
                          (add-y0 path text)
                          {:text-document {:uri (str "file://" path)}
                           :position (to-lsp-pos pos)}))}))

(fact "y0lsp analyzes open .y0 files with y0-lang (diagnostics, hover, semantic tokens)"
      (let [{:keys [send add-y0 add-y0-with-pos]} (y0-lsp-test)]
        ;; Initialize client capabilities for hover markdown and semantic tokens
        (send "initialize"
              {:capabilities {:text-document
                              {:hover {:content-format ["markdown" "plaintext"]}
                               :semantic-tokens {:token-types ["typeParameter" "enumMember" "function" "keyword"]}}}})
        ;; Valid module has no semantic errors
        (let [m (add-y0 "/virtual/ok.y0"
                        "(ns ok)\n(all [x] (bit x ! x \"is not a bit\"))\n(fact (bit 0))\n(fact (bit plain-sym))\n(assert (bit 0))")]
          (:lang m) => "y0-lang"
          @(:semantic-errs m) => nil)
        ;; Invalid module reports a semantic error
        (let [m (add-y0 "/virtual/bad.y0"
                        "(ns bad)\n(assert (undef 1))")]
          (:lang m) => "y0-lang"
          (count @(:semantic-errs m)) => 1)
        ;; Semantic tokens highlight bound vars as typeParameter (index 0) and
        ;; leave plain unbound symbols (like plain-sym) without a bound-var token
        (let [res (send "textDocument/semanticTokens/full"
                        {:text-document {:uri "file:///virtual/ok.y0"}})
              triples (partition 5 (:data res))
              token-types (map #(nth % 3) triples)]
          (seq (:data res)) => truthy
          ;; Line 1 has bound var `x` (type 0) 3 times + predicate `bit` (type 2);
          ;; plain-sym on line 3 is NOT tokenized as typeParameter
          (count (filter #(= 0 %) token-types)) => 3)
        ;; Hover on predicate call shows arity
        (let [pos (add-y0-with-pos "/virtual/hov.y0"
                                   "(ns hov)\n(all [x] (bit x))\n(assert ($bit 0))")]
          (-> (send "textDocument/hover" pos) :contents first) => #(str/includes? % "**Predicate** of arity 1"))))

(fact "y0lsp supports go-to-definition and document highlights for variables, meta-vars, and predicates"
      (let [{:keys [send add-y0-with-pos]} (y0-lsp-test)]
        ;; Variable go-to-definition jumps to binding vector entry (respecting shadowing)
        (let [pos (add-y0-with-pos "/virtual/vars.y0"
                                   "(ns vars)\n(all [x]\n     (p x) <-\n     (exist [x]\n            (= $x 1)))")
              def-loc (send "textDocument/definition" pos)
              hl (send "textDocument/documentHighlight" pos)]
          ;; Should jump to line 3 (exist [x]), NOT line 1 (all [x])
          (-> def-loc :range :start :line) => 3
          ;; Should highlight inner binding (line 3) and inner usage (line 4), not outer x
          (set (map #(-> % :range :start :line) hl)) => #{3 4})

        ;; Predicate go-to-definition jumps to the base rule definition
        (let [pos (add-y0-with-pos "/virtual/preds.y0"
                                   "(ns preds)\n(all [x] (foo x))\n(fact (foo 1))\n(assert ($foo 1))")
              def-loc (send "textDocument/definition" pos)
              hl (send "textDocument/documentHighlight" pos)]
          (-> def-loc :range :start :line) => 1
          ;; Highlights base rule (line 1), specific rule (line 2), and assertion call (line 3)
          (set (map #(-> % :range :start :line) hl)) => #{1 2 3})

        ;; Meta-variable go-to-definition jumps to with-meta binding
        (let [pos (add-y0-with-pos "/virtual/meta.y0"
                                   "(ns meta)\n(all [x]\n     (defx x) =>\n     (with-meta [mv x]\n       (assert (= $mv 1))))")
              def-loc (send "textDocument/definition" pos)]
          (-> def-loc :range :start :line) => 3)))
```

