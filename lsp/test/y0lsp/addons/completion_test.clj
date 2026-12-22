(ns y0lsp.addons.completion-test
  (:require
   [clojure.java.io :as io]
   [edamame.core :refer [parse-string-all]]
   [lsp4clj.server :as server]
   [midje.sweet :refer [=> fact]]
   [y0.status :refer [ok]]
   [y0lsp.addon-utils :as addon-utils]
   [y0lsp.addons.completion :refer :all]
   [y0lsp.all-addons]
   [y0lsp.completion :refer [inject-caret line-col->offset]]
   [y0lsp.initializer :refer [initialize-context module-evaluator module-loader]]
   [y0lsp.initializer-test :refer [addon-test read-lang-config]]
   [y0lsp.location-utils :refer [to-lsp-pos]]
   [y0lsp.tree-index-test :refer [extract-marker]]
   [y0lsp.workspace :as workspace]))

;; # Autocomplete

;; The LSP
;; [Completion request](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_completion)
;; asks the language server for valid completions at a given cursor position.

;; In `y0lsp`, autocomplete is derived directly from the language's `$y_0$`
;; semantic definition and is enabled by default for all languages using
;; `y0lsp.initializer/default-caret-identifier`. A language can optionally
;; override `:caret-identifier` (or set it to `nil` to disable autocomplete)
;; and configure `:completion-trigger-characters` in `lang-conf.edn`.

;; When a `textDocument/completion` request arrives:
;; 1. The server injects `:caret-identifier` into the document text at the
;;    cursor position.
;; 2. It parses and evaluates the modified document on an immutable snapshot of
;;    the workspace with `y0.rules/*on-goal-failure*` bound.
;; 3. If parsing succeeds and analysis fails on goals or translation rules whose
;;    subject involves `:caret-identifier`, it inspects each failing predicate's
;;    definition (`pd`) in the `ps` active at that failure point, filtering by
;;    key shape, rejecting-rule metadata, namespace/`refer-map` visibility, and
;;    the prefix before the caret.

;; ## Caret Injection Helpers

;; `line-col->offset` converts 0-based LSP `{:line :character}` coordinates into
;; a character index, clamping to the end of the line (before `\r` or `\n`) or
;; end of text. `inject-caret` inserts the placeholder at that offset.
(fact
 (line-col->offset "abc\ndef" {:line 0 :character 0}) => 0
 (line-col->offset "abc\ndef" {:line 0 :character 2}) => 2
 (line-col->offset "abc\ndef" {:line 0 :character 99}) => 3
 (line-col->offset "abc\r\ndef" {:line 0 :character 99}) => 3
 (line-col->offset "abc\ndef" {:line 1 :character 2}) => 6
 (inject-caret "p." {:line 0 :character 2} "__CARET__") => "p.__CARET__"
 (inject-caret "foobar" {:line 0 :character 3} "__CARET__") => "foo__CARET__bar"
 (inject-caret "void main() { f }" {:line 0 :character 15} "__CARET__" "();") => "void main() { f__CARET__(); }"
 (inject-caret "" {:line 0 :character 0} "__CARET__") => "__CARET__")

;; ## Capabilities

;; `completion` advertises `:completion-provider` in the server capabilities,
;; including any `:completion-trigger-characters` declared by languages that
;; configure `:caret-identifier`.
(fact
 (let [{:keys [send shutdown]} (addon-test "init" "completion")
       init-resp (send "initialize" {})]
   (-> init-resp :capabilities :completion-provider :trigger-characters set) => #{"." ":" "/"}
   (shutdown)))

;; Setting `:caret-identifier` to `nil` explicitly disables autocomplete for
;; that language, returning an empty vector.
(fact
 (let [{:keys [send add-module-with-pos shutdown]}
       (addon-test #(update-in % [:config "c0"] assoc :caret-identifier nil)
                   "init" "completion")
       pos (add-module-with-pos "/path/to/no_caret.c0"
                                "void main() { int64 alpha = 1; int64 x = a$; }")]
   (send "initialize" {})
   (send "textDocument/completion" pos) => []
   (shutdown)))

;; ## Helper for Inspecting Labels

(defn- labels [items]
  (mapv :label items))

;; ## Autocomplete in $c_0$

;; ### Local Variables, Parameters, and Prefix Handling

