(ns d0.compile-time
  (:require [clojure.string :as str]
            [d0.dast :as dast]
            [y0.status :refer [let-s ok]]
            [y0.unify :refer [reify-term]])
  (:import [java.lang.reflect Array Modifier]
           [java.security MessageDigest]))

(def ^:dynamic *emit-d0-types*
  "When true, D0 attaches full static `:d0/type` metadata to emitted Clojure
  forms (`defrecord` fields, `defn` parameters/returns, `let` bindings, `new`,
  field accesses, and intrinsic calls) and skips JVM-specific primitive cast
  wrappers so downstream native backends (e.g. LLVM) have exact types."
  false)

(def ^:dynamic *intrinsic-return-types*
  "Optional map of `[ns-str fn-str]` -> D0 type descriptor used by
  `infer-expr-type` for non-Java `d0.core/call` intrinsics (e.g. `[\"llvm\" \"load_tag\"]`)."
  {})

(def ^:private primitive-types
  #{'d0.core/Int8 'd0.core/Int16 'd0.core/Int32 'd0.core/Int64
    'd0.core/UInt8 'd0.core/UInt16 'd0.core/UInt32 'd0.core/UInt64
    'd0.core/Float32 'd0.core/Float64
    'd0.core/String 'd0.core/Bool})

