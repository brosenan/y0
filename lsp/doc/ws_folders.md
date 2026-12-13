```clojure
(ns y0lsp.addons.ws-folders-test
  (:require
   [clojure.java.io :as io]
   [midje.sweet :refer [fact provided =>]]
   [y0.resolvers :refer [exists?]]
   [y0.status :refer [unwrap-status]]
   [y0lsp.addon-utils :refer [add-req-handler]]
   [y0lsp.addons.ws-folders :refer :all]
   [y0lsp.all-addons]
   [y0lsp.initializer-test :refer [addon-test]]
   [y0lsp.server :refer [register-req]]))

```
# Workspace Folders

In order for the server to be able to resolve dependency modules, it needs to
have a sense of where files are located on disk.

The LSP addresses this by providing `:workspace-folders` in the [`initialize`
request](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#initializeParams).

The `ws-folders` addon listens to the `y0lsp/initialized` notification and
updates the root paths used by [resolvers](../../doc/resolvers.md).

To demonstrate this we create a test addon that extracts the `:lang-map` form
the context and applies the `:resolve` function on the input. Then we send an
`initialize` request, providing some `:workspace-folders` and use the `test`
request to resolve some module.
```clojure
(register-req "test" any?)
(fact
 (let [{:keys [send shutdown]}
       (addon-test "ws-folders" "init"
                   (->> (fn [{:keys [lang-map]} {:keys [name]}]
                          (let [{:keys [resolve]} (get lang-map "c0")]
                            (str (unwrap-status (resolve name)))))
                        (add-req-handler "test")))
       path1 (io/file "/foo/hello/world.c0")
       path2 (io/file "/bar/hello/world.c0")]
   (send "initialize" {:workspace-folders [{:uri "file:///foo"}
                                           {:uri "file:///bar"}]})
   (send "test" {:name "hello.world"}) => "/bar/hello/world.c0"
   (provided
    (exists? path1) => false
    (exists? path2) => true)
   (shutdown)))

```
Older clients may be populating the now-deprecated `:root-uri` property
instead of `:workspace-folders`. We support it, with a lower priority to that
of `:workspace-folders`.
```clojure
(fact
 (let [{:keys [send shutdown]}
       (addon-test "ws-folders" "init"
                   (->> (fn [{:keys [lang-map]} {:keys [name]}]
                          (let [{:keys [resolve]} (get lang-map "c0")]
                            (str (unwrap-status (resolve name)))))
                        (add-req-handler "test")))
       path1 (io/file "/foo/hello/world.c0")
       path2 (io/file "/bar/hello/world.c0")
       path3 (io/file "/baz/hello/world.c0")]
   (send "initialize" {:workspace-folders [{:uri "file:///foo"}
                                           {:uri "file:///bar"}]
                       :root-uri "file:///baz"})
   (send "test" {:name "hello.world"}) => "/baz/hello/world.c0"
   (provided
    (exists? path1) => false
    (exists? path2) => false
    (exists? path3) => true)
   (shutdown)))

```
If a language defines `:stdlib-dirs` in `lang-conf.edn`, those directories
(resolved relative to `:y0-path`) are searched after the workspace folders,
allowing standard library imports (such as `import io;` in `c0`) to resolve
automatically.
```clojure
(fact
 (let [{:keys [send shutdown]}
       (addon-test "ws-folders" "init"
                   #(assoc % :y0-path [(io/file "/lang-home")])
                   (->> (fn [{:keys [lang-map]} {:keys [name]}]
                          (let [{:keys [resolve]} (get lang-map "c0")]
                            (str (unwrap-status (resolve name)))))
                        (add-req-handler "test")))
       ws-path (io/file "/workspace/io.c0")
       stdlib-path (io/file "/lang-home/stdlib/io.c0")]
   (send "initialize" {:workspace-folders [{:uri "file:///workspace"}]})
   (send "test" {:name "io"}) => "/lang-home/stdlib/io.c0"
   (provided
    (exists? ws-path) => false
    (exists? stdlib-path) => true)
   (shutdown)))

```
Opening a file in a subdirectory also adds its parent directory to the search
path (after workspace folders), so modules inside nested directories (such as
`d0/examples/c0.d0`) resolve cleanly even when the workspace root is higher up.
```clojure
(fact
 (let [{:keys [notify send shutdown]}
       (addon-test "ws-folders" "init"
                   (->> (fn [{:keys [lang-map]} {:keys [name]}]
                          (let [{:keys [resolve]} (get lang-map "c0")]
                            (str (unwrap-status (resolve name)))))
                        (add-req-handler "test")))
       ws-path (io/file "/workspace/helper.c0")
       sub-path (io/file "/workspace/sub/helper.c0")]
   (send "initialize" {:workspace-folders [{:uri "file:///workspace"}]})
   (notify "textDocument/didOpen"
           {:text-document {:uri "file:///workspace/sub/main.c0"
                            :text ""}})
   (send "test" {:name "helper"}) => "/workspace/sub/helper.c0"
   (provided
    (exists? ws-path) => false
    (exists? sub-path) => true)
   (shutdown)))
```