;; Typing in an expression position suggests in-scope variables and parameters
;; matching the prefix before the cursor—whether the prefix is empty, partial,
;; already a complete identifier, or in the middle of an existing identifier.
(fact
 (let [{:keys [send add-module-with-pos shutdown]} (addon-test "init" "completion")]
   (send "initialize" {})
   ;; Empty prefix after `=` suggests in-scope variables (from suffix `""`) and
   ;; callable functions (from suffix `"()"`)
   (let [pos (add-module-with-pos "/path/to/v1.c0"
                                  "void main(int64 arg_a) { int64 foo = 1; int64 bar = $; }")
         res (send "textDocument/completion" pos)]
     (labels res) => ["arg_a" "foo" "main()"]
     ;; Kind 6 is Variable (.typeof), Kind 3 is Function (.function)
     (mapv :kind res) => [6 6 3]
     (:text-edit (first res)) => {:range {:start {:line 0 :character 52}
                                          :end {:line 0 :character 52}}
                                  :new-text "arg_a"})
   ;; Partial prefix
   (let [pos (add-module-with-pos "/path/to/v2.c0"
                                  "void main() { int64 foo = 1; int64 foobar = 2; int64 bar = 3; int64 x = fo$; }")
         res (send "textDocument/completion" pos)]
     (labels res) => ["foo" "foobar"]
     (:text-edit (first res)) => {:range {:start {:line 0 :character 72}
                                          :end {:line 0 :character 74}}
                                  :new-text "foo"})
   ;; Prefix that is already a valid variable name still completes both `foo` and `foobar`
   (let [pos (add-module-with-pos "/path/to/v3.c0"
                                  "void main() { int64 foo = 1; int64 foobar = 2; int64 x = foo$; }")]
     (labels (send "textDocument/completion" pos)) => ["foo" "foobar"])
   ;; Cursor in the middle of an identifier (`fo|xyz` uses prefix `fo`)
   (let [pos (add-module-with-pos "/path/to/v4.c0"
                                  "void main() { int64 foo = 1; int64 foobar = 2; int64 bar = 3; int64 x = fo$xyz; }")]
     (labels (send "textDocument/completion" pos)) => ["foo" "foobar"])
   ;; Cursor immediately before an identifier (`|bar` uses empty prefix `""`)
   (let [pos (add-module-with-pos "/path/to/v5.c0"
                                  "void main() { int64 alpha = 1; int64 beta = 2; int64 x = $beta; }")]
     (labels (send "textDocument/completion" pos)) => ["alpha" "beta" "main();"])
   (shutdown)))

;; ### Completion Suffixes and Snippet Caret Placement

;; Languages can configure `:completion-suffixes` (defaulting to `[""]`), a list
;; of suffixes appended to `:caret-identifier` when attempting to parse. For
;; `$c_0$`, `:completion-suffixes` is `["" "()" "();"]`, allowing completion of:
;; - variables (`""`) and function calls (`"()"`) within an expression,
;; - top-level function call statements (`"();"`) before typing `();`,
;; - scoped function calls (`m::f|` within expressions or statements).
;;
;; When the client advertises `snippetSupport`, items derived from a non-empty
;; suffix use LSP snippet format (`:insert-text-format 2`) with `$0` placed
;; right after the identifier and before the suffix (e.g., `foo$0()` or `foo$0();`).
(fact
 (let [{:keys [send add-module-with-pos shutdown]} (addon-test "init" "completion")]
   (send "initialize"
         {:capabilities {:text-document
                         {:completion
                          {:completion-item {:snippet-support true}}}}})
   ;; Within an expression (`int64 x = f$;`): suggests variable `f_var` (no suffix)
   ;; and function call `f_fn()` with snippet caret before `()`
   (let [pos (add-module-with-pos
              "/path/to/suf_expr.c0"
              "int64 f_fn() { return 1; } void main() { int64 f_var = 1; int64 x = f$; }")
         res (send "textDocument/completion" pos)]
     (labels res) => ["f_fn()" "f_var"]
     (first res) => {:label "f_fn()"
                     :filter-text "f_fn"
                     :kind 3
                     :insert-text-format 2
                     :text-edit {:range {:start {:line 0 :character 68}
                                         :end {:line 0 :character 69}}
                                 :new-text "f_fn$0()"}}
     (second res) => {:label "f_var"
                      :kind 6
                      :text-edit {:range {:start {:line 0 :character 68}
                                          :end {:line 0 :character 69}}
                                  :new-text "f_var"}})
   ;; Top-level statement without `();` (`void main() { f$ }`): suffix `"();"`
   ;; parses and inserts `f_fn$0();`
   (let [pos (add-module-with-pos
              "/path/to/suf_stmt.c0"
              "void f_fn() {} void main() { f$ }")
         res (send "textDocument/completion" pos)]
     (labels res) => ["f_fn();"]
     (first res) => {:label "f_fn();"
                     :filter-text "f_fn"
                     :kind 3
                     :insert-text-format 2
                     :text-edit {:range {:start {:line 0 :character 29}
                                         :end {:line 0 :character 30}}
                                 :new-text "f_fn$0();"}})
   ;; When `();` is already present (`f$();`), suffix `""` wins and no extra `()`
   ;; is duplicated
   (let [pos (add-module-with-pos
              "/path/to/suf_existing.c0"
              "void f_fn() {} void main() { f$(); }")
         res (send "textDocument/completion" pos)]
     (labels res) => ["f_fn"]
     (:insert-text-format (first res)) => nil
     (-> res first :text-edit :new-text) => "f_fn")
   (shutdown)))