(defn resolve-node-expr
  "Resolve a D0 tree-node expression (a bound node symbol, a literal keyword/int/
  string/bool inside `(node ...)`, or a composite `(d0.core/node a b ...)` vector)
  to its y0 term value, returning `{:ok val}` or `{:err ...}`."
  [node-expr state]
  (cond
    (contains? (:nodes state) node-expr)
    (ok (get (:nodes state) node-expr))

    (or (keyword? node-expr) (integer? node-expr) (string? node-expr) (boolean? node-expr))
    (ok node-expr)

    (and (seq? node-expr) (= (first node-expr) 'd0.core/node))
    (loop [xs (rest node-expr)
           acc []]
      (if (empty? xs)
        (ok acc)
        (let-s [v (resolve-node-expr (first xs) state)]
               (recur (rest xs) (conj acc v)))))

    :else
    {:err ["Unknown tree node:" node-expr]}))

(defn literal-value
  "Convert a reified AST node value for `d0.core/literal`."
  [node-sym state]
  (let-s [raw (resolve-node-expr node-sym state)]
         (let [v (reify-term raw)]
           (cond
             (integer? v) (ok (long v))
             (number? v) (ok v)
             (boolean? v) (ok v)
             (string? v) (ok v)
             (symbol? v) (ok (str v))
             (keyword? v) (ok (str v))
             :else {:err ["Cannot convert tree node to literal:" v]}))))

(defn literal-name-value
  "Convert a reified symbol/keyword AST node value for `d0.core/literal-name`."
  [node-sym state]
  (let-s [raw (resolve-node-expr node-sym state)]
         (let [v (reify-term raw)]
           (if (or (symbol? v) (keyword? v))
             (ok (name v))
             {:err ["literal-name expects a symbol or keyword, got:" v]}))))

(defn- arg-compatible? [^Class param-type arg]
  (cond
    (nil? arg) (not (.isPrimitive param-type))
    (or (symbol? arg) (seq? arg)) true ;; unknown runtime expression
    (= param-type Object) true
    (.isInstance param-type arg) true
    (and (.isPrimitive param-type)
         (or (and (#{Long/TYPE Integer/TYPE Short/TYPE Byte/TYPE} param-type) (integer? arg))
             (and (#{Double/TYPE Float/TYPE} param-type) (number? arg))
             (and (= Boolean/TYPE param-type) (boolean? arg))
             (and (= Character/TYPE param-type) (char? arg)))) true
    :else false))

(defn varargs-call-info
  "Inspect static methods named `method-name` on class `cls-name` for `n-args`
  arguments (with optional `sample-args` for overload disambiguation). If no
  non-varargs overload accepts `n-args` but a varargs static method does,
  returns `{:method m :fixed-count k :component-type Class :component-sym sym}`."
  ([cls-name method-name n-args]
   (varargs-call-info cls-name method-name n-args nil))
  ([cls-name method-name n-args sample-args]
   (try
     (let [cl (or (.getContextClassLoader (Thread/currentThread))
                  (.getClassLoader clojure.lang.RT))
           cls (Class/forName cls-name false cl)
           methods (filter (fn [^java.lang.reflect.Method m]
                             (and (Modifier/isStatic (.getModifiers m))
                                  (= (.getName m) method-name)))
                           (.getMethods cls))
           fixed-match? (some (fn [^java.lang.reflect.Method m]
                                (and (not (.isVarArgs m))
                                     (= (count (.getParameterTypes m)) n-args)))
                              methods)]
       (when-not fixed-match?
         (let [candidates
               (for [^java.lang.reflect.Method m methods
                     :when (.isVarArgs m)
                     :let [ptypes (.getParameterTypes m)
                           fixed-count (dec (count ptypes))]
                     :when (>= n-args fixed-count)
                     :when (or (nil? sample-args)
                               (every? true?
                                       (map arg-compatible?
                                            (take fixed-count ptypes)
                                            (take fixed-count sample-args))))]
                 (let [comp-type (.getComponentType ^Class (last ptypes))]
                   {:method m
                    :fixed-count fixed-count
                    :component-type comp-type
                    :component-sym (symbol (.getName comp-type))}))]
           (first (sort-by :fixed-count candidates)))))
     (catch Throwable _
       nil))))

(defn- invoke-static-compile-time [cls-name method-name arg-vals]
  (try
    (let [va (varargs-call-info cls-name method-name (count arg-vals) arg-vals)
          lit (fn [v]
                (if (or (number? v) (string? v) (boolean? v) (nil? v))
                  v
                  (list 'quote v)))]
      (if va
        (let [{:keys [method fixed-count component-type]} va
              fixed-args (take fixed-count arg-vals)
              rest-args (drop fixed-count arg-vals)
              arr (Array/newInstance ^Class component-type (count rest-args))]
          (doseq [[i v] (map-indexed vector rest-args)]
            (Array/set arr i v))
          (let [all-args (object-array (concat fixed-args [arr]))]
            (ok (.invoke ^java.lang.reflect.Method method nil all-args))))
        (let [form (apply list (symbol cls-name method-name) (map lit arg-vals))]
          (ok (eval form)))))
    (catch Throwable e
      {:err ["Compile-time static Java call failed:" cls-name method-name (.getMessage e)]})))

(declare eval-const)

(defn- eval-consts [exprs state]
  (loop [xs exprs
         acc []]
    (if (empty? xs)
      (ok acc)
      (let-s [v (eval-const (first xs) state)]
             (recur (rest xs) (conj acc v))))))

(def ^:private const-operator-fns
  {"d0.core/+"    +
   "d0.core/-"    -
   "d0.core/*"    *
   "d0.core//"    /
   "d0.core/rem"  rem
   "d0.core/min"  min
   "d0.core/max"  max
   "d0.core/="    =
   "d0.core/not=" not=
   "d0.core/>"    >
   "d0.core/<"    <
   "d0.core/>="   >=
   "d0.core/<="   <=
   "d0.core/not"  not})

(defn eval-const
  "Evaluate a D0 compile-time constant expression to a concrete value."
  [expr state]
  (cond
    (or (nil? expr) (= expr 'd0.core/null)) (ok nil)
    (integer? expr) (ok (long expr))
    (number? expr) (ok expr)
    (boolean? expr) (ok expr)
    (string? expr) (ok expr)

    (seq? expr)
    (let [head (first expr)
          head-str (str head)]
      (cond
        (= head-str "d0.core/const")
        (eval-const (second expr) state)

        (= head-str "d0.core/if")
        (let [[_ c-expr t-expr e-expr] expr]
          (let-s [cv (eval-const c-expr state)]
                 (eval-const (if cv t-expr e-expr) state)))

        (= head-str "d0.core/and")
        (loop [xs (rest expr)
               last-val true]
          (if (empty? xs)
            (ok last-val)
            (let-s [v (eval-const (first xs) state)]
                   (if v
                     (recur (rest xs) v)
                     (ok v)))))

        (= head-str "d0.core/or")
        (loop [xs (rest expr)
               last-val nil]
          (if (empty? xs)
            (ok last-val)
            (let-s [v (eval-const (first xs) state)]
                   (if v
                     (ok v)
                     (recur (rest xs) v)))))

        (contains? const-operator-fns head-str)
        (let-s [arg-vals (eval-consts (rest expr) state)]
               (try
                 (ok (apply (get const-operator-fns head-str) arg-vals))
                 (catch Throwable e
                   {:err ["Compile-time operator evaluation failed:" head (.getMessage e)]})))

        (= head-str "d0.core/literal")
        (literal-value (second expr) state)

        (= head-str "d0.core/literal-name")
        (literal-name-value (second expr) state)

        (= head-str "d0.core/call")
        (let [[_ cls-expr method-expr & arg-exprs] expr]
          (let-s [cls-name (eval-const cls-expr state)
                  method-name (eval-const method-expr state)
                  arg-vals (eval-consts arg-exprs state)]
                 (invoke-static-compile-time (str cls-name) (str method-name) arg-vals)))

        (contains? (get-in state [:registry :const->decl]) head)
        (let [decl (get-in state [:registry :const->decl head])
              trait-sym (:trait decl)
              node-sym (second expr)]
          (let-s [ast-node (resolve-node-expr node-sym state)
                  {:keys [impl pat-bindings dast-match]} (dast/dispatch-impl trait-sym ast-node state)
                  {:keys [member def-bindings]} (dast/resolve-impl-member
                                                 (:parsed-defs impl)
                                                 :consts
                                                 head
                                                 (:def dast-match)
                                                 trait-sym
                                                 ast-node)]
                 (let [callee-nodes (merge (:captured-nodes impl)
                                           {'d0.core/this ast-node}
                                           (zipmap (:tr-args impl) (:args dast-match))
                                           pat-bindings
                                           def-bindings)
                       callee-state (assoc state
                                           :nodes callee-nodes
                                           :bindings (or (:captured-bindings impl) {}))]
                   (eval-const member callee-state))))

        :else {:err ["Unsupported constant expression:" expr]}))

    :else {:err ["Not a constant expression:" expr]}))

(declare eval-type)

(defn- eval-tuple-elems [elems state]
  (loop [xs elems
         acc []]
    (cond
      (empty? xs) (ok {:kind :tuple :elements acc})

      (= (first xs) 'd0.core/&)
      (let-s [parent (eval-type (second xs) state)]
             (if (= (:kind parent) :tuple)
               (ok {:kind :tuple :elements (into acc (:elements parent))})
               {:err ["Expected tuple type after &, got:" parent]}))

      :else
      (let-s [t (eval-type (first xs) state)]
             (recur (rest xs) (conj acc t))))))

(defn- eval-struct-fields [fds state]
  (loop [xs fds
         acc []]
    (cond
      (empty? xs) (ok {:kind :struct :fields acc})

      (= (first xs) 'd0.core/&)
      (let-s [parent (eval-type (second xs) state)]
             (if (= (:kind parent) :struct)
               (ok {:kind :struct :fields (into acc (:fields parent))})
               {:err ["Expected struct type after &, got:" parent]}))

      :else
      (let [[name-expr type-expr & more] xs]
        (let-s [fname (eval-const name-expr state)
                ftype (eval-type type-expr state)]
               (if (string? fname)
                 (recur more (conj acc {:name fname :type ftype}))
                 {:err ["Struct field name must evaluate to a string, got:" fname]}))))))

(defn- eval-type-vec [type-exprs state]
  (loop [xs type-exprs
         acc []]
    (cond
      (empty? xs) (ok acc)

      (= (first xs) 'd0.core/&)
      (if (= (count (rest xs)) 1)
        (let-s [tail (eval-type (second xs) state)]
               (if (= (:kind tail) :tuple)
                 (ok (into acc (:elements tail)))
                 {:err ["Expected tuple type after & in Fn, got:" tail]}))
        {:err ["Expected exactly one tuple type after & in Fn, got:" (rest xs)]})

      :else
      (let-s [t (eval-type (first xs) state)]
             (recur (rest xs) (conj acc t))))))

(defn eval-type
  "Evaluate a D0 type expression to a canonical type descriptor:
  `{:kind :primitive ...}`, `{:kind :tuple :elements [...]}`,
  `{:kind :struct :fields [{:name ... :type ...} ...]}`,
  `{:kind :java :class ...}`, `{:kind :mutable :inner ...}`, or
  `{:kind :fn :params [...] :ret ...}`."
  [type-expr state]
  (cond
    (contains? primitive-types type-expr)
    (ok {:kind :primitive :name type-expr})

    (seq? type-expr)
    (let [head (first type-expr)
          head-str (str head)]
      (cond
        (= head-str "d0.core/tuple")
        (eval-tuple-elems (rest type-expr) state)

        (= head-str "d0.core/struct")
        (eval-struct-fields (rest type-expr) state)

        (= head-str "d0.core/java")
        (let-s [cls-name (eval-const (second type-expr) state)]
               (if (string? cls-name)
                 (ok {:kind :java :class cls-name})
                 {:err ["Java class name must evaluate to a string, got:" cls-name]}))

        (= head-str "d0.core/mutable")
        (if (= (count (rest type-expr)) 1)
          (let-s [inner (eval-type (second type-expr) state)]
                 (ok {:kind :mutable :inner inner}))
          {:err ["mutable expects exactly 1 type argument, got:" (rest type-expr)]})

        (= head-str "d0.core/Fn")
        (if (= (count (rest type-expr)) 2)
          (let [[_ param-vec ret-expr] type-expr]
            (if (vector? param-vec)
              (let-s [param-types (eval-type-vec param-vec state)
                      ret-type (eval-type ret-expr state)]
                     (ok {:kind :fn :params param-types :ret ret-type}))
              {:err ["Fn expects a vector of parameter types, got:" param-vec]}))
          {:err ["Fn expects 2 arguments ([param-types...] ret-type), got:" (rest type-expr)]})

        (contains? (get-in state [:registry :type->decl]) head)
        (let [decl (get-in state [:registry :type->decl head])
              trait-sym (:trait decl)
              node-sym (second type-expr)]
          (let-s [ast-node (resolve-node-expr node-sym state)
                  {:keys [impl pat-bindings dast-match]} (dast/dispatch-impl trait-sym ast-node state)
                  {:keys [member def-bindings]} (dast/resolve-impl-member
                                                 (:parsed-defs impl)
                                                 :types
                                                 head
                                                 (:def dast-match)
                                                 trait-sym
                                                 ast-node)]
                 (let [callee-nodes (merge (:captured-nodes impl)
                                           {'d0.core/this ast-node}
                                           (zipmap (:tr-args impl) (:args dast-match))
                                           pat-bindings
                                           def-bindings)
                       callee-state (assoc state
                                           :nodes callee-nodes
                                           :bindings (or (:captured-bindings impl) {}))]
                   (eval-type member callee-state))))

        :else {:err ["Unsupported type expression:" type-expr]}))

    :else {:err ["Unknown type:" type-expr]}))

(defn- sanitize-ident [s]
  (str/replace (str s) #"[^a-zA-Z0-9_]" "_"))

(defn- alloc-record-name [used-names base-str]
  (let [cand (symbol base-str)]
    (if-not (contains? used-names cand)
      cand
      (loop [i 1]
        (let [c (symbol (str base-str "_" i))]
          (if-not (contains? used-names c)
            c
            (recur (inc i))))))))

(def primitive-tags
  "Clojure JVM primitive type-hint symbols."
  #{'byte 'short 'int 'long 'float 'double 'boolean})

(defn with-tag
  "Attach `{:tag tag}` metadata to `form` when `tag` is non-nil and `form`
  supports metadata."
  [form tag]
  (if (and (some? tag) (instance? clojure.lang.IObj form))
    (vary-meta form assoc :tag tag)
    form))

(declare intern-record! intern-fn-interface!)

(defn d0-type->meta-type
  "Convert a D0 type descriptor into a canonical EDN `:d0/type` descriptor for
  native backends (interning any referenced records/interfaces in dependency
  order)."
  [type-desc state]
  (when type-desc
    (case (:kind type-desc)
      :primitive
      (case (:name type-desc)
        d0.core/Int8    :i8
        d0.core/Int16   :i16
        d0.core/Int32   :i32
        d0.core/Int64   :i64
        d0.core/UInt8   :u8
        d0.core/UInt16  :u16
        d0.core/UInt32  :u32
        d0.core/UInt64  :u64
        d0.core/Float32 :f32
        d0.core/Float64 :f64
        d0.core/Bool    :bool
        d0.core/String  :string
        :ptr)

      (:tuple :struct)
      [:record (:name (intern-record! type-desc state))]

      :fn
      [:fn
       (mapv #(d0-type->meta-type % state) (:params type-desc))
       (d0-type->meta-type (:ret type-desc) state)]

      :java
      (case (:class type-desc)
        "java.lang.Void" :void
        ("llvm.ptr" "java.lang.Object") :ptr
        [:java (:class type-desc)])

      :mutable
      [:mutable (d0-type->meta-type (:inner type-desc) state)]

      :ptr)))

(defn with-d0-type
  "When `*emit-d0-types*` is true, attach `{:d0/type <meta-type>}` to `form`."
  [form type-desc state]
  (if (and *emit-d0-types* (some? type-desc) (instance? clojure.lang.IObj form))
    (vary-meta form assoc :d0/type (d0-type->meta-type type-desc state))
    form))

(def ^:private java-array-class->tag
  {"[J" 'longs
   "[D" 'doubles
   "[Z" 'booleans
   "[I" 'ints
   "[S" 'shorts
   "[B" 'bytes
   "[F" 'floats
   "[C" 'chars
   "[Ljava.lang.Object;" 'objects})

(defn- java-class->tag [cls]
  (when (and (string? cls) (not= cls "java.lang.Object"))
    (cond
      (contains? java-array-class->tag cls) (get java-array-class->tag cls)
      (str/starts-with? cls "[") cls
      :else (symbol cls))))

(defn mutable-array-info
  "Return JVM 1-element array backing metadata `{:tag :ctor :cast}` for a
  `(mutable inner)` type descriptor."
  [inner]
  (if (= (:kind inner) :primitive)
    (case (:name inner)
      d0.core/Int8
      {:tag 'bytes :ctor 'clojure.lang.Numbers/byte_array :cast 'clojure.lang.RT/uncheckedByteCast}

      (d0.core/Int16 d0.core/UInt8)
      {:tag 'shorts :ctor 'clojure.lang.Numbers/short_array :cast 'clojure.lang.RT/uncheckedShortCast}

      (d0.core/Int32 d0.core/UInt16)
      {:tag 'ints :ctor 'clojure.lang.Numbers/int_array :cast 'clojure.lang.RT/uncheckedIntCast}

      (d0.core/Int64 d0.core/UInt32 d0.core/UInt64)
      {:tag 'longs :ctor 'clojure.lang.Numbers/long_array :cast 'clojure.lang.RT/longCast}

      d0.core/Float32
      {:tag 'floats :ctor 'clojure.lang.Numbers/float_array :cast 'clojure.lang.RT/uncheckedFloatCast}

      d0.core/Float64
      {:tag 'doubles :ctor 'clojure.lang.Numbers/double_array :cast 'clojure.lang.RT/doubleCast}

      d0.core/Bool
      {:tag 'booleans :ctor 'clojure.lang.Numbers/boolean_array :cast 'clojure.lang.RT/booleanCast}

      {:tag 'objects :ctor 'clojure.lang.RT/object_array :cast nil})
    {:tag 'objects :ctor 'clojure.lang.RT/object_array :cast nil}))

(defn d0-type->field-tag
  "Map a D0 type descriptor to the JVM type-hint symbol used on a `defrecord`
  field (interning nested struct/tuple records first so definitions stay in
  dependency order). Returns nil for `java.lang.Object`."
  [type-desc state]
  (case (:kind type-desc)
    :primitive
    (case (:name type-desc)
      d0.core/Int8    'byte
      d0.core/Int16   'short
      d0.core/Int32   'int
      d0.core/Int64   'long
      d0.core/UInt8   'short
      d0.core/UInt16  'int
      d0.core/UInt32  'long
      d0.core/UInt64  'long
      d0.core/Float32 'float
      d0.core/Float64 'double
      d0.core/Bool    'boolean
      d0.core/String  'String
      nil)

    (:tuple :struct)
    (:name (intern-record! type-desc state))

    :fn
    (:name (intern-fn-interface! type-desc state))

    :java
    (java-class->tag (:class type-desc))

    :mutable
    (:tag (mutable-array-info (:inner type-desc)))

    nil))

(defn d0-type->fn-tag
  "Map a D0 type descriptor to a Clojure `defn` parameter/return type hint
  (`long`, `double`, `String`, record class, array tag, or Java class). Returns
  nil for `Bool` (Clojure does not support `^boolean` fn hints) and
  `java.lang.Object`."
  [type-desc state]
  (case (:kind type-desc)
    :primitive
    (case (:name type-desc)
      (d0.core/Int8 d0.core/Int16 d0.core/Int32 d0.core/Int64
       d0.core/UInt8 d0.core/UInt16 d0.core/UInt32 d0.core/UInt64) 'long
      (d0.core/Float32 d0.core/Float64) 'double
      d0.core/String 'String
      nil)

    (:tuple :struct)
    (:name (intern-record! type-desc state))

    :fn
    (:name (intern-fn-interface! type-desc state))

    :java
    (java-class->tag (:class type-desc))

    :mutable
    (:tag (mutable-array-info (:inner type-desc)))

    nil))

(defn d0-type->ref-tag
  "Map a D0 type descriptor to a reference-only Clojure type hint (safe for
  `let` bindings, `get` targets, and >4-arg `defn`s; returns nil for JVM
  primitives and `java.lang.Object`)."
  [type-desc state]
  (let [tag (d0-type->fn-tag type-desc state)]
    (when (and tag (not (contains? primitive-tags tag)))
      tag)))

(defn java-static-return-type
  "Inspect static methods named `method-name` on `cls-name` with `n-args`
  arguments. If all matching overloads share the same return type, return a
  corresponding D0 type descriptor; otherwise return nil."
  [cls-name method-name n-args]
  (try
    (let [cls (Class/forName cls-name)
          methods (filter (fn [^java.lang.reflect.Method m]
                            (and (Modifier/isStatic (.getModifiers m))
                                 (= (.getName m) method-name)
                                 (let [cnt (count (.getParameterTypes m))]
                                   (if (.isVarArgs m)
                                     (>= n-args (dec cnt))
                                     (= n-args cnt)))))
                          (.getMethods cls))
          ret-types (distinct (map #(.getReturnType ^java.lang.reflect.Method %) methods))]
      (when (= (count ret-types) 1)
        (let [^Class rt (first ret-types)]
          (cond
            (#{Long/TYPE Integer/TYPE Short/TYPE Byte/TYPE} rt)
            {:kind :primitive :name 'd0.core/Int64}
            (#{Double/TYPE Float/TYPE} rt)
            {:kind :primitive :name 'd0.core/Float64}
            (= Boolean/TYPE rt)
            {:kind :primitive :name 'd0.core/Bool}
            (= String rt)
            {:kind :primitive :name 'd0.core/String}
            (and (not (.isPrimitive rt)) (not= Object rt))
            {:kind :java :class (.getName rt)}
            :else nil))))
    (catch Throwable _
      nil)))

(defn intern-record!
  "Register a deterministic type-hinted `defrecord` for a `:tuple` or `:struct`
  type descriptor in `(:shared state)`, deduplicated by canonical shape and
  field JVM types. Returns `{:name :ctor :fields :field-tags :form}`."
  [type-desc state]
  (let [shared (:shared state)
        [canon-key field-syms field-tags field-d0-types base-name]
        (case (:kind type-desc)
          :tuple (let [elems (:elements type-desc)
                       n (count elems)
                       fs (mapv #(symbol (str "f" %)) (range n))
                       tags (mapv #(d0-type->field-tag % state) elems)
                       mtypes (when *emit-d0-types*
                                (mapv #(d0-type->meta-type % state) elems))]
                   [[:tuple (if *emit-d0-types* mtypes tags)] fs tags elems (str "Tuple" n)])
          :struct (let [fds (:fields type-desc)
                        fs (mapv #(symbol (:name %)) fds)
                        ftypes (mapv :type fds)
                        tags (mapv #(d0-type->field-tag % state) ftypes)
                        mtypes (when *emit-d0-types*
                                 (mapv #(d0-type->meta-type % state) ftypes))
                        suffix (if (empty? fs)
                                 "empty"
                                 (str/join "_" (map sanitize-ident fs)))]
                    [[:struct fs (if *emit-d0-types* mtypes tags)] fs tags ftypes (str "Struct_" suffix)]))]
    (if-let [existing (get-in @shared [:records-by-key canon-key])]
      existing
      (let [used (set (map :name (vals (:records-by-key @shared))))
            rec-name (alloc-record-name used base-name)
            ctor-sym (symbol (str "->" rec-name))
            hinted-fields (mapv (fn [f tag d0t]
                                  (-> f
                                      (with-tag tag)
                                      (with-d0-type d0t state)))
                                field-syms field-tags field-d0-types)
            form `(defrecord ~rec-name ~hinted-fields)
            entry {:name rec-name
                   :ctor ctor-sym
                   :fields hinted-fields
                   :field-tags field-tags
                   :form form}]
        (swap! shared (fn [s]
                        (-> s
                            (assoc-in [:records-by-key canon-key] entry)
                            (update :record-order conj canon-key))))
        entry))))

(defn- canonical-type-sig
  "Produce a canonical, deterministic data representation of `type-desc` for
  hashing into a `fn-<hex8>` interface fingerprint."
  [type-desc]
  (case (:kind type-desc)
    :primitive (name (:name type-desc))
    :java      [:java (:class type-desc)]
    :mutable   [:mutable (canonical-type-sig (:inner type-desc))]
    :tuple     [:tuple (mapv canonical-type-sig (:elements type-desc))]
    :struct    [:struct (mapv (fn [{:keys [name type]}]
                                [name (canonical-type-sig type)])
                              (:fields type-desc))]
    :fn        [:fn
                (mapv canonical-type-sig (:params type-desc))
                (canonical-type-sig (:ret type-desc))]
    [:other type-desc]))

(defn sha256-hex8
  "Return the first 8 lowercase hex characters of the SHA-256 digest of `s`."
  [^String s]
  (let [md (MessageDigest/getInstance "SHA-256")
        digest (.digest md (.getBytes s "UTF-8"))]
    (format "%02x%02x%02x%02x"
            (bit-and (aget digest 0) 0xff)
            (bit-and (aget digest 1) 0xff)
            (bit-and (aget digest 2) 0xff)
            (bit-and (aget digest 3) 0xff))))

(defn d0-type->iface-tag
  "Map a D0 type descriptor to a JVM type tag valid inside Clojure's
  `definterface` (which resolves unqualified names against `java.lang.*`).
  Returns `long`/`double`/`boolean`/`String`/qualified Java class/array tag,
  or `nil` (`Object`) for namespace-local records/interfaces and
  `java.lang.Object`. Interns nested records/interfaces in dependency order."
  [type-desc state]
  (case (:kind type-desc)
    :primitive
    (case (:name type-desc)
      (d0.core/Int8 d0.core/Int16 d0.core/Int32 d0.core/Int64
       d0.core/UInt8 d0.core/UInt16 d0.core/UInt32 d0.core/UInt64) 'long
      (d0.core/Float32 d0.core/Float64) 'double
      d0.core/Bool 'boolean
      d0.core/String 'String
      nil)

    (:tuple :struct)
    (do (intern-record! type-desc state) nil)

    :fn
    (do (intern-fn-interface! type-desc state) nil)

    :java
    (java-class->tag (:class type-desc))

    :mutable
    (:tag (mutable-array-info (:inner type-desc)))

    nil))

(defn intern-fn-interface!
  "Register a deterministic `definterface fn-<hex8>` defining a single `call`
  method for a `:fn` type descriptor in `(:shared state)`. Returns
  `{:name :param-tags :ret-tag :form}`."
  [type-desc state]
  (let [shared (:shared state)
        param-tags (mapv #(d0-type->iface-tag % state) (:params type-desc))
        ret-tag (d0-type->iface-tag (:ret type-desc) state)
        sig (canonical-type-sig type-desc)
        canon-key [:fn sig]]
    (if-let [existing (get-in @shared [:records-by-key canon-key])]
      existing
      (let [hex (sha256-hex8 (pr-str sig))
            iface-name (symbol (str "fn-" hex))
            param-syms (mapv (fn [i tag]
                               (with-tag (symbol (str "a" i)) tag))
                             (range (count param-tags))
                             param-tags)
            call-sym (with-tag 'call ret-tag)
            form (list 'clojure.core/definterface iface-name
                       (list call-sym param-syms))
            entry {:name iface-name
                   :param-tags param-tags
                   :ret-tag ret-tag
                   :form form}]
        (swap! shared (fn [s]
                        (-> s
                            (assoc-in [:records-by-key canon-key] entry)
                            (update :record-order conj canon-key))))
        entry))))

(defn emitted-record-forms
  "Return the emitted `defrecord` and `definterface` forms in deterministic
  encounter order."
  [state]
  (let [{:keys [records-by-key record-order]} @(:shared state)]
    (mapv #(:form (get records-by-key %)) record-order)))
