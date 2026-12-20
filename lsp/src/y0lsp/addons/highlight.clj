(ns y0lsp.addons.highlight
  (:require
   [lsp4clj.coercer :as coercer]
   [y0lsp.addon-utils :refer [add-node-and-lss-to-doc-pos add-req-handler
                              merge-server-capabilities register-addon]]
   [y0lsp.location-utils :refer [node-location]]
   [y0lsp.node-nav :refer [get-all-defs get-refs]]
   [y0lsp.server :refer [register-req]]))

(register-req "textDocument/documentHighlight" ::coercer/document-highlights)
(register-addon "highlight"
                (-> {:document-highlight-provider true}
                    merge-server-capabilities)
                (->> (fn [_ctx {:keys [text-document node]}]
                       (let [own-refs (get-refs node)
                             defs (concat (get-all-defs node)
                                          (when (seq own-refs) [node]))
                             refs (->> defs (mapcat get-refs))]
                         (->> (concat defs refs)
                              (filter #(some? (-> % meta :path)))
                              (map node-location)
                              (filter #(= (:uri %) (:uri text-document)))
                              (map #(dissoc % :uri))
                              distinct)))
                     add-node-and-lss-to-doc-pos
                     (add-req-handler "textDocument/documentHighlight")))