;; Without client `snippetSupport`, suffixes are still appended in plain text
;; without emitting literal `$0` placeholders.
(fact
 (let [{:keys [send add-module-with-pos shutdown]} (addon-test "init" "completion")]
   (send "initialize" {})
   (let [pos (add-module-with-pos
              "/path/to/suf_plain.c0"
              "void f_fn() {} void main() { f$ }")
         res (send "textDocument/completion" pos)]
     (labels res) => ["f_fn();"]
     (:insert-text-format (first res)) => nil
     (-> res first :text-edit :new-text) => "f_fn();")
   (shutdown)))

;; ### Functions and Callable Variables

;; In function-call position, `c0.y0` checks the `function` predicate, so
;; autocomplete suggests defined functions and callable function-typed
;; variables, while excluding ordinary non-callable variables.
(fact
 (let [{:keys [send add-module-with-pos shutdown]} (addon-test "init" "completion")]
   (send "initialize" {})
   (let [pos (add-module-with-pos
              "/path/to/fn.c0"
              (str "void foo() {} void foobar() {} void baz() {} "
                   "void main((int64) -> void fn_cb, int64 fn_num) { f$(); }"))
         res (send "textDocument/completion" pos)]
     (labels res) => ["fn_cb" "foo" "foobar"]
     ;; Kind 3 is LSP CompletionItemKind.Function (from .function -> "function")
     (mapv :kind res) => [3 3 3])
   (shutdown)))

;; ### Struct Members

;; Inside `p.` or `p.x`, `c0.y0` checks `(member m t)` inside a local
;; `(given (defmembers tx) ...)` scope. Because `*on-goal-failure*` captures the
;; local `ps` at the `member` failure and ignores the outer `[:qualified_expr ...]`
;; frame, autocomplete suggests only fields of `p`'s struct type (including via
;; pointers) and does not pollute the list with local variables.
(fact
 (let [{:keys [send add-module-with-pos shutdown]} (addon-test "init" "completion")]
   (send "initialize" {})
   ;; Empty prefix right after `.` (buffer does not even parse without caret!)
   (let [pos (add-module-with-pos
              "/path/to/st1.c0"
              (str "type Point = struct { int64 x; int64 x_coord; int64 y; }; "
                   "void main() { int64 x_local = 0; Point p = {1, 2, 3}; int64 a = p.$; }"))
         res (send "textDocument/completion" pos)]
     (labels res) => ["x" "x_coord" "y"]
     ;; Kind 10 is LSP CompletionItemKind.Property (from .member -> "property")
     (mapv :kind res) => [10 10 10])
   ;; Partial prefix after `.` through a pointer to struct
   (let [pos (add-module-with-pos
              "/path/to/st2.c0"
              (str "type Point = struct { int64 x; int64 x_coord; int64 y; }; "
                   "void main(*Point ptr) { int64 x_local = 0; int64 a = ptr.x$; }"))]
     (labels (send "textDocument/completion" pos)) => ["x" "x_coord"])
   (shutdown)))

;; ### Union Options and Rejecting-Rule Filtering

;; In `case` expressions and union option initializers, `c0.y0` checks `option`
;; within `(given (def-option-defs ...) ...)`. Meanwhile, union options are also
;; registered in `typeof` as *rejecting* rules (`!` in head) to produce a
;; helpful error outside `case`. Because rejecting rules are skipped, union
;; options appear in `case` / option-initializer positions and never leak into
;; ordinary variable completions.
(fact
 (let [{:keys [send add-module-with-pos shutdown]} (addon-test "init" "completion")]
   (send "initialize" {})
   ;; Option completion inside `case`
   (let [pos (add-module-with-pos
              "/path/to/u1.c0"
              (str "type Val = struct { union kind { int64 num; string str; } }; "
                   "int64 main(Val v) { return case (x = v.kind) { $: 1, default: 0 }; }"))
         res (send "textDocument/completion" pos)]
     (labels res) => ["num" "str"]
     ;; Kind 20 is LSP CompletionItemKind.EnumMember (from .option -> "enumMember")
     (mapv :kind res) => [20 20])
   ;; Option completion inside option initializer
   (let [pos (add-module-with-pos
              "/path/to/u2.c0"
              (str "type Val = struct { union kind { int64 num; string str; } }; "
                   "void main() { Val v = { n$ = 1 }; }"))]
     (labels (send "textDocument/completion" pos)) => ["num"])
   ;; Union options (`num`, `str`) do NOT leak into regular expression variable completions
   (let [pos (add-module-with-pos
              "/path/to/u3.c0"
              (str "type Val = struct { union kind { int64 num; string str; } }; "
                   "void main() { int64 next_v = 1; int64 a = n$; }"))]
     (labels (send "textDocument/completion" pos)) => ["next_v"])
   (shutdown)))

