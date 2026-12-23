(ns y0.instaparser
  (:require
   [clojure.string :as str]
   [instaparse.core :as insta]
   [y0.location-util :refer [encode-file-pos]]
   [y0.status :refer [let-s ok ok?]]
   [y0.term-utils :refer [postwalk-meta postwalk-with-meta]]))

(def layout-separator "--layout--")

(defn- make-layout-skipper [layout-grammar layout-parser]
  (let [start-name (name (:start-production layout-parser))
        ws-probe (insta/parser (str "__y0_layout_probe__ = " start-name " !\"\"\n" layout-grammar))
        skip-once (fn [text start end]
                    (if (>= start end)
                      start
                      (let [sub (subs text start end)
                            res (ws-probe sub)
                            k (:index (insta/get-failure res))]
                        (loop [k k]
                          (cond
                            (<= k 0) start
                            (not (insta/failure? (layout-parser (subs sub 0 k)))) (+ start k)
                            :else (recur (dec k)))))))]
    (fn [text start end]
      (loop [pos start]
        (let [next-pos (skip-once text pos end)]
          (if (> next-pos pos)
            (recur next-pos)
            pos))))))

(defn- trim-leading-layout [tree text skip-layout]
  (if (or (nil? skip-layout) (insta/failure? tree))
    tree
    (let [cache (atom {})
          text-len (count text)
          skip-from (fn [start end]
                      (if (>= start end)
                        start
                        (let [trimmed (if-let [cached (get @cache start)]
                                        cached
                                        (let [v (skip-layout text start text-len)]
                                          (swap! cache assoc start v)
                                          v))]
                          (min trimmed end))))]
      (postwalk-meta
       (fn [{:instaparse.gll/keys [start-index end-index] :as m}]
         (if (and (some? start-index) (some? end-index))
           (assoc m :instaparse.gll/start-index (skip-from start-index end-index))
           m))
       tree))))

(defn- parser-with-line-nums
  ([parser]
   (parser-with-line-nums parser nil))
  ([parser skip-layout]
   (fn [text]
     (let [tree (-> (parser text)
                    (trim-leading-layout text skip-layout))]
       (insta/add-line-and-column-info-to-metadata text tree)))))

(defn instaparse-grammar [grammar]
  (if (str/includes? grammar layout-separator)
    (let [index (str/index-of grammar layout-separator)
          layout-grammar (subs grammar (+ index (count layout-separator)))
          layout-parser (insta/parser layout-grammar)
          skip-layout (make-layout-skipper layout-grammar layout-parser)
          grammar (subs grammar 0 index)]
      (parser-with-line-nums (insta/parser grammar :auto-whitespace layout-parser) skip-layout))
    (parser-with-line-nums (insta/parser grammar))))

(defn add-locations [tree path]
  (postwalk-meta (fn [loc]
                   {:path path
                    :start (+ (* (get loc :instaparse.gll/start-line 0) 1000000) (get loc :instaparse.gll/start-column 0))
                    :end (+ (* (get loc :instaparse.gll/end-line 0) 1000000) (get loc :instaparse.gll/end-column 0))}) tree))

(defn- check-form [form]
  (let [[kw arg & others] form]
    (cond
      (not (empty? others)) (throw (Exception. (str kw " node should contain one element but has " (-> others count inc))))
      (not (string? arg)) (throw (Exception. (str kw " node should contain a single string. Found: " arg)))
      :else form)))

(defn symbolize
  ([node ns identifier-keywords]
   (if (keyword? identifier-keywords)
     (symbolize node ns #{identifier-keywords} true)
     (symbolize node ns identifier-keywords false)))
  ([node ns identifier-keywords extract-sym]
   (if (vector? node)
     (let [[kw name] node]
       (if
        (contains? identifier-keywords kw)
         (let [_ (check-form node)]
           (if extract-sym
             (with-meta (symbol ns name) (meta node))
             [kw (with-meta (symbol ns name) (meta node))]))
         node))
     node)))

(defn extract-deps [node coll-atom kw ns resolve errs]
  (if (vector? node)
    (let [[kw' module] node]
      (if (= kw' kw)
        (let [status (resolve module)
              path (if (ok? status)
                     (str (:ok status))
                     (do
                       (swap! errs conj (:err status))
                       module))]
          (check-form node)
          (swap! coll-atom conj path)
          [kw (symbol ns path)])
        node))
    node))

(defn convert-int-node [node]
  (if (vector? node)
    (let [[kw val] node]
      (if (= kw :int)
        (let [_ (check-form node)]
          [kw (java.lang.Integer/parseInt val)])
        node))
    node))

(defn convert-float-node [node]
  (if (vector? node)
    (let [[kw val] node]
      (if (= kw :float)
        (let [_ (check-form node)]
          [kw (java.lang.Double/parseDouble val)])
        node))
    node))

(defn- unescape-string [s]
  (let [inner (subs s 1 (dec (count s)))
        sb (StringBuilder.)]
    (loop [i 0]
      (if (>= i (count inner))
        (.toString sb)
        (let [ch (.charAt inner i)]
          (if (and (= ch \\) (< (inc i) (count inner)))
            (let [nxt (.charAt inner (inc i))]
              (.append sb (case nxt
                            \n \newline
                            \r \return
                            \t \tab
                            \\ \\
                            \" \"
                            nxt))
              (recur (+ i 2)))
            (do
              (.append sb ch)
              (recur (inc i)))))))))

(defn convert-string-node [node]
  (if (vector? node)
    (let [[kw val] node]
      (if (= kw :string)
        (let [_ (check-form node)]
          [kw (if (and (>= (count val) 2)
                       (= (.charAt val 0) \")
                       (= (.charAt val (dec (count val))) \"))
                (unescape-string val)
                val)])
        node))
    node))

(defn instaparser [grammar id-kws dep-kw extra-deps]
  (let [parser (instaparse-grammar grammar)]
    (fn parse [path text resolve]
      (let [wrap-parse (fn [func & args]
                         (try
                           (let [ret (apply func args)]
                             (if (insta/failure? ret)
                               (let [{:keys [column line]} (insta/get-failure ret)
                                     pos (encode-file-pos line column)]
                                 {:err (with-meta ["Syntax error"]
                                         {:path path
                                          :start pos
                                          :end pos})})
                               (ok ret)))
                           (catch Exception e {:err [(.getMessage e)]})))]
        (let-s [parse-tree (wrap-parse parser text)]
               (let [statements (drop 1 parse-tree)
                     deps-atom (atom nil)
                     errs (atom [])
                     statements (add-locations statements path)
                     statements (vec (postwalk-with-meta
                                      #(-> %
                                           (symbolize path id-kws)
                                           (extract-deps deps-atom dep-kw
                                                         path resolve errs)
                                           convert-int-node
                                           convert-float-node
                                           convert-string-node) statements))
                     deps (-> @deps-atom
                              (concat extra-deps)
                              vec)]
                 (if (seq @errs)
                   {:err (first @errs)}
                   (ok [statements deps]))))))))