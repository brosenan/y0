(ns y0lsp.addons.diag-test
  (:require
   [midje.sweet :refer [fact => truthy]]
   [y0lsp.addons.diag :refer :all]
   [y0lsp.addons.init]
   [y0lsp.addons.docsync]
   [y0lsp.initializer-test :refer [addon-test]]))

;; # Diagnostics

;; [Diagnostic
;; notifications](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_publishDiagnostics)
;; are the LSP's way of having the server show semantic errors and warnings to
;; the user. They are initiated by the server, and should be provided for any
;; change in the state of an open module.

;; The `diag` addon is responsible for providing diagnostic notifications. It
;; listens to the internal `y0lsp/moduleEvaluated` notification, indicating that
;; a module has a new evaluation state, and sends out a
;; `textDocument/publishDiagnostics` notification, containing
;; [`PublishDiagnosticsParams`](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#publishDiagnosticsParams).

;; ## Explanation to Diagnostic

;; A
;; [Diagnostic](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#diagnostic)
;; is the LSP representation for errors and warnings. Here we only refer to
;; errors. [Explanations](../../doc/explanation.md) are the way $y_0$ semantic
;; errors are represented.

;; `explanation-to-diagnostic` takes an explanation and outputs a diagnostic.

;; In the following example we create an explanation with a known location and
;; translate it into a diagnostic.
(fact 
 (let [expl ["This is an"
             (with-meta 'explanation {:path "/z.y0" :start 1000001 :end 2000003})]]
   (explanation-to-diagnostic expl) =>
   {:range {:start {:line 0 :character 0}
            :end {:line 1 :character 2}}
    :severity 1
    :source "y0lsp"
    :message "This is an explanation"})
 ;; Empty/nil explanations fall back to a non-empty message so LSP clients
 ;; (such as VS Code) never reject the publishDiagnostics notification.
 (:message (explanation-to-diagnostic nil)) => "Unknown error"
 (:message (explanation-to-diagnostic [])) => "Unknown error")

;; ## The `diag` Addon

;; In the following example we demonstrate the `diag` addon. We define an
;; environment with `diag` and `docsync`. We send a `textDocument/didOpen` for a
;; `c0` file that does not have errors and see that we get a diagnostic
;; notification with no diagnostics.

;; Then we update the module to contain an error and see that we get a
;; diagnostic for it.
(fact
 (let [ret (atom nil)
       {:keys [notify on-notification shutdown]} (addon-test "docsync" "diag")]
   (on-notification "textDocument/publishDiagnostics" (fn [params]
                                                        (reset! ret params)))
   (notify "textDocument/didOpen" {:text-document
                                   {:uri "file:///path/to/foo.c0"
                                    :text "void foo() {}"}})
   @ret => {:uri "file:///path/to/foo.c0"
            :diagnostics []}
   
   (notify "textDocument/didChange"
           {:text-document
            {:uri "file:///path/to/foo.c0"}
            :content-changes [{:text "void foo() { bar(); }"}]})
   @ret => {:uri "file:///path/to/foo.c0"
            :diagnostics [{:range {:start {:line 0 :character 13}
                                  :end {:line 0 :character 16}}
                          :severity 1
                          :source "y0lsp"
                          :message "Call to undefined function bar in bar();"}]}
   (shutdown)))
  
;; If there is a module-level error, such as a syntax error, it is returned.
(fact
 (let [ret (atom nil)
       {:keys [notify on-notification shutdown]} (addon-test "docsync" "diag")]
   (on-notification "textDocument/publishDiagnostics" (fn [params]
                                                        (reset! ret params)))
   (notify "textDocument/didOpen" {:text-document
                                   {:uri "file:///path/to/foo.c0"
                                    :text "This does not parse"}})
   @ret => {:uri "file:///path/to/foo.c0"
            :diagnostics [{:range {:start {:line 0 :character 10}
                                   :end {:line 0 :character 10}}
                           :severity 1
                           :source "y0lsp"
                           :message "Syntax error"}]}
   (shutdown)))

;; Custom `on-conflict` handlers produce domain-specific conflict diagnostics
;; anchored to the conflicting (second) definition, and recoverable conflict
;; handling skips cascading conflicts on the same statement while continuing to
;; analyze subsequent definitions and statements.
(fact
 (let [ret (atom nil)
       {:keys [notify on-notification shutdown]} (addon-test "docsync" "diag")]
   (on-notification "textDocument/publishDiagnostics" (fn [params]
                                                        (reset! ret params)))
   ;; Duplicate function reports custom conflict message on line 1 (second `foo`)
   ;; while still checking line 2 (`bar` calling `missing()`).
   (notify "textDocument/didOpen"
           {:text-document
            {:uri "file:///path/to/dup_fn.c0"
             :text "void foo() {}\nvoid foo() {}\nvoid bar() { missing(); }"}})
   (let [diags (:diagnostics @ret)]
     (count diags) => 2
     (some #(and (= (:message %) "Conflicting definition for function foo . Previous definition: void foo() {}")
                 (= (-> % :range :start :line) 1))
           diags) => truthy
     (some #(and (= (:message %) "Call to undefined function missing in missing();")
                 (= (-> % :range :start :line) 2))
           diags) => truthy)
   ;; Duplicate local variable reports a single conflict diagnostic (not both
   ;; `typeof` and `lexpr`) and still analyzes subsequent statements.
   (notify "textDocument/didOpen"
           {:text-document
            {:uri "file:///path/to/dup_var.c0"
             :text "void main() {\n  int64 x = 1;\n  int64 x = 2;\n  int64 y = undef;\n}"}})
   (let [diags (:diagnostics @ret)]
     (count diags) => 2
     (some #(and (= (:message %) "Conflicting definition for variable x . Previous definition: int64 x = 1;")
                 (= (-> % :range :start :line) 2))
           diags) => truthy
     (some #(and (= (:message %) "Invalid expression undef in int64 y = undef;")
                 (= (-> % :range :start :line) 3))
           diags) => truthy)
   (shutdown)))

;; Failing top-level definitions in Neutrino (e.g., an undeclared function with
;; an uninferrable argument, a declaration referencing an unknown type, or a
;; malformed instance) must report only their semantic diagnostic — never a
;; cascading non-recoverable `$vars has non-ground value _` error — and every
;; published diagnostic must have a non-empty message.
(fact
 (let [ret (atom nil)
       {:keys [notify on-notification shutdown]} (addon-test "docsync" "diag")]
   (on-notification "textDocument/publishDiagnostics" (fn [params]
                                                        (reset! ret params)))
   (notify "textDocument/didOpen"
           {:text-document
            {:uri "file:///path/to/unground.neut"
             :text "struct nat = nat(int64);\nfn range(from, to, step) = nat(0).map(n~>n*step + from);\nfn bad2(x) = x;"}})
   (let [diags (:diagnostics @ret)]
     (count diags) => 2
     (every? #(and (string? (:message %))
                   (not (clojure.string/blank? (:message %)))
                   (not (clojure.string/includes? (:message %) "non-ground")))
             diags) => truthy)
   (notify "textDocument/didOpen"
           {:text-document
            {:uri "file:///path/to/bad_decl.neut"
             :text "declare bad_decl(nope) -> int64;"}})
   (let [diags (:diagnostics @ret)]
     (count diags) => 1
     (some #(clojure.string/includes? (:message %) "Unknown type nope") diags) => truthy)
   ;; Built-in union `case` errors (wrong branch order or missing branch) must
   ;; anchor to the user's `case` branch / expression, never to `neutrino.y0`.
   (notify "textDocument/didOpen"
           {:text-document
            {:uri "file:///path/to/case_loc.neut"
             :text "fn f(m: maybe(int64)) =\n  case m {\n    none => 0;\n  };\nfn g(m: maybe(int64)) =\n  case m {\n    just(x) => x;\n  };"}})
   (let [diags (:diagnostics @ret)]
     (count diags) => 2
     (some #(and (clojure.string/starts-with? (:message %) "Expected case just , found none")
                 (= (-> % :range :start :line) 2))
           diags) => truthy
     (some #(and (clojure.string/includes? (:message %) "Missing case: none")
                 (= (-> % :range :start :line) 5))
           diags) => truthy)
   ;; Missing `fn` definition for a `declare` must be reported at the `declare` line.
   (notify "textDocument/didOpen"
           {:text-document
            {:uri "file:///path/to/missing_def.neut"
             :text "fn ok_fn(x: int64) = x + 1;\ndeclare missing_fn(int64, int64) -> int64;\nfn other(y: int64) = y * 2;"}})
   (let [diags (:diagnostics @ret)]
     (count diags) => 1
     (some #(and (clojure.string/starts-with? (:message %) "Declared function missing_fn with arity 2 has no definition")
                 (= (-> % :range :start :line) 1))
           diags) => truthy)
   ;; Lambda parameter mismatch must anchor directly to the lambda parameter `n`
   ;; rather than the entire enclosing `fn` definition.
   (notify "textDocument/didOpen"
           {:text-document
            {:uri "file:///path/to/lam_loc.neut"
             :text "declare use_ref_pred(&int64, P) -> bool where P : (&int64 ~> bool), P : delete;\nfn use_ref_pred(x, p) = &p[x] del p;\nfn take_val(n: int64) = n == 0;\nfn caller(x: &int64) =\n  use_ref_pred(\n    x,\n    n ~> take_val(n)\n  );"}})
   (let [diags (:diagnostics @ret)]
     (count diags) => 1
     (some #(and (clojure.string/starts-with? (:message %) "Type mismatch in lambda parameter n : inferred int64 , expected ref-int64")
                 (= (-> % :range :start :line) 6))
           diags) => truthy)
   (shutdown)))