;; ### Type Aliases

;; In type positions, `c0.y0` checks `type-alias`, suggesting declared type
;; aliases matching the prefix.
(fact
 (let [{:keys [send add-module-with-pos shutdown]} (addon-test "init" "completion")]
   (send "initialize" {})
   (let [pos (add-module-with-pos
              "/path/to/ta.c0"
              (str "type Point = struct { int64 x; }; "
                   "type Person = struct { string name; }; "
                   "type Other = int64; "
                   "void main() { P$ p = {1}; }"))
         res (send "textDocument/completion" pos)]
     (labels res) => ["Person" "Point"]
     ;; Kind 7 is LSP CompletionItemKind.Class (from .type-alias -> "type")
     (mapv :kind res) => [7 7])
   (shutdown)))

;; ### Global and Scoped Imports (Namespace Isolation)

;; To test multi-module imports, we set up a helper with an in-memory file map
;; and resolver for `c0`.
(defn- c0-multi-file-test [files]
  (let [y0-test-dir (-> "y0_test/" io/resource io/file)
        ctx (-> (initialize-context
                 (read-lang-config)
                 [y0-test-dir]
                 (for [n ["init" "completion" "docsync"]]
                   (get @addon-utils/addons n)))
                (update-in [:lang-map "c0"]
                           assoc
                           :resolve (fn [mod-name]
                                      (ok (str "/virtual/" mod-name ".c0")))
                           :read (fn [path]
                                   (if-let [txt (get files path)]
                                     txt
                                     (slurp path))))
                (assoc :notify (fn [_ _])))
        ctx (assoc ctx :ws (atom (workspace/new-workspace
                                  (module-loader ctx)
                                  (module-evaluator y0.rules/apply-statements))))]
    (server/receive-request "initialize" ctx {})
    {:ctx ctx
     :send (fn [method req] (server/receive-request method ctx req))
     :open-with-pos (fn [path text]
                      (let [[text pos] (extract-marker text "$")]
                        (swap! (:ws ctx) workspace/add-module {:path path
                                                               :text text
                                                               :is-open true})
                        (swap! (:ws ctx) workspace/eval-with-deps path)
                        {:text-document {:uri (str "file://" path)}
                         :position (to-lsp-pos pos)}))}))

;; Global imports bring exported symbols into the current module's namespace,
;; whereas scoped imports (`import m = lib;`) expose them only through `m::`
;; and do not leak them into unqualified completions.
(fact
 (let [{:keys [send open-with-pos]}
       (c0-multi-file-test
        {"/virtual/lib.c0" "void lib_alpha() {} void lib_beta() {} type LibType = int64;"})]
   ;; Global import includes `lib_alpha` and `lib_beta` unqualified
   (let [pos (open-with-pos "/virtual/global_use.c0"
                            "import lib; void main() { lib_$(); }")]
     (labels (send "textDocument/completion" pos)) => ["lib_alpha" "lib_beta"])
   ;; Scoped import: `m::` completes `lib`'s exported functions (with or without `();`)
   (let [pos (open-with-pos "/virtual/scoped_use.c0"
                            "import m = lib; void main() { m::lib_$(); }")]
     (labels (send "textDocument/completion" pos)) => ["lib_alpha" "lib_beta"])
   (let [pos (open-with-pos "/virtual/scoped_stmt.c0"
                            "import m = lib; void main() { m::lib_$ }")]
     (labels (send "textDocument/completion" pos)) => ["lib_alpha();" "lib_beta();"])
   ;; Scoped import: unqualified call does NOT leak `lib_alpha` / `lib_beta`
   (let [pos (open-with-pos "/virtual/scoped_no_leak.c0"
                            "import m = lib; void local_fn() {} void main() { l$(); }")]
     (labels (send "textDocument/completion" pos)) => ["local_fn"])
   ;; Module alias completion before `::`
   (let [pos (open-with-pos "/virtual/mod_alias.c0"
                            "import mymod = lib; void main() { my$::lib_alpha(); }")
         res (send "textDocument/completion" pos)]
     (labels res) => ["mymod"]
     ;; Kind 9 is LSP CompletionItemKind.Module (from .module-alias -> "namespace")
     (mapv :kind res) => [9])))

