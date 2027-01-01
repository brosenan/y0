(ns d0.llvm.codegen
  "Compile a statically-typed subset of Clojure (as emitted by D0 with
  `d0.compile-time/*emit-d0-types*` bound to true) into textual LLVM 15+ IR
  using opaque pointers (`ptr`) and explicit heap allocation/deallocation."
  (:require [clojure.string :as str]))

;; ============================================================================
;; Default D0 intrinsic return types (for d0.compile-time/*intrinsic-return-types*)
;; ============================================================================

(def default-intrinsic-return-types
  "Map of `[ns-str fn-str]` -> D0 type descriptor for LLVM runtime intrinsics."
  {["llvm" "free"]        {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "free_sized"]  {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "load_tag"]    {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "sentinel"]    {:kind :java :class "llvm.ptr"}
   ["llvm" "field_addr"]  {:kind :java :class "llvm.ptr"}
   ["llvm" "box_i64"]     {:kind :java :class "llvm.ptr"}
   ["llvm" "box_f64"]     {:kind :java :class "llvm.ptr"}
   ["llvm" "box_bool"]    {:kind :java :class "llvm.ptr"}
   ["llvm" "box_ptr"]     {:kind :java :class "llvm.ptr"}
   ["llvm" "deref_i64"]   {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "deref_f64"]   {:kind :primitive :name 'd0.core/Float64}
   ["llvm" "deref_bool"]  {:kind :primitive :name 'd0.core/Bool}
   ["llvm" "deref_ptr"]   {:kind :java :class "llvm.ptr"}
   ["llvm" "str_len"]     {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "str_eq"]      {:kind :primitive :name 'd0.core/Bool}
   ["llvm" "str_cmp"]     {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "str_concat"]  {:kind :primitive :name 'd0.core/String}
   ["llvm" "str_free"]    {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "print_str"]   {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "write_str"]   {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "i64_to_str"]  {:kind :primitive :name 'd0.core/String}
   ["llvm" "f64_to_str"]  {:kind :primitive :name 'd0.core/String}
   ["llvm" "input_str"]   {:kind :java :class "llvm.ptr"}
   ["llvm" "is_null"]     {:kind :primitive :name 'd0.core/Bool}
   ["llvm" "null_ptr"]    {:kind :java :class "llvm.ptr"}
   ["llvm" "assert_true"] {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "noop"]        {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "i64_to_f64"]  {:kind :primitive :name 'd0.core/Float64}
   ["llvm" "f64_to_i64"]  {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "arr_alloc"]        {:kind :java :class "llvm.ptr"}
   ["llvm" "arr_free"]         {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "arr_len"]          {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "arr_check_bounds"] {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "arr_addr_8"]       {:kind :java :class "llvm.ptr"}
   ["llvm" "arr_addr_1"]       {:kind :java :class "llvm.ptr"}
   ["llvm" "arr_load_i64"]     {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "arr_load_f64"]     {:kind :primitive :name 'd0.core/Float64}
   ["llvm" "arr_load_bool"]    {:kind :primitive :name 'd0.core/Bool}
   ["llvm" "arr_load_ptr"]     {:kind :java :class "llvm.ptr"}
   ["llvm" "arr_store_i64"]    {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "arr_store_f64"]    {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "arr_store_bool"]   {:kind :primitive :name 'd0.core/Int64}
   ["llvm" "arr_store_ptr"]    {:kind :primitive :name 'd0.core/Int64}})

;; ============================================================================
;; Type representation & LLVM type mapping
;; ============================================================================

(defn- record-ty? [ty]
  (and (vector? ty) (= (first ty) :record)))

(defn- ptr-like? [ty]
  (or (= ty :ptr) (= ty :string) (record-ty? ty)))

(defn ty->llvm
  "Map a logical codegen type to an LLVM IR type string."
  [ty]
  (cond
    (= ty :i64)    "i64"
    (= ty :f64)    "double"
    (= ty :bool)   "i1"
    (= ty :string) "ptr"
    (= ty :ptr)    "ptr"
    (= ty :void)   "i64"
    (record-ty? ty) "ptr"
    :else          "ptr"))

(defn- default-val-for-ty [ty]
  (case (ty->llvm ty)
    "i64"    "0"
    "double" "0.0"
    "i1"     "false"
    "ptr"    "null"))

(defn- meta->ty
  "Extract logical codegen type from Clojure metadata (`:d0/type` preferred,
  falling back to `:tag`). Returns nil if unannotated."
  [m records]
  (when m
    (if (contains? m :d0/type)
      (let [dt (:d0/type m)]
        (cond
          (#{:i8 :i16 :i32 :i64 :u8 :u16 :u32 :u64} dt) :i64
          (#{:f32 :f64} dt) :f64
          (= dt :bool) :bool
          (= dt :string) :string
          (= dt :ptr) :ptr
          (= dt :void) :i64
          (and (vector? dt) (= (first dt) :record)) dt
          (and (vector? dt) (= (first dt) :java))
          (if (= (second dt) "java.lang.Void") :i64 :ptr)
          :else :ptr))
      (when-let [tag (:tag m)]
        (cond
          (#{'long 'int 'short 'byte 'Long 'Integer} tag) :i64
          (#{'double 'float 'Double 'Float} tag) :f64
          (#{'boolean 'Boolean} tag) :bool
          (#{'String 'java.lang.String} tag) :string
          (and (symbol? tag) (contains? records tag)) [:record tag]
          :else nil)))))

(defn- sanitize-ident
  "Turn an arbitrary Clojure symbol name into a valid LLVM identifier suffix."
  [s]
  (let [raw (str/replace (str s) #"[^A-Za-z0-9_]"
                         (fn [ch]
                           (case ch
                             "-" "_"
                             "?" "_Q_"
                             "!" "_B_"
                             "*" "_S_"
                             "+" "_P_"
                             "/" "_D_"
                             ">" "_GT_"
                             "<" "_LT_"
                             "=" "_EQ_"
                             (format "_%02x_" (int (.charAt ^String ch 0))))))]
    (if (or (empty? raw) (Character/isDigit (.charAt ^String raw 0)))
      (str "n_" raw)
      raw)))

(defn- llvm-escape-bytes
  "Format a UTF-8 byte array as an LLVM IR `c\"...\"` string literal with NUL."
  [^bytes bs]
  (let [sb (StringBuilder. "c\"")]
    (dotimes [i (alength bs)]
      (let [b (bit-and (aget bs i) 0xff)]
        (if (and (>= b 32) (< b 127) (not= b 34) (not= b 92))
          (.append sb (char b))
          (.append sb (format "\\%02X" b)))))
    (.append sb "\\00\"")
    (.toString sb)))

(defn- format-double
  "Format a JVM double as an exact LLVM IR double literal (hex float avoids
  any decimal rounding ambiguity or NaN/Inf formatting issues)."
  [^double d]
  (let [bits (Double/doubleToRawLongBits d)]
    (format "0x%016X" bits)))

;; ============================================================================
;; Module state & instruction emission helpers
;; ============================================================================

(defn- make-mod-state []
  (atom {:records {}        ;; rec-sym -> {:name :llvm-name :fields [...] :field-map {...}}
         :record-order []   ;; [rec-sym ...]
         :fns {}            ;; fn-sym -> {:llvm-name :param-tys [...] :ret-ty ty}
         :used-globals #{"main" "neutrino_alloc" "neutrino_free"
                         "neutrino_str_lit" "neutrino_str_len"
                         "neutrino_str_eq" "neutrino_str_concat"
                         "neutrino_str_free" "neutrino_print_str"
                         "neutrino_write_str" "neutrino_i64_to_str"
                         "neutrino_f64_to_str"
                         "neutrino_input_str" "neutrino_assert_fail"
                         "neutrino_arr_alloc" "neutrino_arr_free"
                         "neutrino_arr_oob" "printf"}
         :strings []        ;; [{:global "@.str.0" :bytes byte[] :len n}]
         :string-map {}     ;; str -> {:global :len}
         :sentinels #{}     ;; #{tag-long ...}
         :needs-printf? false}))

(defn- alloc-global-name! [mod-state prefix sym]
  (let [base (str prefix (sanitize-ident (name sym)))]
    (loop [candidate base
           n 1]
      (if (contains? (:used-globals @mod-state) candidate)
        (recur (str base "_" n) (inc n))
        (do
          (swap! mod-state update :used-globals conj candidate)
          candidate)))))

(defn- intern-string! [mod-state ^String s]
  (if-let [existing (get-in @mod-state [:string-map s])]
    existing
    (let [bs (.getBytes s "UTF-8")
          idx (count (:strings @mod-state))
          gname (str "@.str." idx)
          entry {:global gname :bytes bs :len (alength bs)}]
      (swap! mod-state (fn [m]
                         (-> m
                             (update :strings conj entry)
                             (assoc-in [:string-map s] entry))))
      entry)))

(defn- intern-sentinel! [mod-state tag]
  (let [t (long tag)]
    (swap! mod-state update :sentinels conj t)
    (str "@.sentinel." (if (neg? t) (str "neg_" (- t)) (str t)))))

(defn- record-sizeof-expr [rec-info]
  (format "ptrtoint (ptr getelementptr (%s, ptr null, i32 1) to i64)"
          (:llvm-name rec-info)))

;; Per-function builder state
(defn- make-fn-builder []
  (atom {:next-reg 0
         :next-lbl 0
         :entry-allocas []  ;; ["  %slot = alloca i64" ...]
         :instrs []         ;; ["entry:" "  %t0 = ..." ...]
         :cur-lbl "entry"}))

(defn- fresh-reg! [fb prefix]
  (let [n (:next-reg (swap! fb update :next-reg inc))]
    (str "%" prefix "." n)))

(defn- fresh-lbl! [fb prefix]
  (let [n (:next-lbl (swap! fb update :next-lbl inc))]
    (str prefix "." n)))

(defn- emit! [fb line]
  (swap! fb update :instrs conj (str "  " line)))

(defn- emit-alloca! [fb name llvm-ty]
  (swap! fb update :entry-allocas conj (str "  " name " = alloca " llvm-ty)))

(defn- emit-label! [fb lbl]
  (swap! fb (fn [s]
              (-> s
                  (update :instrs conj (str lbl ":"))
                  (assoc :cur-lbl lbl)))))

(defn- current-label [fb]
  (:cur-lbl @fb))

;; ============================================================================
;; Form predicates & normalization
;; ============================================================================

(defn- head-name [form]
  (when (and (seq? form) (symbol? (first form)))
    (name (first form))))

(defn- head-full [form]
  (when (and (seq? form) (symbol? (first form)))
    (let [s (first form)]
      (if (namespace s)
        (str (namespace s) "/" (name s))
        (name s)))))

(defn- defrecord-form? [form]
  (contains? #{"defrecord" "clojure.core/defrecord"} (head-full form)))

(defn- declare-form? [form]
  (contains? #{"declare" "clojure.core/declare"} (head-full form)))

(defn- defn-form? [form]
  (contains? #{"defn" "clojure.core/defn"} (head-full form)))

(defn- let-form? [form]
  (contains? #{"let" "clojure.core/let"} (head-full form)))

(defn- field-access-form? [form]
  (and (seq? form)
       (= (count form) 2)
       (symbol? (first form))
       (nil? (namespace (first form)))
       (str/starts-with? (name (first form)) ".")
       (not= (name (first form)) ".")))

(defn- field-access-name [sym]
  (let [s (name sym)]
    (if (str/starts-with? s ".-")
      (subs s 2)
      (subs s 1))))

(defn- has-recur? [form]
  (cond
    (not (seq? form)) false
    (= (first form) 'recur) true
    (defn-form? form) false
    :else (boolean (some has-recur? form))))

;; ============================================================================
;; Pass 1: Collect defrecord layouts and defn signatures
;; ============================================================================

(defn- register-record! [mod-state form]
  (let [[_ rec-sym fields-vec] form
        recs (:records @mod-state)
        fields (vec (map-indexed
                     (fn [idx fsym]
                       (let [ty (or (meta->ty (meta fsym) recs) :i64)]
                         {:idx idx
                          :sym fsym
                          :name (name fsym)
                          :ty ty}))
                     fields-vec))
        llvm-name (str "%rec." (sanitize-ident (name rec-sym)))
        entry {:name rec-sym
               :llvm-name llvm-name
               :fields fields
               :field-map (into {} (map (juxt :name identity) fields))}]
    (swap! mod-state (fn [m]
                       (-> m
                           (assoc-in [:records rec-sym] entry)
                           (update :record-order conj rec-sym))))))

(defn- parse-defn
  "Extract `{:name :params :body :ret-meta}` from `(defn name [params] body)`
  (allowing optional docstring)."
  [form]
  (let [[_ fn-sym & more] form
        more (if (string? (first more)) (rest more) more)
        [params & body-forms] more
        body (if (= (count body-forms) 1)
               (first body-forms)
               (cons 'do body-forms))]
    {:name fn-sym
     :params params
     :body body
     :ret-meta (or (meta params) (meta fn-sym))}))

(defn- infer-form-ty
  "Lightweight static type inference for defn return types when metadata is
  absent (e.g. hand-written Clojure tests without `:d0/type`)."
  [form env records fns]
  (cond
    (integer? form) :i64
    (float? form) :f64
    (boolean? form) :bool
    (string? form) :string
    (nil? form) :ptr
    (symbol? form) (or (meta->ty (meta form) records)
                       (get env form)
                       :i64)
    (seq? form)
    (or (meta->ty (meta form) records)
        (let [h (first form)
              hn (when (symbol? h) (name h))
              hns (when (symbol? h) (namespace h))]
          (cond
            (= h 'new) [:record (second form)]
            (let-form? form)
            (let [[_ bs & body] form
                  env' (reduce (fn [e [b v]]
                                 (assoc e b (or (meta->ty (meta b) records)
                                                (infer-form-ty v e records fns))))
                               env (partition 2 bs))]
              (infer-form-ty (last body) env' records fns))
            (= h 'do) (infer-form-ty (last (rest form)) env records fns)
            (= h 'if) (let [t1 (infer-form-ty (nth form 2) env records fns)]
                        (if (= t1 :recur)
                          (if (> (count form) 3)
                            (infer-form-ty (nth form 3) env records fns)
                            :i64)
                          t1))
            (= h 'recur) :recur
            (#{"=" "not=" "<" "<=" ">" ">=" "and" "or" "not"} hn) :bool
            (#{"+" "-" "*" "/" "rem" "min" "max"} hn)
            (let [ts (map #(infer-form-ty % env records fns) (rest form))]
              (if (some #(= % :f64) ts) :f64 :i64))
            (= hns "llvm")
            (case hn
              ("as_ptr") (or (meta->ty (meta form) records) :ptr)
              ("sentinel" "field_addr" "box_i64" "box_f64" "box_bool" "box_ptr"
               "deref_ptr" "input_str" "null_ptr"
               "arr_alloc" "arr_addr_8" "arr_addr_1" "arr_load_ptr") :ptr
              ("str_concat" "i64_to_str" "f64_to_str") :string
              ("str_eq" "deref_bool" "is_null" "arr_load_bool") :bool
              ("deref_f64" "i64_to_f64" "arr_load_f64") :f64
              :i64)
            (field-access-form? form)
            (let [target-ty (or (meta->ty {:d0/type (:d0/target-type (meta form))} records)
                                (infer-form-ty (second form) env records fns))
                  fname (field-access-name h)]
              (if (record-ty? target-ty)
                (or (:ty (get-in records [(second target-ty) :field-map fname])) :i64)
                :i64))
            (contains? fns h) (:ret-ty (get fns h))
            :else :i64)))
    :else :i64))

(defn- register-fn-signature! [mod-state form]
  (let [{:keys [name params body ret-meta]} (parse-defn form)
        recs (:records @mod-state)
        param-tys (mapv #(or (meta->ty (meta %) recs) :i64) params)
        env (zipmap params param-tys)
        ret-ty (or (meta->ty ret-meta recs)
                   (let [t (infer-form-ty body env recs (:fns @mod-state))]
                     (if (= t :recur) :i64 t)))
        llvm-name (str "@" (alloc-global-name! mod-state "fn_" name))]
    (swap! mod-state assoc-in [:fns name]
           {:name name
            :llvm-name llvm-name
            :param-tys param-tys
            :ret-ty ret-ty})))

;; ============================================================================
;; Pass 2: Expression codegen
;; ============================================================================

(declare compile-expr)

(defn- coerce-val
  "Coerce a compiled value `{:val :ty}` to `target-ty` if needed."
  [res target-ty fb]
  (let [{:keys [val ty]} res]
    (cond
      (or (nil? target-ty) (= ty target-ty))
      res

      (and (ptr-like? ty) (ptr-like? target-ty))
      (assoc res :ty target-ty)

      (and (= ty :i64) (= target-ty :f64))
      (let [r (fresh-reg! fb "fconv")]
        (emit! fb (format "%s = sitofp i64 %s to double" r val))
        {:val r :ty :f64 :terminated? false})

      (and (= ty :f64) (= target-ty :i64))
      (let [r (fresh-reg! fb "iconv")]
        (emit! fb (format "%s = fptosi double %s to i64" r val))
        {:val r :ty :i64 :terminated? false})

      (and (= ty :bool) (= target-ty :i64))
      (let [r (fresh-reg! fb "zext")]
        (emit! fb (format "%s = zext i1 %s to i64" r val))
        {:val r :ty :i64 :terminated? false})

      (and (= ty :i64) (= target-ty :bool))
      (let [r (fresh-reg! fb "tobool")]
        (emit! fb (format "%s = icmp ne i64 %s, 0" r val))
        {:val r :ty :bool :terminated? false})

      (and (ptr-like? ty) (= target-ty :bool))
      (let [r (fresh-reg! fb "nn")]
        (emit! fb (format "%s = icmp ne ptr %s, null" r val))
        {:val r :ty :bool :terminated? false})

      :else
      (throw (ex-info (str "Cannot coerce LLVM value of type " ty " to " target-ty)
                      {:from ty :to target-ty :val val})))))

(defn- unify-branch-types [t1 t2]
  (cond
    (= t1 t2) t1
    (and (ptr-like? t1) (ptr-like? t2)) :ptr
    (and (#{:i64 :f64} t1) (#{:i64 :f64} t2)) :f64
    :else (throw (ex-info (str "Incompatible if-branch types: " t1 " vs " t2)
                          {:t1 t1 :t2 t2}))))

(defn- compile-if [cond-form then-form else-form ctx]
  (let [{:keys [fb]} ctx
        c-res (compile-expr cond-form ctx)]
    (if (:terminated? c-res)
      c-res
      (let [c-bool (coerce-val c-res :bool fb)
            then-lbl (fresh-lbl! fb "then")
            else-lbl (fresh-lbl! fb "else")
            merge-lbl (fresh-lbl! fb "merge")]
        (emit! fb (format "br i1 %s, label %%%s, label %%%s"
                          (:val c-bool) then-lbl else-lbl))
        (emit-label! fb then-lbl)
        (let [t-res (compile-expr then-form ctx)
              t-end (current-label fb)
              t-live? (not (:terminated? t-res))]
          (when t-live?
            (emit! fb (format "br label %%%s" merge-lbl)))
          (emit-label! fb else-lbl)
          (let [e-res (if (some? else-form)
                        (compile-expr else-form ctx)
                        {:val (default-val-for-ty (or (:ty t-res) :i64))
                         :ty (or (:ty t-res) :i64)
                         :terminated? false})
                e-end (current-label fb)
                e-live? (not (:terminated? e-res))]
            (when e-live?
              (emit! fb (format "br label %%%s" merge-lbl)))
            (cond
              (and (not t-live?) (not e-live?))
              {:val nil :ty nil :terminated? true}

              (and t-live? (not e-live?))
              (do
                (emit-label! fb merge-lbl)
                {:val (:val t-res) :ty (:ty t-res) :terminated? false})

              (and (not t-live?) e-live?)
              (do
                (emit-label! fb merge-lbl)
                {:val (:val e-res) :ty (:ty e-res) :terminated? false})

              :else
              (let [m-ty (unify-branch-types (:ty t-res) (:ty e-res))]
                (if (and (= (ty->llvm (:ty t-res)) (ty->llvm m-ty))
                         (= (ty->llvm (:ty e-res)) (ty->llvm m-ty)))
                  (let [phi (fresh-reg! fb "ifv")]
                    (emit-label! fb merge-lbl)
                    (emit! fb (format "%s = phi %s [ %s, %%%s ], [ %s, %%%s ]"
                                      phi (ty->llvm m-ty)
                                      (:val t-res) t-end
                                      (:val e-res) e-end))
                    {:val phi :ty m-ty :terminated? false})
                  ;; Mixed i64/f64 branch conversion: unlikely in Neutrino, handle cleanly
                  (throw (ex-info "Mixed numeric types in if branches not supported directly"
                                  {:then-ty (:ty t-res) :else-ty (:ty e-res)})))))))))))

(defn- compile-let [bindings body-forms ctx]
  (loop [bs (partition 2 bindings)
         cur-ctx ctx]
    (if (empty? bs)
      (loop [forms body-forms
             last-res {:val "0" :ty :i64 :terminated? false}]
        (if (empty? forms)
          last-res
          (let [r (compile-expr (first forms) cur-ctx)]
            (if (:terminated? r)
              r
              (recur (rest forms) r)))))
      (let [[bsym vform] (first bs)
            v-res (compile-expr vform cur-ctx)]
        (if (:terminated? v-res)
          v-res
          (let [recs (:records @(:mod-state cur-ctx))
                declared-ty (meta->ty (meta bsym) recs)
                v-res' (if declared-ty
                         (coerce-val v-res declared-ty (:fb cur-ctx))
                         v-res)]
            (recur (rest bs)
                   (assoc-in cur-ctx [:env bsym] {:val (:val v-res')
                                                  :ty (:ty v-res')}))))))))

(defn- compile-do [forms ctx]
  (if (empty? forms)
    {:val "0" :ty :i64 :terminated? false}
    (loop [xs forms
           last-res {:val "0" :ty :i64 :terminated? false}]
      (if (empty? xs)
        last-res
        (let [r (compile-expr (first xs) ctx)]
          (if (:terminated? r)
            r
            (recur (rest xs) r)))))))

(defn- compile-args [arg-forms ctx]
  (loop [xs arg-forms
         acc []]
    (if (empty? xs)
      {:args acc :terminated? false}
      (let [r (compile-expr (first xs) ctx)]
        (if (:terminated? r)
          {:terminated? true}
          (recur (rest xs) (conj acc r)))))))

(defn- compile-recur [arg-forms ctx]
  (let [{:keys [fb recur-info]} ctx]
    (when-not recur-info
      (throw (ex-info "recur used outside of a recur-enabled function" {:args arg-forms})))
    (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
      (if terminated?
        {:val nil :ty nil :terminated? true}
        (let [{:keys [loop-lbl slots param-tys]} recur-info]
          (when (not= (count args) (count slots))
            (throw (ex-info (str "recur arity mismatch: expected " (count slots) ", got " (count args))
                            {:expected (count slots) :got (count args)})))
          ;; Evaluate all args first (done above), then store into param allocas.
          (doseq [[arg slot pty] (map vector args slots param-tys)]
            (let [arg' (coerce-val arg pty fb)]
              (emit! fb (format "store %s %s, ptr %s" (ty->llvm pty) (:val arg') slot))))
          (emit! fb (format "br label %%%s" loop-lbl))
          {:val nil :ty nil :terminated? true})))))

(defn- compile-new [rec-sym arg-forms ctx]
  (let [{:keys [fb mod-state]} ctx
        rec-info (get-in @mod-state [:records rec-sym])]
    (when-not rec-info
      (throw (ex-info (str "Unknown record in new: " rec-sym) {:rec rec-sym})))
    (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
      (if terminated?
        {:val nil :ty nil :terminated? true}
        (let [fields (:fields rec-info)]
          (when (not= (count args) (count fields))
            (throw (ex-info (str "Record " rec-sym " expected " (count fields)
                                 " args, got " (count args))
                            {:rec rec-sym})))
          (let [ptr (fresh-reg! fb "obj")]
            (emit! fb (format "%s = call ptr @neutrino_alloc(i64 %s)"
                              ptr (record-sizeof-expr rec-info)))
            (doseq [[field arg] (map vector fields args)]
              (let [arg' (coerce-val arg (:ty field) fb)
                    gep (fresh-reg! fb "fld")]
                (emit! fb (format "%s = getelementptr inbounds %s, ptr %s, i32 0, i32 %d"
                                  gep (:llvm-name rec-info) ptr (:idx field)))
                (emit! fb (format "store %s %s, ptr %s"
                                  (ty->llvm (:ty field)) (:val arg') gep))))
            {:val ptr :ty [:record rec-sym] :terminated? false}))))))

(defn- compile-field-access [form ctx]
  (let [{:keys [fb mod-state]} ctx
        fname (field-access-name (first form))
        target-form (second form)
        t-res (compile-expr target-form ctx)]
    (if (:terminated? t-res)
      t-res
      (let [recs (:records @mod-state)
            target-ty (or (when (record-ty? (:ty t-res)) (:ty t-res))
                          (let [tt (:d0/target-type (meta form))]
                            (when (record-ty? tt) tt))
                          (meta->ty (meta target-form) recs))]
        (when-not (record-ty? target-ty)
          (throw (ex-info (str "Field access ." fname " requires record type, got " target-ty)
                          {:form form :target-ty target-ty :t-res t-res})))
        (let [rec-sym (second target-ty)
              rec-info (get recs rec-sym)
              field (get-in rec-info [:field-map fname])]
          (when-not field
            (throw (ex-info (str "Record " rec-sym " has no field " fname)
                            {:rec rec-sym :field fname})))
          (let [gep (fresh-reg! fb "gep")
                val (fresh-reg! fb "ld")
                fty (:ty field)]
            (emit! fb (format "%s = getelementptr inbounds %s, ptr %s, i32 0, i32 %d"
                              gep (:llvm-name rec-info) (:val t-res) (:idx field)))
            (emit! fb (format "%s = load %s, ptr %s" val (ty->llvm fty) gep))
            {:val val :ty fty :terminated? false}))))))

(defn- compile-binary-arith [op a b fb]
  (let [float? (or (= (:ty a) :f64) (= (:ty b) :f64))
        ty (if float? :f64 :i64)
        a' (coerce-val a ty fb)
        b' (coerce-val b ty fb)
        r (fresh-reg! fb "arith")]
    (if float?
      (case op
        "+"   (emit! fb (format "%s = fadd double %s, %s" r (:val a') (:val b')))
        "-"   (emit! fb (format "%s = fsub double %s, %s" r (:val a') (:val b')))
        "*"   (emit! fb (format "%s = fmul double %s, %s" r (:val a') (:val b')))
        "/"   (emit! fb (format "%s = fdiv double %s, %s" r (:val a') (:val b')))
        "rem" (emit! fb (format "%s = frem double %s, %s" r (:val a') (:val b')))
        "min" (let [c (fresh-reg! fb "cmp")]
                (emit! fb (format "%s = fcmp olt double %s, %s" c (:val a') (:val b')))
                (emit! fb (format "%s = select i1 %s, double %s, double %s" r c (:val a') (:val b'))))
        "max" (let [c (fresh-reg! fb "cmp")]
                (emit! fb (format "%s = fcmp ogt double %s, %s" c (:val a') (:val b')))
                (emit! fb (format "%s = select i1 %s, double %s, double %s" r c (:val a') (:val b')))))
      (case op
        "+"   (emit! fb (format "%s = add i64 %s, %s" r (:val a') (:val b')))
        "-"   (emit! fb (format "%s = sub i64 %s, %s" r (:val a') (:val b')))
        "*"   (emit! fb (format "%s = mul i64 %s, %s" r (:val a') (:val b')))
        "/"   (emit! fb (format "%s = sdiv i64 %s, %s" r (:val a') (:val b')))
        "rem" (emit! fb (format "%s = srem i64 %s, %s" r (:val a') (:val b')))
        "min" (let [c (fresh-reg! fb "cmp")]
                (emit! fb (format "%s = icmp slt i64 %s, %s" c (:val a') (:val b')))
                (emit! fb (format "%s = select i1 %s, i64 %s, i64 %s" r c (:val a') (:val b'))))
        "max" (let [c (fresh-reg! fb "cmp")]
                (emit! fb (format "%s = icmp sgt i64 %s, %s" c (:val a') (:val b')))
                (emit! fb (format "%s = select i1 %s, i64 %s, i64 %s" r c (:val a') (:val b'))))))
    {:val r :ty ty :terminated? false}))

(defn- compile-arith-op [op arg-forms ctx]
  (let [{:keys [args terminated?]} (compile-args arg-forms ctx)
        fb (:fb ctx)]
    (if terminated?
      {:val nil :ty nil :terminated? true}
      (cond
        (and (= op "-") (= (count args) 1))
        (let [a (first args)
              r (fresh-reg! fb "neg")]
          (if (= (:ty a) :f64)
            (emit! fb (format "%s = fneg double %s" r (:val a)))
            (emit! fb (format "%s = sub i64 0, %s" r (:val a))))
          {:val r :ty (:ty a) :terminated? false})

        (and (= op "+") (= (count args) 1))
        (first args)

        (>= (count args) 2)
        (reduce (fn [acc x] (compile-binary-arith op acc x fb))
                (first args)
                (rest args))

        :else
        (throw (ex-info (str "Unsupported arity for arithmetic op " op) {:args arg-forms}))))))

(defn- compile-cmp-op [op arg-forms ctx]
  (let [{:keys [args terminated?]} (compile-args arg-forms ctx)
        fb (:fb ctx)]
    (if terminated?
      {:val nil :ty nil :terminated? true}
      (let [[a b] args
            r (fresh-reg! fb "cmp")]
        (cond
          (and (or (= op "=") (= op "not="))
               (= (:ty a) :string) (= (:ty b) :string))
          (let [eq8 (fresh-reg! fb "streq")]
            (emit! fb (format "%s = call i8 @neutrino_str_eq(ptr %s, ptr %s)"
                              eq8 (:val a) (:val b)))
            (emit! fb (format "%s = icmp %s i8 %s, 0"
                              r (if (= op "=") "ne" "eq") eq8))
            {:val r :ty :bool :terminated? false})

          (and (or (= op "=") (= op "not="))
               (ptr-like? (:ty a)) (ptr-like? (:ty b)))
          (do
            (emit! fb (format "%s = icmp %s ptr %s, %s"
                              r (if (= op "=") "eq" "ne") (:val a) (:val b)))
            {:val r :ty :bool :terminated? false})

          (and (or (= op "=") (= op "not="))
               (= (:ty a) :bool) (= (:ty b) :bool))
          (do
            (emit! fb (format "%s = icmp %s i1 %s, %s"
                              r (if (= op "=") "eq" "ne") (:val a) (:val b)))
            {:val r :ty :bool :terminated? false})

          (or (= (:ty a) :f64) (= (:ty b) :f64))
          (let [a' (coerce-val a :f64 fb)
                b' (coerce-val b :f64 fb)
                pred (case op
                       "="    "oeq"
                       "not=" "une"
                       "<"    "olt"
                       "<="   "ole"
                       ">"    "ogt"
                       ">="   "oge")]
            (emit! fb (format "%s = fcmp %s double %s, %s" r pred (:val a') (:val b')))
            {:val r :ty :bool :terminated? false})

          :else
          (let [a' (coerce-val a :i64 fb)
                b' (coerce-val b :i64 fb)
                pred (case op
                       "="    "eq"
                       "not=" "ne"
                       "<"    "slt"
                       "<="   "sle"
                       ">"    "sgt"
                       ">="   "sge")]
            (emit! fb (format "%s = icmp %s i64 %s, %s" r pred (:val a') (:val b')))
            {:val r :ty :bool :terminated? false}))))))

(defn- compile-llvm-intrinsic [op form arg-forms ctx]
  (let [{:keys [fb mod-state]} ctx]
    (case op
      "noop"
      {:val "0" :ty :i64 :terminated? false}

      "null_ptr"
      {:val "null" :ty :ptr :terminated? false}

      "sentinel"
      (let [tag (first arg-forms)]
        (when-not (integer? tag)
          (throw (ex-info "llvm/sentinel requires a compile-time integer tag" {:form form})))
        {:val (intern-sentinel! mod-state tag) :ty :ptr :terminated? false})

      "field_addr"
      (let [[obj-form fkey] arg-forms
            _ (when-not (or (string? fkey) (integer? fkey))
                (throw (ex-info "llvm/field_addr requires a string field name or integer index" {:form form})))
            obj-res (compile-expr obj-form ctx)]
        (if (:terminated? obj-res)
          obj-res
          (let [recs (:records @mod-state)
                obj-ty (:ty obj-res)]
            (when-not (record-ty? obj-ty)
              (throw (ex-info (str "llvm/field_addr requires record pointer, got " obj-ty)
                              {:form form :obj-ty obj-ty})))
            (let [rec-info (get recs (second obj-ty))
                  field (if (integer? fkey)
                          (nth (:fields rec-info) (int fkey) nil)
                          (get-in rec-info [:field-map fkey]))
                  _ (when-not field
                      (throw (ex-info (str "Unknown field " fkey " on record " (second obj-ty))
                                      {:form form})))
                  gep (fresh-reg! fb "faddr")]
              (emit! fb (format "%s = getelementptr inbounds %s, ptr %s, i32 0, i32 %d"
                                gep (:llvm-name rec-info) (:val obj-res) (:idx field)))
              {:val gep :ty :ptr :terminated? false}))))

      "as_ptr"
      (let [v-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? v-res)
          v-res
          (let [recs (:records @mod-state)
                target-ty (or (meta->ty (meta form) recs) :ptr)]
            (when-not (ptr-like? (:ty v-res))
              (throw (ex-info (str "llvm/as_ptr expects pointer-like value, got " (:ty v-res))
                              {:form form})))
            {:val (:val v-res) :ty target-ty :terminated? false})))

      "free"
      (let [v-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? v-res)
          v-res
          (let [vty (:ty v-res)]
            (cond
              (record-ty? vty)
              (let [rec-info (get-in @mod-state [:records (second vty)])]
                (emit! fb (format "call void @neutrino_free(ptr %s, i64 %s)"
                                  (:val v-res) (record-sizeof-expr rec-info)))
                {:val "0" :ty :i64 :terminated? false})

              (= vty :string)
              (do
                (emit! fb (format "call i64 @neutrino_str_free(ptr %s)" (:val v-res)))
                {:val "0" :ty :i64 :terminated? false})

              :else
              (throw (ex-info (str "llvm/free requires a record or string type (got " vty
                                   "); narrow with llvm/as_ptr or use llvm/free_sized")
                              {:form form :ty vty}))))))

      "free_sized"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[p sz] args
                sz' (coerce-val sz :i64 fb)]
            (emit! fb (format "call void @neutrino_free(ptr %s, i64 %s)" (:val p) (:val sz')))
            {:val "0" :ty :i64 :terminated? false})))

      "load_tag"
      (let [v-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? v-res)
          v-res
          (let [r (fresh-reg! fb "tag")]
            (emit! fb (format "%s = load i64, ptr %s" r (:val v-res)))
            {:val r :ty :i64 :terminated? false})))

      "box_i64"
      (let [v-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? v-res)
          v-res
          (let [v' (coerce-val v-res :i64 fb)
                slot (fresh-reg! fb "boxi")]
            (emit-alloca! fb slot "i64")
            (emit! fb (format "store i64 %s, ptr %s" (:val v') slot))
            {:val slot :ty :ptr :terminated? false})))

      "box_f64"
      (let [v-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? v-res)
          v-res
          (let [v' (coerce-val v-res :f64 fb)
                slot (fresh-reg! fb "boxf")]
            (emit-alloca! fb slot "double")
            (emit! fb (format "store double %s, ptr %s" (:val v') slot))
            {:val slot :ty :ptr :terminated? false})))

      "box_bool"
      (let [v-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? v-res)
          v-res
          (let [v' (coerce-val v-res :bool fb)
                slot (fresh-reg! fb "boxb")]
            (emit-alloca! fb slot "i1")
            (emit! fb (format "store i1 %s, ptr %s" (:val v') slot))
            {:val slot :ty :ptr :terminated? false})))

      "box_ptr"
      (let [v-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? v-res)
          v-res
          (let [slot (fresh-reg! fb "boxp")]
            (emit-alloca! fb slot "ptr")
            (emit! fb (format "store ptr %s, ptr %s" (:val v-res) slot))
            {:val slot :ty :ptr :terminated? false})))

      "deref_i64"
      (let [p-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? p-res)
          p-res
          (let [r (fresh-reg! fb "di")]
            (emit! fb (format "%s = load i64, ptr %s" r (:val p-res)))
            {:val r :ty :i64 :terminated? false})))

      "deref_f64"
      (let [p-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? p-res)
          p-res
          (let [r (fresh-reg! fb "df")]
            (emit! fb (format "%s = load double, ptr %s" r (:val p-res)))
            {:val r :ty :f64 :terminated? false})))

      "deref_bool"
      (let [p-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? p-res)
          p-res
          (let [r (fresh-reg! fb "db")]
            (emit! fb (format "%s = load i1, ptr %s" r (:val p-res)))
            {:val r :ty :bool :terminated? false})))

      "deref_ptr"
      (let [p-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? p-res)
          p-res
          (let [recs (:records @mod-state)
                r (fresh-reg! fb "dp")
                target-ty (or (meta->ty (meta form) recs) :ptr)]
            (emit! fb (format "%s = load ptr, ptr %s" r (:val p-res)))
            {:val r :ty target-ty :terminated? false})))

      "str_len"
      (let [s-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? s-res)
          s-res
          (let [r (fresh-reg! fb "slen")]
            (emit! fb (format "%s = call i64 @neutrino_str_len(ptr %s)" r (:val s-res)))
            {:val r :ty :i64 :terminated? false})))

      "str_eq"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[a b] args
                r8 (fresh-reg! fb "seq8")
                r (fresh-reg! fb "seq")]
            (emit! fb (format "%s = call i8 @neutrino_str_eq(ptr %s, ptr %s)"
                              r8 (:val a) (:val b)))
            (emit! fb (format "%s = icmp ne i8 %s, 0" r r8))
            {:val r :ty :bool :terminated? false})))

      "str_cmp"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[a b] args
                r (fresh-reg! fb "scmp")]
            (emit! fb (format "%s = call i64 @neutrino_str_cmp(ptr %s, ptr %s)"
                              r (:val a) (:val b)))
            {:val r :ty :i64 :terminated? false})))

      "str_concat"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[a b] args
                r (fresh-reg! fb "scat")]
            (emit! fb (format "%s = call ptr @neutrino_str_concat(ptr %s, ptr %s)"
                              r (:val a) (:val b)))
            {:val r :ty :string :terminated? false})))

      "str_free"
      (let [s-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? s-res)
          s-res
          (do
            (emit! fb (format "call i64 @neutrino_str_free(ptr %s)" (:val s-res)))
            {:val "0" :ty :i64 :terminated? false})))

      "print_str"
      (let [s-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? s-res)
          s-res
          (do
            (emit! fb (format "call void @neutrino_print_str(ptr %s)" (:val s-res)))
            {:val "0" :ty :i64 :terminated? false})))

      "write_str"
      (let [s-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? s-res)
          s-res
          (do
            (emit! fb (format "call void @neutrino_write_str(ptr %s)" (:val s-res)))
            {:val "0" :ty :i64 :terminated? false})))

      "i64_to_str"
      (let [n-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? n-res)
          n-res
          (let [n' (coerce-val n-res :i64 fb)
                r (fresh-reg! fb "i2s")]
            (emit! fb (format "%s = call ptr @neutrino_i64_to_str(i64 %s)" r (:val n')))
            {:val r :ty :string :terminated? false})))

      "f64_to_str"
      (let [x-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? x-res)
          x-res
          (let [x' (coerce-val x-res :f64 fb)
                r (fresh-reg! fb "f2s")]
            (emit! fb (format "%s = call ptr @neutrino_f64_to_str(double %s)" r (:val x')))
            {:val r :ty :string :terminated? false})))

      "input_str"
      (let [r (fresh-reg! fb "inp")]
        (emit! fb (format "%s = call ptr @neutrino_input_str()" r))
        {:val r :ty :ptr :terminated? false})

      "is_null"
      (let [p-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? p-res)
          p-res
          (let [r (fresh-reg! fb "isnull")]
            (emit! fb (format "%s = icmp eq ptr %s, null" r (:val p-res)))
            {:val r :ty :bool :terminated? false})))

      "assert_true"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[c idx] args
                c' (coerce-val c :bool fb)
                idx' (if idx (coerce-val idx :i64 fb) {:val "0" :ty :i64})
                ok-lbl (fresh-lbl! fb "assert_ok")
                fail-lbl (fresh-lbl! fb "assert_fail")]
            (emit! fb (format "br i1 %s, label %%%s, label %%%s" (:val c') ok-lbl fail-lbl))
            (emit-label! fb fail-lbl)
            (emit! fb (format "call void @neutrino_assert_fail(i64 %s)" (:val idx')))
            (emit! fb "unreachable")
            (emit-label! fb ok-lbl)
            {:val "0" :ty :i64 :terminated? false})))

      "i64_to_f64"
      (let [v-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? v-res)
          v-res
          (coerce-val v-res :f64 fb)))

      "f64_to_i64"
      (let [v-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? v-res)
          v-res
          (coerce-val v-res :i64 fb)))

      "arr_alloc"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[len esz] args
                len' (coerce-val len :i64 fb)
                esz' (coerce-val esz :i64 fb)
                r (fresh-reg! fb "arr")]
            (emit! fb (format "%s = call ptr @neutrino_arr_alloc(i64 %s, i64 %s)"
                              r (:val len') (:val esz')))
            {:val r :ty :ptr :terminated? false})))

      "arr_free"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[arr esz] args
                esz' (coerce-val esz :i64 fb)]
            (emit! fb (format "call void @neutrino_arr_free(ptr %s, i64 %s)"
                              (:val arr) (:val esz')))
            {:val "0" :ty :i64 :terminated? false})))

      "arr_len"
      (let [a-res (compile-expr (first arg-forms) ctx)]
        (if (:terminated? a-res)
          a-res
          (let [r (fresh-reg! fb "alen")]
            (emit! fb (format "%s = load i64, ptr %s" r (:val a-res)))
            {:val r :ty :i64 :terminated? false})))

      "arr_check_bounds"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[arr idx] args
                idx' (coerce-val idx :i64 fb)
                len (fresh-reg! fb "alen")
                inb (fresh-reg! fb "inb")
                ok-lbl (fresh-lbl! fb "arr_ok")
                oob-lbl (fresh-lbl! fb "arr_oob")]
            (emit! fb (format "%s = load i64, ptr %s" len (:val arr)))
            (emit! fb (format "%s = icmp ult i64 %s, %s" inb (:val idx') len))
            (emit! fb (format "br i1 %s, label %%%s, label %%%s" inb ok-lbl oob-lbl))
            (emit-label! fb oob-lbl)
            (emit! fb (format "call void @neutrino_arr_oob(i64 %s, i64 %s)" (:val idx') len))
            (emit! fb "unreachable")
            (emit-label! fb ok-lbl)
            {:val "0" :ty :i64 :terminated? false})))

      "arr_addr_8"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[arr idx] args
                idx' (coerce-val idx :i64 fb)
                scaled (fresh-reg! fb "asc")
                off (fresh-reg! fb "aoff")
                ep (fresh-reg! fb "aep")]
            (emit! fb (format "%s = shl i64 %s, 3" scaled (:val idx')))
            (emit! fb (format "%s = add i64 %s, 8" off scaled))
            (emit! fb (format "%s = getelementptr inbounds i8, ptr %s, i64 %s" ep (:val arr) off))
            {:val ep :ty :ptr :terminated? false})))

      "arr_addr_1"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[arr idx] args
                idx' (coerce-val idx :i64 fb)
                off (fresh-reg! fb "aoff")
                ep (fresh-reg! fb "aep")]
            (emit! fb (format "%s = add i64 %s, 8" off (:val idx')))
            (emit! fb (format "%s = getelementptr inbounds i8, ptr %s, i64 %s" ep (:val arr) off))
            {:val ep :ty :ptr :terminated? false})))

      "arr_load_i64"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[arr idx] args
                idx' (coerce-val idx :i64 fb)
                scaled (fresh-reg! fb "asc")
                off (fresh-reg! fb "aoff")
                ep (fresh-reg! fb "aep")
                r (fresh-reg! fb "ali")]
            (emit! fb (format "%s = shl i64 %s, 3" scaled (:val idx')))
            (emit! fb (format "%s = add i64 %s, 8" off scaled))
            (emit! fb (format "%s = getelementptr inbounds i8, ptr %s, i64 %s" ep (:val arr) off))
            (emit! fb (format "%s = load i64, ptr %s" r ep))
            {:val r :ty :i64 :terminated? false})))

      "arr_load_f64"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[arr idx] args
                idx' (coerce-val idx :i64 fb)
                scaled (fresh-reg! fb "asc")
                off (fresh-reg! fb "aoff")
                ep (fresh-reg! fb "aep")
                r (fresh-reg! fb "alf")]
            (emit! fb (format "%s = shl i64 %s, 3" scaled (:val idx')))
            (emit! fb (format "%s = add i64 %s, 8" off scaled))
            (emit! fb (format "%s = getelementptr inbounds i8, ptr %s, i64 %s" ep (:val arr) off))
            (emit! fb (format "%s = load double, ptr %s" r ep))
            {:val r :ty :f64 :terminated? false})))

      "arr_load_bool"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[arr idx] args
                idx' (coerce-val idx :i64 fb)
                off (fresh-reg! fb "aoff")
                ep (fresh-reg! fb "aep")
                b8 (fresh-reg! fb "alb8")
                r (fresh-reg! fb "alb")]
            (emit! fb (format "%s = add i64 %s, 8" off (:val idx')))
            (emit! fb (format "%s = getelementptr inbounds i8, ptr %s, i64 %s" ep (:val arr) off))
            (emit! fb (format "%s = load i8, ptr %s" b8 ep))
            (emit! fb (format "%s = icmp ne i8 %s, 0" r b8))
            {:val r :ty :bool :terminated? false})))

      "arr_load_ptr"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[arr idx] args
                recs (:records @mod-state)
                idx' (coerce-val idx :i64 fb)
                scaled (fresh-reg! fb "asc")
                off (fresh-reg! fb "aoff")
                ep (fresh-reg! fb "aep")
                r (fresh-reg! fb "alp")
                target-ty (or (meta->ty (meta form) recs) :ptr)]
            (emit! fb (format "%s = shl i64 %s, 3" scaled (:val idx')))
            (emit! fb (format "%s = add i64 %s, 8" off scaled))
            (emit! fb (format "%s = getelementptr inbounds i8, ptr %s, i64 %s" ep (:val arr) off))
            (emit! fb (format "%s = load ptr, ptr %s" r ep))
            {:val r :ty target-ty :terminated? false})))

      "arr_store_i64"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[arr idx v] args
                idx' (coerce-val idx :i64 fb)
                v' (coerce-val v :i64 fb)
                scaled (fresh-reg! fb "asc")
                off (fresh-reg! fb "aoff")
                ep (fresh-reg! fb "aep")]
            (emit! fb (format "%s = shl i64 %s, 3" scaled (:val idx')))
            (emit! fb (format "%s = add i64 %s, 8" off scaled))
            (emit! fb (format "%s = getelementptr inbounds i8, ptr %s, i64 %s" ep (:val arr) off))
            (emit! fb (format "store i64 %s, ptr %s" (:val v') ep))
            {:val "0" :ty :i64 :terminated? false})))

      "arr_store_f64"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[arr idx v] args
                idx' (coerce-val idx :i64 fb)
                v' (coerce-val v :f64 fb)
                scaled (fresh-reg! fb "asc")
                off (fresh-reg! fb "aoff")
                ep (fresh-reg! fb "aep")]
            (emit! fb (format "%s = shl i64 %s, 3" scaled (:val idx')))
            (emit! fb (format "%s = add i64 %s, 8" off scaled))
            (emit! fb (format "%s = getelementptr inbounds i8, ptr %s, i64 %s" ep (:val arr) off))
            (emit! fb (format "store double %s, ptr %s" (:val v') ep))
            {:val "0" :ty :i64 :terminated? false})))

      "arr_store_bool"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[arr idx v] args
                idx' (coerce-val idx :i64 fb)
                v' (coerce-val v :bool fb)
                off (fresh-reg! fb "aoff")
                ep (fresh-reg! fb "aep")
                b8 (fresh-reg! fb "asb8")]
            (emit! fb (format "%s = add i64 %s, 8" off (:val idx')))
            (emit! fb (format "%s = getelementptr inbounds i8, ptr %s, i64 %s" ep (:val arr) off))
            (emit! fb (format "%s = zext i1 %s to i8" b8 (:val v')))
            (emit! fb (format "store i8 %s, ptr %s" b8 ep))
            {:val "0" :ty :i64 :terminated? false})))

      "arr_store_ptr"
      (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
        (if terminated?
          {:val nil :ty nil :terminated? true}
          (let [[arr idx v] args
                idx' (coerce-val idx :i64 fb)
                scaled (fresh-reg! fb "asc")
                off (fresh-reg! fb "aoff")
                ep (fresh-reg! fb "aep")]
            (emit! fb (format "%s = shl i64 %s, 3" scaled (:val idx')))
            (emit! fb (format "%s = add i64 %s, 8" off scaled))
            (emit! fb (format "%s = getelementptr inbounds i8, ptr %s, i64 %s" ep (:val arr) off))
            (emit! fb (format "store ptr %s, ptr %s" (:val v) ep))
            {:val "0" :ty :i64 :terminated? false})))

      (throw (ex-info (str "Unknown llvm intrinsic: llvm/" op) {:form form})))))

(defn- compile-fn-call [fn-sym arg-forms ctx]
  (let [{:keys [fb mod-state]} ctx
        fn-info (get-in @mod-state [:fns fn-sym])]
    (when-not fn-info
      (throw (ex-info (str "Unknown function call: " fn-sym) {:fn fn-sym :args arg-forms})))
    (let [{:keys [args terminated?]} (compile-args arg-forms ctx)]
      (if terminated?
        {:val nil :ty nil :terminated? true}
        (let [param-tys (:param-tys fn-info)]
          (when (not= (count args) (count param-tys))
            (throw (ex-info (str "Arity mismatch calling " fn-sym ": expected "
                                 (count param-tys) ", got " (count args))
                            {:fn fn-sym})))
          (let [coerced (mapv #(coerce-val %1 %2 fb) args param-tys)
                arg-str (str/join ", " (map #(str (ty->llvm (:ty %)) " " (:val %)) coerced))
                ret-ty (:ret-ty fn-info)
                r (fresh-reg! fb "call")]
            (emit! fb (format "%s = call %s %s(%s)"
                              r (ty->llvm ret-ty) (:llvm-name fn-info) arg-str))
            {:val r :ty ret-ty :terminated? false}))))))

(defn- compile-expr [form ctx]
  (let [{:keys [fb mod-state env]} ctx]
    (cond
      (integer? form)
      {:val (str (long form)) :ty :i64 :terminated? false}

      (float? form)
      {:val (format-double (double form)) :ty :f64 :terminated? false}

      (boolean? form)
      {:val (if form "true" "false") :ty :bool :terminated? false}

      (nil? form)
      {:val "null" :ty :ptr :terminated? false}

      (string? form)
      (let [{:keys [global len]} (intern-string! mod-state form)
            r (fresh-reg! fb "str")]
        (emit! fb (format "%s = call ptr @neutrino_str_lit(ptr %s, i64 %d)" r global len))
        {:val r :ty :string :terminated? false})

      (symbol? form)
      (if-let [entry (get env form)]
        (let [recs (:records @mod-state)
              hint-ty (meta->ty (meta form) recs)
              ty (if (and hint-ty (record-ty? hint-ty) (ptr-like? (:ty entry)))
                   hint-ty
                   (:ty entry))]
          {:val (:val entry) :ty ty :terminated? false})
        (throw (ex-info (str "Unbound symbol in LLVM codegen: " form) {:sym form :env (keys env)})))

      (seq? form)
      (let [head (first form)
            args (rest form)
            hns (when (symbol? head) (namespace head))
            hn (when (symbol? head) (name head))]
        (cond
          (let-form? form)
          (compile-let (second form) (drop 2 form) ctx)

          (= head 'do)
          (compile-do args ctx)

          (= head 'if)
          (compile-if (nth form 1) (nth form 2) (when (> (count form) 3) (nth form 3)) ctx)

          (= head 'recur)
          (compile-recur args ctx)

          (= head 'new)
          (compile-new (second form) (drop 2 form) ctx)

          (and (= hns "llvm"))
          (compile-llvm-intrinsic hn form args ctx)

          (field-access-form? form)
          (compile-field-access form ctx)

          (and (or (nil? hns) (= hns "clojure.core"))
               (= hn "and"))
          (cond
            (empty? args) {:val "true" :ty :bool :terminated? false}
            (= (count args) 1) (coerce-val (compile-expr (first args) ctx) :bool fb)
            :else (compile-if (first args) (cons 'and (rest args)) false ctx))

          (and (or (nil? hns) (= hns "clojure.core"))
               (= hn "or"))
          (cond
            (empty? args) {:val "false" :ty :bool :terminated? false}
            (= (count args) 1) (coerce-val (compile-expr (first args) ctx) :bool fb)
            :else (compile-if (first args) true (cons 'or (rest args)) ctx))

          (and (or (nil? hns) (= hns "clojure.core"))
               (= hn "not"))
          (let [v (compile-expr (first args) ctx)]
            (if (:terminated? v)
              v
              (let [b (coerce-val v :bool fb)
                    r (fresh-reg! fb "not")]
                (emit! fb (format "%s = xor i1 %s, true" r (:val b)))
                {:val r :ty :bool :terminated? false})))

          (and (or (nil? hns) (= hns "clojure.core"))
               (contains? #{"+" "-" "*" "/" "rem" "min" "max"} hn))
          (compile-arith-op hn args ctx)

          (and (or (nil? hns) (= hns "clojure.core"))
               (contains? #{"=" "not=" "<" "<=" ">" ">="} hn))
          (compile-cmp-op hn args ctx)

          (and (symbol? head) (contains? (:fns @mod-state) head))
          (compile-fn-call head args ctx)

          :else
          (throw (ex-info (str "Unsupported form in LLVM codegen: " (pr-str form))
                          {:form form}))))

      :else
      (throw (ex-info (str "Unsupported literal in LLVM codegen: " (pr-str form))
                      {:form form})))))

;; ============================================================================
;; Function & Module Emission
;; ============================================================================

(defn- compile-defn [form mod-state]
  (let [{:keys [name params body]} (parse-defn form)
        fn-info (get-in @mod-state [:fns name])
        {:keys [llvm-name param-tys ret-ty]} fn-info
        fb (make-fn-builder)
        uses-recur? (has-recur? body)
        arg-regs (mapv (fn [i _] (str "%arg." i)) (range (count params)) params)
        sig-params (str/join ", " (map (fn [ty reg] (str (ty->llvm ty) " " reg))
                                       param-tys arg-regs))]
    (if uses-recur?
      (let [loop-lbl "recur_loop"
            slots (mapv (fn [i] (str "%p." i ".slot")) (range (count params)))]
        (doseq [[slot ty reg] (map vector slots param-tys arg-regs)]
          (emit-alloca! fb slot (ty->llvm ty))
          (emit! fb (format "store %s %s, ptr %s" (ty->llvm ty) reg slot)))
        (emit! fb (format "br label %%%s" loop-lbl))
        (emit-label! fb loop-lbl)
        (let [env (into {}
                        (map (fn [psym slot ty]
                               (let [r (fresh-reg! fb "p")]
                                 (emit! fb (format "%s = load %s, ptr %s" r (ty->llvm ty) slot))
                                 [psym {:val r :ty ty}]))
                             params slots param-tys))
              ctx {:fb fb
                   :mod-state mod-state
                   :env env
                   :recur-info {:loop-lbl loop-lbl
                                :slots slots
                                :param-tys param-tys}}
              res (compile-expr body ctx)]
          (when-not (:terminated? res)
            (let [res' (coerce-val res ret-ty fb)]
              (emit! fb (format "ret %s %s" (ty->llvm ret-ty) (:val res')))))))
      (let [env (into {} (map (fn [psym reg ty] [psym {:val reg :ty ty}])
                              params arg-regs param-tys))
            ctx {:fb fb :mod-state mod-state :env env :recur-info nil}
            res (compile-expr body ctx)]
        (when-not (:terminated? res)
          (let [res' (coerce-val res ret-ty fb)]
            (emit! fb (format "ret %s %s" (ty->llvm ret-ty) (:val res')))))))
    (let [{:keys [entry-allocas instrs]} @fb]
      (str (format "define %s %s(%s) {\n" (ty->llvm ret-ty) llvm-name sig-params)
           "entry:\n"
           (when (seq entry-allocas)
             (str (str/join "\n" entry-allocas) "\n"))
           (str/join "\n" instrs)
           "\n}\n"))))

(defn- emit-c-main
  "Emit a C ABI `define i32 @main()` wrapper calling `entry-fn`."
  [mod-state entry-fn {:keys [print-result? pass-io?]}]
  (let [fn-info (get-in @mod-state [:fns entry-fn])]
    (when-not fn-info
      (throw (ex-info (str "Entry function not found: " entry-fn) {:entry-fn entry-fn})))
    (let [{:keys [llvm-name param-tys ret-ty]} fn-info
          call-args (cond
                      (empty? param-tys) ""
                      (and pass-io? (= (count param-tys) 1))
                      (str (ty->llvm (first param-tys)) " " (default-val-for-ty (first param-tys)))
                      :else (throw (ex-info (str "Entry function " entry-fn " expects "
                                                 (count param-tys) " args")
                                            {:entry-fn entry-fn :param-tys param-tys})))
          ret-llvm (ty->llvm ret-ty)]
      (if print-result?
        (case ret-ty
          :i64
          (let [fmt (intern-string! mod-state "%lld\n")]
            (swap! mod-state assoc :needs-printf? true)
            (str "define i32 @main() {\n"
                 "entry:\n"
                 (format "  %%res = call i64 %s(%s)\n" llvm-name call-args)
                 (format "  call i32 (ptr, ...) @printf(ptr %s, i64 %%res)\n" (:global fmt))
                 "  ret i32 0\n"
                 "}\n"))

          :f64
          (let [fmt (intern-string! mod-state "%.15g\n")]
            (swap! mod-state assoc :needs-printf? true)
            (str "define i32 @main() {\n"
                 "entry:\n"
                 (format "  %%res = call double %s(%s)\n" llvm-name call-args)
                 (format "  call i32 (ptr, ...) @printf(ptr %s, double %%res)\n" (:global fmt))
                 "  ret i32 0\n"
                 "}\n"))

          :bool
          (let [tstr (intern-string! mod-state "true\n")
                fstr (intern-string! mod-state "false\n")]
            (swap! mod-state assoc :needs-printf? true)
            (str "define i32 @main() {\n"
                 "entry:\n"
                 (format "  %%res = call i1 %s(%s)\n" llvm-name call-args)
                 (format "  %%msg = select i1 %%res, ptr %s, ptr %s\n" (:global tstr) (:global fstr))
                 "  call i32 (ptr, ...) @printf(ptr %msg)\n"
                 "  ret i32 0\n"
                 "}\n"))

          :string
          (str "define i32 @main() {\n"
               "entry:\n"
               (format "  %%res = call ptr %s(%s)\n" llvm-name call-args)
               "  call void @neutrino_print_str(ptr %res)\n"
               "  ret i32 0\n"
               "}\n")

          (str "define i32 @main() {\n"
               "entry:\n"
               (format "  %%res = call %s %s(%s)\n" ret-llvm llvm-name call-args)
               "  ret i32 0\n"
               "}\n"))
        (str "define i32 @main() {\n"
             "entry:\n"
             (format "  %%res = call %s %s(%s)\n" ret-llvm llvm-name call-args)
             "  ret i32 0\n"
             "}\n")))))

(def ^:private runtime-decls
  (str/join
   "\n"
   ["; Neutrino native runtime declarations"
    "declare ptr @neutrino_alloc(i64)"
    "declare void @neutrino_free(ptr, i64)"
    "declare ptr @neutrino_str_lit(ptr, i64)"
    "declare i64 @neutrino_str_len(ptr)"
    "declare i8 @neutrino_str_eq(ptr, ptr)"
    "declare i64 @neutrino_str_cmp(ptr, ptr)"
    "declare ptr @neutrino_str_concat(ptr, ptr)"
    "declare i64 @neutrino_str_free(ptr)"
    "declare void @neutrino_print_str(ptr)"
    "declare void @neutrino_write_str(ptr)"
    "declare ptr @neutrino_i64_to_str(i64)"
    "declare ptr @neutrino_f64_to_str(double)"
    "declare ptr @neutrino_input_str()"
    "declare void @neutrino_assert_fail(i64) noreturn"
    "declare ptr @neutrino_arr_alloc(i64, i64)"
    "declare void @neutrino_arr_free(ptr, i64)"
    "declare void @neutrino_arr_oob(i64, i64) noreturn"]))

(defn compile-forms
  "Compile a sequence of Clojure top-level forms (`defrecord`, `declare`, `defn`)
  into a complete textual LLVM IR module string.

  Options:
  - `:entry-fn`      symbol of the `defn` to invoke from C `main` (optional)
  - `:print-result?` when true, C `main` prints the entry fn's return value (default false)
  - `:pass-io?`      when true, passes a dummy `i64 0` if `entry-fn` takes 1 arg (default false)"
  ([forms]
   (compile-forms forms {}))
  ([forms {:keys [entry-fn print-result? pass-io?] :or {print-result? false pass-io? false}}]
   (let [mod-state (make-mod-state)
         rec-forms (filter defrecord-form? forms)
         defn-forms (filter defn-form? forms)]
     ;; Pass 1a: register all record types
     (doseq [rf rec-forms]
       (register-record! mod-state rf))
     ;; Pass 1b: register all function signatures (two passes so mutual calls infer cleanly)
     (doseq [df defn-forms]
       (register-fn-signature! mod-state df))
     ;; Pass 2: emit function bodies
     (let [fn-irs (mapv #(compile-defn % mod-state) defn-forms)
           main-ir (when entry-fn
                     (emit-c-main mod-state entry-fn {:print-result? print-result?
                                                      :pass-io? pass-io?}))
           {:keys [records record-order strings sentinels needs-printf?]} @mod-state
           type-defs (for [rsym record-order
                           :let [ri (get records rsym)
                                 fs (:fields ri)
                                 body (if (empty? fs)
                                        "i8"
                                        (str/join ", " (map #(ty->llvm (:ty %)) fs)))]]
                       (format "%s = type { %s }" (:llvm-name ri) body))
           str-defs (for [{:keys [global bytes len]} strings]
                      (format "%s = private unnamed_addr constant [%d x i8] %s, align 1"
                              global (inc len) (llvm-escape-bytes bytes)))
           sentinel-defs (for [tag (sort sentinels)
                               :let [gname (str "@.sentinel." (if (neg? tag) (str "neg_" (- tag)) (str tag)))]]
                           (format "%s = private unnamed_addr constant { i64 } { i64 %d }, align 8"
                                   gname tag))]
       (str "; Generated by d0.llvm.codegen\n\n"
            runtime-decls "\n"
            (when needs-printf? "declare i32 @printf(ptr, ...)\n")
            "\n"
            (when (seq type-defs)
              (str "; Record types\n" (str/join "\n" type-defs) "\n\n"))
            (when (seq sentinel-defs)
              (str "; Nullary union sentinels\n" (str/join "\n" sentinel-defs) "\n\n"))
            (when (seq str-defs)
              (str "; String literals\n" (str/join "\n" str-defs) "\n\n"))
            (str/join "\n" fn-irs)
            (when main-ir (str "\n" main-ir)))))))
