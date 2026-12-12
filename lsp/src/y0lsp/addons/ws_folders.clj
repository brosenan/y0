(ns y0lsp.addons.ws-folders
  (:require
   [clojure.java.io :as io]
   [y0.config :refer [*y0-path*]]
   [y0lsp.addon-utils :refer [add-notification-handler register-addon]]
   [y0lsp.location-utils :refer [uri-to-path]]))

(defn- append-if [elem list]
  (if (nil? elem)
    list
    (concat list [elem])))

(defn- resolve-stdlib-dirs [y0-path stdlib-dirs]
  (vec (distinct
        (for [base y0-path
              rel stdlib-dirs
              :let [f (io/file rel)
                    dir (if (.isAbsolute f) f (io/file base rel))]]
          (.getAbsolutePath dir)))))

(let [folders (atom ["."])]
  (register-addon
   "ws-folders"
   (fn [{:keys [config] :as ctx}]
     (update-in ctx [:config-spec :path-prefixes]
                assoc :default {:func (fn [lang]
                                        (let [stdlib-dirs (resolve-stdlib-dirs
                                                           *y0-path*
                                                           (get-in config [lang :stdlib-dirs]))]
                                          (fn []
                                            (concat @folders stdlib-dirs))))
                                :args [:lang]}))
   (->> (fn [_ctx {:keys [workspace-folders root-uri]}]
          (->> workspace-folders
               (map :uri)
               (append-if root-uri)
               (map uri-to-path)
               (reset! folders)))
        (add-notification-handler "y0lsp/initialized"))))