;; ### Definition Sites, Unparseable Code, Error Recovery, and Workspace Purity

;; Definition sites (where analysis succeeds with the injected caret),
;; syntax errors that remain unparseable after caret injection, and comments
;; all return `[]`. Errors in earlier statements do not prevent completion in
;; later statements, and invoking completion never mutates the live workspace.
(fact
 (let [{:keys [send add-module-with-pos shutdown]} (addon-test "init" "completion")]
   (send "initialize" {})
   ;; Definition site succeeds semantically -> no completions
   (let [pos (add-module-with-pos "/path/to/defsite.c0"
                                  "void main() { int64 existing = 1; int64 ex$ = 2; }")]
     (send "textDocument/completion" pos) => [])
   ;; Still unparseable after caret injection (missing semicolon & brace)
   (let [pos (add-module-with-pos "/path/to/broken.c0"
                                  "void main() { int64 x = $")]
     (send "textDocument/completion" pos) => [])
   ;; Error in an earlier statement does not block completion in a later statement
   (let [pos (add-module-with-pos "/path/to/recover.c0"
                                  "void main() { int64 good_var = 1; int64 bad = unknown_sym; int64 y = g$; }")]
     (labels (send "textDocument/completion" pos)) => ["good_var"])
   ;; Completion inside a nested `if` block frame sees shadowed, inner, and outer variables
   (let [pos (add-module-with-pos "/path/to/shadow_block.c0"
                                  "void main(bool cond) { int64 alpha = 1; int64 altitude = 2; if (cond) { string alpha = \"hi\"; int64 alpaca = 3; int64 r = al$; } }")]
     (labels (send "textDocument/completion" pos)) => ["alpaca" "alpha" "altitude"])
   (shutdown)))

;; Verify workspace purity: requesting completion on a broken buffer (`p.`)
;; neither mutates `@(:ws ctx)` nor clears/modifies `:semantic-errs` of any
;; open module.
(fact
 (let [{:keys [ctx send open-with-pos]}
       (c0-multi-file-test
        {"/virtual/dep.c0" "void dep_fn() {}"})
       ;; Open another module with a semantic error so we can verify its errors stay untouched
       _ (do (swap! (:ws ctx) workspace/add-module
                    {:path "/virtual/other.c0"
                     :text "void f() { int64 a = missing; }"
                     :is-open true})
             (swap! (:ws ctx) workspace/eval-with-deps "/virtual/other.c0"))
       other-errs-before @(-> @(:ws ctx) :ms (get "/virtual/other.c0") :semantic-errs)
       pos (open-with-pos "/virtual/main.c0"
                          (str "import dep; type Pt = struct { int64 px; int64 py; }; "
                               "void main(Pt p) { dep_fn(); int64 a = p.$; }"))
       ws-before @(:ws ctx)
       res (send "textDocument/completion" pos)]
   (labels res) => ["px" "py"]
   ;; Live workspace map is unchanged
   @(:ws ctx) => ws-before
   ;; Other open module's semantic errors are untouched
   @(-> @(:ws ctx) :ms (get "/virtual/other.c0") :semantic-errs) => other-errs-before))

