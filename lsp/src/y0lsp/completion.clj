(ns y0lsp.completion
  (:require
   [clojure.string :as str]
   [lsp4clj.coercer :as coercer]
   [y0.builtins :refer [add-builtins]]
   [y0.predstore :refer [arg-key lookup-pd pred-key]]
   [y0.rules :refer [*error-target* *on-goal-failure*
                     *skip-recoverable-assertions* apply-statements]]
   [y0.status :refer [ok?]]
   [y0.unify :refer [reify-term]]
   [y0lsp.addon-utils :refer [get-module]]
   [y0lsp.workspace :as workspace]))

(defn line-col->offset
  "Convert 0-based LSP {:line :character} into a string character offset in `text`,
  clamping at the end of the target line or end of text."
  [text {:keys [line character]}]
  (let [n (count text)]
    (loop [i 0
           cur-line 0]
      (cond
        (= cur-line line)
        (loop [j i
               col 0]
          (if (or (>= j n)
                  (>= col character)
                  (#{\newline \return} (.charAt text j)))
            j
            (recur (inc j) (inc col))))

        (>= i n)
        n

        (= (.charAt text i) \newline)
        (recur (inc i) (inc cur-line))

        :else
        (recur (inc i) cur-line)))))

(defn inject-caret
  "Insert `caret-id` (followed by optional `suffix`) into `text` at the 0-based
  LSP `position`."
  ([text position caret-id]
   (inject-caret text position caret-id ""))
  ([text position caret-id suffix]
   (let [offset (line-col->offset text position)]
     (str (subs text 0 offset) caret-id suffix (subs text offset)))))

(defn analyze-with-caret
  "Parse and evaluate `injected-text` for `path` on an immutable snapshot of the
  workspace, recording all goal and translation failures evaluated for `path`.
  Returns `{:module m :failures [...]}` if parsing succeeded, or `nil` if
  parsing failed. Never mutates `(:ws ctx)` or any other open module's atoms."
  [{:keys [ws]} path injected-text]
  (let [ws0 @ws
        failures (atom [])
        snapshot-eval (fn [ps {:keys [statements] :as m}]
                        (let [ps (if (nil? ps) (add-builtins {}) ps)
                              target? (= (:path m) path)
                              err-atom (atom nil)
                              status (binding [*error-target* err-atom
                                               *skip-recoverable-assertions* (not target?)
                                               *on-goal-failure* (when target?
                                                                   #(swap! failures conj %))]
                                       (apply-statements statements ps {}))]
                          (if (ok? status)
                            (:ok status)
                            ps)))
        ws-snap (assoc ws0 :eval-module snapshot-eval)
        mod-input {:path path :text injected-text :is-open true}
        ws' (if (contains? (:ms ws-snap) path)
              (workspace/update-module ws-snap mod-input)
              (-> ws-snap
                  (workspace/add-module mod-input)
                  (workspace/eval-with-deps path)))
        m (-> ws' :ms (get path))]
    (when (and m (nil? (:err m)))
      {:module m
       :failures @failures})))

(defn- token-contains-caret? [x caret-id]
  (and (or (symbol? x) (keyword? x))
       (str/includes? (name x) caret-id)))

(defn- arg-key-caret-token-kind [ak caret-id]
  (cond
    (and (string? (:symbol ak))
         (str/includes? (:symbol ak) caret-id)) :symbol
    (and (string? (:keyword ak))
         (str/includes? (:keyword ak) caret-id)) :keyword
    :else nil))

(defn- arg-key-container [ak]
  (cond
    (contains? ak :list) :list
    (contains? ak :vec) :vec
    :else :bare))

(defn- split-sym-str [s]
  (let [last-slash (.lastIndexOf ^String s "/")]
    (if (> last-slash 0)
      (symbol (.substring ^String s 0 last-slash)
              (.substring ^String s (inc last-slash)))
      (symbol s))))

(defn- split-kw-str [s]
  (let [s (if (str/starts-with? s ":") (subs s 1) s)
        last-slash (.lastIndexOf ^String s "/")]
    (if (> last-slash 0)
      (keyword (.substring ^String s 0 last-slash)
               (.substring ^String s (inc last-slash)))
      (keyword s))))

(defn- extract-pattern-token
  "Extract the Symbol or Keyword from a rule pattern `pat` given its `container`
  (`:bare`, `:list`, or `:vec`), falling back to `ak` if `pat` is unavailable."
  [pat ak container tok-kind]
  (let [raw (when (some? pat)
              (let [pat (reify-term pat)]
                (if (= container :bare)
                  pat
                  (when (sequential? pat)
                    (first pat)))))]
    (cond
      (and (= tok-kind :symbol) (symbol? raw)) raw
      (and (= tok-kind :keyword) (keyword? raw)) raw
      (= tok-kind :symbol) (when-let [s (:symbol ak)] (split-sym-str s))
      (= tok-kind :keyword) (when-let [s (:keyword ak)] (split-kw-str s))
      :else nil)))

(defn- caret-prefix [caret-tok caret-id]
  (let [nm (name caret-tok)
        idx (str/index-of nm caret-id)]
    (when (some? idx)
      (subs nm 0 idx))))

(defn- explicit-ns-in-source?
  "Return true if the caret token in `text` at `position` is immediately preceded
  by a `/` namespace separator (e.g., `alias/fo|`)."
  [text position prefix caret-tok]
  (let [offset (line-col->offset text position)
        prefix-start (- offset (count prefix))]
    (and (or (symbol? caret-tok) (keyword? caret-tok))
         (> prefix-start 0)
         (= (.charAt ^String text (dec prefix-start)) \/))))

(defn- candidate-visible? [cand caret-tok explicit-ns? refer-map prefix caret-id]
  (when (or (symbol? cand) (keyword? cand))
    (let [cand-name (name cand)]
      (and (not (str/includes? cand-name caret-id))
           (str/starts-with? cand-name prefix)
           (cond
             (keyword? caret-tok)
             (and (keyword? cand)
                  (= (namespace cand) (namespace caret-tok)))

             (symbol? caret-tok)
             (and (symbol? cand)
                  (if explicit-ns?
                    (= (namespace cand) (namespace caret-tok))
                    (or (= (namespace cand) (namespace caret-tok))
                        (= (get refer-map cand-name) (namespace cand)))))

             :else false)))))

(defn- pd-entries
  "Collect visible `[k v]` rule entries from `pd` and its `:parent` chain.
  Closer frames shadow outer keys, and a base rule (`{}`) in a closer frame
  masks all outer frames (mirroring `pd-match`)."
  [pd]
  (loop [pd pd
         seen #{}
         acc []]
    (if (nil? pd)
      acc
      (let [here (for [[k v] pd
                       :when (and (map? k)
                                  (fn? v)
                                  (not (contains? seen k)))]
                   [k v])
            seen' (into seen (map first here))
            acc' (into acc here)]
        (if (and (contains? pd {}) (fn? (get pd {})))
          acc'
          (recur (:parent pd) seen' acc'))))))

(defn- ps-chain
  "Return the sequence of predstore maps starting at `ps` and following `:parent`."
  [ps]
  (take-while some? (iterate :parent ps)))

(defn- extract-from-pd [pd subj-key caret-tok pred text position refer-map caret-id]
  (let [tok-kind (arg-key-caret-token-kind subj-key caret-id)
        container (arg-key-container subj-key)
        prefix (caret-prefix caret-tok caret-id)]
    (when (and pd tok-kind (some? prefix))
      (let [explicit-ns? (explicit-ns-in-source? text position prefix caret-tok)]
        (for [[k v] (pd-entries pd)
              :when (and (not (:reject? (meta v)))
                         (= (arg-key-container k) container)
                         (contains? k tok-kind))
              :let [head (:head (meta v))
                    pat (when (sequential? head) (second head))
                    cand (extract-pattern-token pat k container tok-kind)]
              :when (candidate-visible? cand caret-tok explicit-ns? refer-map prefix caret-id)]
          {:cand cand
           :pred pred
           :caret-tok caret-tok
           :prefix prefix
           :explicit-ns? explicit-ns?})))))

(defn- extract-from-eq [goal text position refer-map caret-id]
  (let [[pred lhs rhs] goal
        lhs (reify-term lhs)
        rhs (reify-term rhs)
        [caret-tok cand] (cond
                           (and (token-contains-caret? lhs caret-id)
                                (or (symbol? rhs) (keyword? rhs)))
                           [lhs rhs]

                           (and (token-contains-caret? rhs caret-id)
                                (or (symbol? lhs) (keyword? lhs)))
                           [rhs lhs]

                           :else [nil nil])]
    (when (and caret-tok cand)
      (let [prefix (caret-prefix caret-tok caret-id)
            explicit-ns? (explicit-ns-in-source? text position prefix caret-tok)]
        (when (candidate-visible? cand caret-tok explicit-ns? refer-map prefix caret-id)
          [{:cand cand
            :pred pred
            :caret-tok caret-tok
            :prefix prefix
            :explicit-ns? explicit-ns?}])))))

(defn- extract-from-translations [ps statement text position refer-map caret-id]
  (let [stmt-key (arg-key statement)
        tok-kind (arg-key-caret-token-kind stmt-key caret-id)
        container (arg-key-container stmt-key)]
    (when tok-kind
      (let [caret-tok (extract-pattern-token statement stmt-key container tok-kind)
            prefix (when caret-tok (caret-prefix caret-tok caret-id))]
        (when (and caret-tok (some? prefix))
          (let [explicit-ns? (explicit-ns-in-source? text position prefix caret-tok)]
            (for [frame-ps (ps-chain ps)
                  [ps-key bodies] frame-ps
                  :when (and (map? ps-key) (contains? ps-key :translations))
                  :let [tk (:translations ps-key)]
                  :when (and (map? tk)
                             (= (arg-key-container tk) container)
                             (contains? tk tok-kind))
                  body bodies
                  :let [pat (:head (meta body))
                        cand (extract-pattern-token pat tk container tok-kind)]
                  :when (candidate-visible? cand caret-tok explicit-ns? refer-map prefix caret-id)]
              {:cand cand
               :pred nil
               :caret-tok caret-tok
               :prefix prefix
               :explicit-ns? explicit-ns?})))))))

(defn- extract-from-undefined-pred [goal ps text position refer-map caret-id]
  (let [caret-tok (reify-term (first goal))
        arity (dec (count goal))
        prefix (when (token-contains-caret? caret-tok caret-id)
                 (caret-prefix caret-tok caret-id))]
    (when (and (some? prefix) (symbol? caret-tok))
      (let [explicit-ns? (explicit-ns-in-source? text position prefix caret-tok)]
        (for [frame-ps (ps-chain ps)
              [ps-key _pd] frame-ps
              :when (and (map? ps-key)
                         (string? (:name ps-key))
                         (= (:arity ps-key) arity))
              :let [cand (split-sym-str (:name ps-key))]
              :when (candidate-visible? cand caret-tok explicit-ns? refer-map prefix caret-id)]
          {:cand cand
           :pred nil
           :caret-tok caret-tok
           :prefix prefix
           :explicit-ns? explicit-ns?})))))

(defn- extract-from-goal-failure [{:keys [goal ps rule]} text position refer-map caret-id]
  (let [pk (pred-key goal)]
    (cond
      (= pk {:name "y0.core/=" :arity 2})
      (extract-from-eq goal text position refer-map caret-id)

      (and (nil? rule) (seq goal) (token-contains-caret? (reify-term (first goal)) caret-id))
      (extract-from-undefined-pred goal ps text position refer-map caret-id)

      (>= (count goal) 2)
      (let [subj (reify-term (second goal))
            subj-key (arg-key subj)
            tok-kind (arg-key-caret-token-kind subj-key caret-id)
            container (arg-key-container subj-key)]
        (when tok-kind
          (let [caret-tok (extract-pattern-token subj subj-key container tok-kind)
                pd (lookup-pd ps pk)]
            (when (and caret-tok pd)
              (extract-from-pd pd subj-key caret-tok (first goal)
                               text position refer-map caret-id))))))))

(defn extract-candidates
  "Given a sequence of failure events from `analyze-with-caret`, return a
  sequence of raw candidate maps `{:cand :pred :caret-tok :prefix :explicit-ns?}`."
  [failures text position refer-map caret-id]
  (mapcat (fn [{:keys [kind] :as event}]
            (case kind
              :goal (extract-from-goal-failure event text position refer-map caret-id)
              :translation (extract-from-translations (:ps event) (:statement event)
                                                      text position refer-map caret-id)
              nil))
          failures))

(def token-type->completion-kind
  {"variable"      (:variable coercer/completion-item-kind->enum-val)
   "parameter"     (:variable coercer/completion-item-kind->enum-val)
   "function"      (:function coercer/completion-item-kind->enum-val)
   "method"        (:method coercer/completion-item-kind->enum-val)
   "property"      (:property coercer/completion-item-kind->enum-val)
   "enumMember"    (:enummember coercer/completion-item-kind->enum-val)
   "type"          (:class coercer/completion-item-kind->enum-val)
   "class"         (:class coercer/completion-item-kind->enum-val)
   "struct"        (:struct coercer/completion-item-kind->enum-val)
   "interface"     (:interface coercer/completion-item-kind->enum-val)
   "namespace"     (:module coercer/completion-item-kind->enum-val)
   "keyword"       (:keyword coercer/completion-item-kind->enum-val)
   "typeParameter" (:typeparameter coercer/completion-item-kind->enum-val)})

(defn- infer-kind [lss cand pred]
  (let [from-lss (when (and lss pred)
                   (try
                     (let [synth (with-meta (if (symbol? cand) cand 'cand)
                                   {:matches (atom {pred {}})})
                           tt (lss synth :token-type)]
                       (get token-type->completion-kind tt))
                     (catch Exception _ nil)))]
    (or from-lss
        (when (keyword? cand)
          (:keyword coercer/completion-item-kind->enum-val)))))

(defn- escape-snippet [s]
  (-> s
      (str/replace "\\" "\\\\")
      (str/replace "$" "\\$")
      (str/replace "}" "\\}")))

(defn format-completion-items
  "Convert raw candidate maps into deduplicated, sorted LSP CompletionItem maps
  with wire-format integer `:kind`, exact `:text-edit`, and (when a non-empty
  `:suffix` was used and `snippet-support?` is true) snippet cursor placement
  after the identifier and before the suffix (`<ident>$0<suffix>`)."
  ([candidates lss position]
   (format-completion-items candidates lss position false))
  ([candidates lss {:keys [line character]} snippet-support?]
   (->> candidates
        (map (fn [{:keys [cand pred prefix explicit-ns? suffix]}]
               (let [suffix (or suffix "")
                     has-suffix? (pos? (count suffix))
                     bare-kw? (and (keyword? cand) (not explicit-ns?))
                     base-label (if bare-kw?
                                  (str ":" (name cand))
                                  (name cand))
                     label (str base-label suffix)
                     new-text (if (and has-suffix? snippet-support?)
                                (str (escape-snippet base-label)
                                     "$0"
                                     (escape-snippet suffix))
                                label)
                     start-char (max 0 (- character
                                          (count prefix)
                                          (if bare-kw? 1 0)))
                     kind (infer-kind lss cand pred)]
                 [base-label
                  (cond-> {:label label
                           :text-edit {:range {:start {:line line :character start-char}
                                               :end {:line line :character character}}
                                       :new-text new-text}}
                    has-suffix? (assoc :filter-text base-label)
                    (and has-suffix? snippet-support?) (assoc :insert-text-format 2)
                    kind (assoc :kind kind))])))
        (reduce (fn [acc [base-label item]]
                  (let [existing (get acc base-label)]
                    (cond
                      (nil? existing) (assoc acc base-label item)
                      (and (= (:label existing) (:label item))
                           (nil? (:kind existing))
                           (some? (:kind item))) (assoc acc base-label item)
                      :else acc)))
                {})
        vals
        (sort-by :label)
        vec)))

(defn complete
  "Compute LSP CompletionItem maps for `path` at 0-based LSP `position` using
  `caret-id`, trying each suffix in `suffixes` (in order) and merging results."
  ([ctx path position caret-id]
   (complete ctx path position caret-id [""] false))
  ([{:keys [lang-map] :as ctx} path position caret-id suffixes snippet-support?]
   (let [{:keys [text lang]} (get-module ctx path)]
     (if (or (nil? text) (not caret-id))
       []
       (let [suffixes (if (seq suffixes) suffixes [""])
             results (for [suffix suffixes
                           :let [injected (inject-caret text position caret-id suffix)
                                 analysis (analyze-with-caret ctx path injected)]
                           :when analysis]
                       (let [{:keys [module failures]} analysis
                             refer-map (or (-> module :statements meta :refer-map) {})
                             cands (extract-candidates failures text position refer-map caret-id)]
                         {:lang (or (:lang module) lang)
                          :candidates (map #(assoc % :suffix suffix) cands)}))
             resolved-lang (or (:lang (first results)) lang)
             lss (get-in lang-map [resolved-lang :lss])
             all-candidates (mapcat :candidates results)]
         (format-completion-items all-candidates lss position snippet-support?))))))
