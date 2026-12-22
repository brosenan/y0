(ns y0lsp.addons.completion
  (:require
   [clojure.spec.alpha :as s]
   [lsp4clj.coercer :as coercer]
   [y0lsp.addon-utils :refer [add-req-handler deep-merge get-module
                              register-addon]]
   [y0lsp.completion :as completion]
   [y0lsp.location-utils :refer [uri-to-path]]
   [y0lsp.server :refer [register-req]]))

(s/def ::kind (s/and int? #(<= 1 % 25)))
(s/def ::completion-item
  (s/keys :req-un [::coercer/label]
          :opt-un [::kind ::coercer/text-edit ::coercer/detail
                   ::coercer/insert-text ::coercer/filter-text]))
(s/def ::completion-items (s/coll-of ::completion-item))

(register-req "textDocument/completion" ::completion-items)

(defn- collect-trigger-characters [config]
  (->> (vals config)
       (filter #(if (contains? % :caret-identifier)
                  (boolean (:caret-identifier %))
                  true))
       (mapcat :completion-trigger-characters)
       distinct
       vec))

(defn- handle-completion [{:keys [lang-map] :as ctx}
                          {:keys [text-document position]}]
  (let [path (uri-to-path (:uri text-document))
        {:keys [lang]} (get-module ctx path)
        caret-id (get-in lang-map [lang :caret-identifier])]
    (if (not caret-id)
      []
      (completion/complete ctx path position caret-id))))

(register-addon "completion"
                (fn [{:keys [config] :as ctx}]
                  (let [triggers (collect-trigger-characters config)
                        provider (if (seq triggers)
                                   {:trigger-characters triggers}
                                   {})]
                    (update ctx :server-capabilities deep-merge
                            {:completion-provider provider})))
                (->> handle-completion
                     (add-req-handler "textDocument/completion")))