;; Full `didOpen` -> `didChange` (introducing a parse error `p.`) -> `completion`
;; lifecycle works seamlessly with `docsync` and `diag`.
(fact
 (let [diags (atom nil)
       {:keys [send notify on-notification shutdown]}
       (addon-test "init" "docsync" "diag" "completion")]
   (send "initialize" {})
   (on-notification "textDocument/publishDiagnostics" #(reset! diags %))
   (notify "textDocument/didOpen"
           {:text-document {:uri "file:///path/to/live.c0"
                            :text "type Pt = struct { int64 x; int64 y; }; void main(Pt p) { int64 a = p.x; }"}})
   (:diagnostics @diags) => []
   ;; Edit buffer to incomplete `p.` (triggers syntax diagnostic)
   (notify "textDocument/didChange"
           {:text-document {:uri "file:///path/to/live.c0"}
            :content-changes [{:text "type Pt = struct { int64 x; int64 y; }; void main(Pt p) { int64 a = p.; }"}]})
   (count (:diagnostics @diags)) => 1
   ;; Request completion right after `p.`
   (let [res (send "textDocument/completion"
                   {:text-document {:uri "file:///path/to/live.c0"}
                    :position {:line 0 :character 70}})]
     (labels res) => ["x" "y"])
   (shutdown)))

;; ## Autocomplete in EDN-Based Languages (`y1`, `y0-lang`, `d0`)

;; Helper to test EDN languages with custom virtual resolvers.
(defn- edn-lsp-test [lang config y0-path-dirs file-ext]
  (let [ctx (-> (initialize-context
                 config
                 y0-path-dirs
                 (for [n ["init" "completion"]]
                   (get @addon-utils/addons n)))
                (update-in [:lang-map lang]
                           assoc :resolve (fn [mod-name]
                                            (ok (str "/virtual/" mod-name "." file-ext))))
                (assoc :notify (fn [_ _])))
        ctx (assoc ctx :ws (atom (workspace/new-workspace
                                  (module-loader ctx)
                                  (module-evaluator y0.rules/apply-statements))))]
    (server/receive-request "initialize" ctx {})
    {:send (fn [method req] (server/receive-request method ctx req))
     :add-with-pos (fn [path text]
                     (let [[text pos] (extract-marker text "$")]
                       (swap! (:ws ctx) workspace/add-module {:path path
                                                              :text text
                                                              :is-open true})
                       (swap! (:ws ctx) workspace/eval-with-deps path)
                       {:text-document {:uri (str "file://" path)}
                        :position (to-lsp-pos pos)}))}))

;; ### Ancestor Predicates and EDN Lists (the `$y_1$` `typeof`/`typeof-inspected` Pattern)

;; In languages like `$y_1$`, `(typeof (par| "42") t)` falls back to `{}` and
;; delegates to `(typeof-inspected :list ...)`, which fails at the leaf. Valid
;; functions (`parse-int`, `parse-float`) and special forms (`let`) live in the
;; ancestor `typeof` predicate under `{:list :any, :symbol ...}` / `{:list 3, :symbol ...}`,
;; while local `let` variables live in `typeof` under `{:symbol ...}`.
;; Enumerating all failing predicates on the chain finds list-head functions
;; (even with partial arity like `(le|)`), qualified aliases (`m/par|`), and
;; local `let` variables (for bare symbols).
(def ^:private mini-y1-y0
  "(ns mini-y1)
   (all [x t] (typeof x t) <- (exist [k] (inspect x k) (typeof-inspected k x t)))
   (all [k x t] (typeof-inspected k x t ! x \"is not an expression\"))
   (all [x] (typeof-inspected :int x int))
   (all [x] (typeof-inspected :string x string))
   (all [a b] (typeof (+ a b) int) <- (typeof a int) (typeof b int))
   (all [bs expr t] (typeof (let bs expr) t) <- (frame (typeof-let bs expr t)))
   (all [bs expr t] (typeof-let bs expr t ! \"bad let\" bs))
   (all [v e bs expr t] (typeof-let [v e & bs] expr t) <-
     (exist [vt] (typeof e vt) (given (fact (typeof v vt)) (typeof-let bs expr t))))
   (all [expr t] (typeof-let [] expr t) <- (typeof expr t))
   (all [args] (typeof (parse-int & args) int))
   (all [args] (typeof (parse-float & args) float))
   (all [args] (typeof (floor & args) int))
   (all [name params body]
     (defn name params body) =>
     (assert (exist [t] (typeof body t))))")

(fact
 (let [y0-test-dir (-> "y0_test/" io/resource io/file)
       mini-y1-path "/virtual/mini-y1.y0"
       conf {"mini-y1" {:parser :edn
                        :root-refer-map :root-symbols
                        :root-symbols []
                        :root-namespace "mini-y1.core"
                        :resolver :prefix-list
                        :relative-path-resolution :dots
                        :file-ext "my1"
                        :y0-modules []
                        :reader :slurp
                        :decorate :true
                        :stylesheet [{}]}}
       ctx0 (initialize-context
             conf
             [y0-test-dir]
             (for [n ["init" "completion"]]
               (get @addon-utils/addons n)))
       ctx (-> ctx0
               (update-in [:lang-map "y0"]
                          assoc
                          :resolve (fn [mod-name]
                                     (if (= mod-name "mini-y1")
                                       (ok mini-y1-path)
                                       ((get-in ctx0 [:lang-map "y0" :resolve]) mod-name)))
                          :read (fn [path]
                                  (if (= path mini-y1-path)
                                    mini-y1-y0
                                    (slurp path))))
               (update-in [:lang-map "mini-y1"]
                          assoc
                          :resolve (fn [mod-name]
                                     (if (= mod-name "mini-y1")
                                       (ok mini-y1-path)
                                       (ok (str "/virtual/" mod-name ".my1")))))
               (assoc :notify (fn [_ _])))
       ctx (assoc ctx :ws (atom (workspace/new-workspace
                                 (module-loader ctx)
                                 (module-evaluator y0.rules/apply-statements))))
       add-with-pos (fn [path text]
                      (let [[text pos] (extract-marker text "$")]
                        (swap! (:ws ctx) workspace/add-module {:path path
                                                               :text text
                                                               :is-open true})
                        (swap! (:ws ctx) workspace/eval-with-deps path)
                        {:text-document {:uri (str "file://" path)}
                         :position (to-lsp-pos pos)}))]
   (server/receive-request "initialize" ctx {})
   ;; Bare symbol in `let` body suggests local `let` bindings (not list-head functions)
   (let [pos (add-with-pos "/virtual/y1vars.my1"
                           "(ns y1vars (:require [mini-y1 :refer [defn let + parse-int]]))\n(defn f [] (let [alpha 1 albatross 2 beta 3] (+ al$ 1)))")
         res (server/receive-request "textDocument/completion" ctx pos)]
     (labels res) => ["albatross" "alpha"])
   ;; Nested `let` frames: inner frame sees inner, shadowed, and outer variables
   (let [pos (add-with-pos "/virtual/y1nested.my1"
                           "(ns y1nested (:require [mini-y1 :refer [defn let +]]))\n(defn f [] (let [alpha 1 altitude 2] (let [alpha \"shadow\" alpaca 3] (+ al$ 1))))")
         res (server/receive-request "textDocument/completion" ctx pos)]
     (labels res) => ["alpaca" "alpha" "altitude"])
   ;; List-head function completion via `:refer`
   (let [pos (add-with-pos "/virtual/y1fns.my1"
                           "(ns y1fns (:require [mini-y1 :refer [defn parse-int parse-float floor]]))\n(defn f [] (par$ \"42\"))")
         res (server/receive-request "textDocument/completion" ctx pos)]
     (labels res) => ["parse-float" "parse-int"])
   ;; Partial-arity list-head completion: `(le|)` matches `let` (`{:list 3}`)
   (let [pos (add-with-pos "/virtual/y1partial.my1"
                           "(ns y1partial (:require [mini-y1 :refer [defn let]]))\n(defn f [] (le$))")
         res (server/receive-request "textDocument/completion" ctx pos)]
     (labels res) => ["let"])
   ;; Qualified alias completion `m/par|`
   (let [pos (add-with-pos "/virtual/y1qual.my1"
                           "(ns y1qual (:require [mini-y1 :as m :refer [defn]]))\n(defn f [] (m/par$ \"42\"))")
         res (server/receive-request "textDocument/completion" ctx pos)]
     (labels res) => ["parse-float" "parse-int"]
     ;; Replaces only `par` after `m/`, preserving `m/`
     (:text-edit (first res)) => {:range {:start {:line 1 :character 14}
                                          :end {:line 1 :character 17}}
                                  :new-text "parse-float"})
   ;; Empty prefix right after `m/` lists all list-head functions in `m`
   (let [pos (add-with-pos "/virtual/y1qual_empty.my1"
                           "(ns y1qual_empty (:require [mini-y1 :as m :refer [defn]]))\n(defn f [] (m/$ \"42\"))")
         res (server/receive-request "textDocument/completion" ctx pos)]
     (labels res) => ["+" "floor" "let" "parse-float" "parse-int"]
     (:text-edit (first res)) => {:range {:start {:line 1 :character 14}
                                          :end {:line 1 :character 14}}
                                  :new-text "+"})))

;; ### `y0-lang`: Keywords and Top-Level Translation Forms

;; In `.y0` files analyzed by `y0.y0`:
;; - Keyword arguments like `(inspect x :str|)` complete from `valid-inspect-kind`
;;   and replace the leading `:` in `:text-edit` so accepting never produces `::string`.
;; - Top-level forms like `(ass|)` complete from registered translation rules.
(fact
 (let [y0-test-dir (-> "y0_test/" io/resource io/file)
       {:keys [send add-with-pos]} (edn-lsp-test "y0-lang" (read-lang-config) [y0-test-dir] "y0")]
   ;; Keyword completion with partial prefix
   (let [pos (add-with-pos "/virtual/kw1.y0"
                           "(ns kw1)\n(all [x] (p x) <- (inspect x :st$))")
         res (send "textDocument/completion" pos)]
     (labels res) => [":string"]
     ;; Kind 14 is LSP CompletionItemKind.Keyword
     (:kind (first res)) => 14
     ;; Replaces `:st` (cols 29..32) with `:string`
     (:text-edit (first res)) => {:range {:start {:line 1 :character 29}
                                          :end {:line 1 :character 32}}
                                  :new-text ":string"})
   ;; Keyword completion with empty prefix right after `:`
   (let [pos (add-with-pos "/virtual/kw2.y0"
                           "(ns kw2)\n(all [x] (p x) <- (inspect x :$))")
         res (send "textDocument/completion" pos)]
     (set (labels res)) => #{":bool" ":float" ":int" ":keyword" ":list"
                             ":map" ":set" ":string" ":symbol" ":unknown" ":vector"}
     (:text-edit (first res)) => {:range {:start {:line 1 :character 29}
                                          :end {:line 1 :character 30}}
                                  :new-text ":bool"})
   ;; Top-level translation-rule form completion
   (let [pos (add-with-pos "/virtual/top.y0"
                           "(ns top)\n(ass$)")
         res (send "textDocument/completion" pos)]
     (labels res) => ["assert" "assert!"])))

;; ### $d_0$: Root Symbols, Rejecting Rules, Multi-Predicate Unions, and `=` Expectations

;; In `$d_0$`:
;; - Root symbols (`Int8`, `Int16`, `Int32`, `Int64`) resolve via `:refer-map`.
;; - Tree-node placeholders are excluded from `expression` completions because
;;   `d0.y0` defines them with rejecting rules (`!`).
;; - Inside an `impl` body, failing `=` checks suggest the exact expected
;;   `deftype` or `defmethod` name from the trait declaration.
;; - List-head expression positions combine declared methods (`method-decl`) and
;;   built-in expression forms (`expression`).
(fact
 (let [d0-dir (-> "d0/" io/resource io/file)
       d0-conf (-> (io/file d0-dir "lang-conf.edn") slurp (parse-string-all {}) first)
       {:keys [send add-with-pos]} (edn-lsp-test "d0" d0-conf [d0-dir] "d0")]
   ;; Root-symbol type completion (`In|`)
   (let [pos (add-with-pos "/virtual/d0types.d0"
                           "(ns d0types)\n(deftrait eval-t [x]\n  (declmethod eval [In$] Int64))")
         res (send "textDocument/completion" pos)]
     (labels res) => ["Int16" "Int32" "Int64" "Int8"])
   ;; Top-level translation-rule completion (`(def|)`)
   (let [pos (add-with-pos "/virtual/d0top.d0"
                           "(ns d0top)\n(def$)")
         res (send "textDocument/completion" pos)]
     (labels res) => ["deftrait"])
   ;; Expression variable completion excludes tree-node placeholder `n_node` (`:reject? true`)
   (let [pos (add-with-pos "/virtual/d0expr.d0"
                           (str "(ns d0expr)\n"
                                "(deftrait tr []\n"
                                "  (declmethod m [Int64] Int64))\n"
                                "(impl [n_node] (tr) [:k n_node]\n"
                                "  (defmethod m [n_val] n_$))"))
         res (send "textDocument/completion" pos)]
     (labels res) => ["n_val"])
   ;; `=`-based completion for expected `deftype` and `defmethod` names in `impl`
   (let [pos (add-with-pos "/virtual/d0eq.d0"
                           (str "(ns d0eq)\n"
                                "(deftrait tr []\n"
                                "  (decltype ResultType))\n"
                                "(impl [x] (tr) [:k x]\n"
                                "  (deftype Res$ Int64))"))
         res (send "textDocument/completion" pos)]
     (labels res) => ["ResultType"])
   (let [pos (add-with-pos "/virtual/d0eq_meth.d0"
                           (str "(ns d0eq_meth)\n"
                                "(deftrait tr []\n"
                                "  (declmethod eval-node [Int64] Int64))\n"
                                "(impl [x] (tr) [:k x]\n"
                                "  (defmethod ev$ [a] a))"))
         res (send "textDocument/completion" pos)]
     (labels res) => ["eval-node"])
   ;; List-head expression combines declared methods and expression forms
   (let [pos (add-with-pos "/virtual/d0call.d0"
                           (str "(ns d0call)\n"
                                "(deftrait tr []\n"
                                "  (declmethod compute [Int64] Int64))\n"
                                "(impl [x] (tr) [:k x]\n"
                                "  (defmethod compute [a] (c$ x 1)))"))
         res (send "textDocument/completion" pos)]
     (set (labels res)) => #{"call" "compute" "const"})))
