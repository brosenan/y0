(ns d0.neutrino-flagship-test
  (:require [clojure.java.io :as io]
            [d0.llvm.neutrino :as neut]
            [midje.sweet :refer [fact facts =>]]))

(defn- assert-neutrino-passes!
  "Compile and execute Neutrino `code` under BOTH `-O2` slab AND ASan+LSan."
  ([code]
   (assert-neutrino-passes! code {}))
  ([code opts]
   (let [r-slab (neut/compile-and-run-source code (assoc opts :allocator :slab :sanitize? false :opt "O2"))
         _ (when (:err r-slab)
             (throw (ex-info (str "Compilation failed: " (pr-str (:err r-slab))) r-slab)))
         _ (when-not (zero? (:exit (:ok r-slab)))
             (throw (ex-info (str "Slab execution failed (exit " (:exit (:ok r-slab)) "):\n"
                                  (:err (:ok r-slab)) "\nLL:\n" (:ll (:ok r-slab)))
                             (:ok r-slab))))
         r-asan (neut/compile-and-run-source code (assoc opts :sanitize? true :opt "O1"))
         _ (when (:err r-asan)
             (throw (ex-info (str "ASan compilation failed: " (pr-str (:err r-asan))) r-asan)))
         _ (when-not (zero? (:exit (:ok r-asan)))
             (throw (ex-info (str "ASan/LSan execution failed (exit " (:exit (:ok r-asan)) "):\n"
                                  (:err (:ok r-asan)) "\nLL:\n" (:ll (:ok r-asan)))
                             (:ok r-asan))))]
     :ok)))

(facts "Neutrino E2E (Lambdas, Closures, Pipelines, Bind, Shadowing)"
  (fact "once (->) and many (~>) lambdas, linear captures, currying, . pipelines, and let <<"
    (assert-neutrino-passes!
     "declare apply_once(F, A) -> B where F : (A -> B);
      fn apply_once(f, x) = f![x];

      declare apply_twice(&F, A) -> A where F : (A ~> A);
      fn apply_twice(f, x) = f[f[x]];

      fn make_greeter(prefix) = name -> prefix + \", \" + name;

      fn add_k(k) = x ~> (x + 0) + k;

      declare inc(int64) -> int64;
      fn inc(x) = x + 1;

      declare mul_add(int64, int64, int64) -> int64;
      fn mul_add(x, m, b) = x * m + b;

      assert apply_once(x -> x + 1, 41) == 42;
      assert make_greeter(\"Hello\")![\"Neutrino\"] == \"Hello, Neutrino\";
      assert let << {
          f = add_k(10);
          res = apply_twice(&f, 5);
          res == 25 del f
      };
      assert 3.inc.mul_add(10, 2) == 42;
      assert 3.inc + 10 == 14;
      assert -3.inc == -4;") => :ok)

  (fact "linear variable shadowing in case and ~> lambdas with zero leaks"
    (assert-neutrino-passes!
     "declare shadow_after_consume(string) -> string;
      fn shadow_after_consume(x) = let << {
          y = x + \"!\";
          case just(\"fresh\") {
              just(x) => y + \":\" + x;
              none => y;
          }
      };

      declare shadow_in_many(string) -> string;
      fn shadow_in_many(x) = let << {
          f = x ~> x + \"?\";
          r = &f[\"ok\"];
          (x + \":\" + r) del f
      };

      assert shadow_after_consume(\"hi\") == \"hi!:fresh\";
      assert shadow_in_many(\"outer\") == \"outer:ok?\";") => :ok))

(facts "Neutrino E2E (Flagship Benchmark 1): Lazy Sequences (seq, map, filter, nth, last)"
  (fact "finite lists, map, filter, nth, last, and infinite int64 sequence with zero leaks"
    (assert-neutrino-passes!
     "class S : seq(T) {
          empty(&S) -> bool;
          next(S) -> maybe((T, S));
      }

      instance int64 : seq(int64) {
          empty(_) = false;
          next(n) = just((n, n + 1));
      }

      instance list(T) : seq(T) {
          empty(l) = case l {
              &[] => true;
              &[_ | _] => false;
          };
          next(l) = case l {
              [] => none;
              [head | tail] => just((head, tail));
          };
      }

      declare nth(S, int64) -> maybe(T) where S : seq(T), S : delete, T : delete;
      fn nth(s, idx) = if idx == 0 {
          case next(s) {
              just((first, _)) => just(first);
              none => none;
          }
      } else {
          case next(s) {
              just((_, rest)) => nth(rest, idx - 1);
              none => none;
          }
      };

      struct map(S, F) = map(S, F);

      instance map(S, F) : seq(T2) where S : seq(T1), F : (T1 ~> T2), F : delete, T2 : owned {
          empty(&map(s, _)) = empty(s);
          next(map(s, f)) = case next(s) {
              just((head, tail)) => just((&f[head], map(tail, f)));
              none => none del f;
          };
      }

      struct filter(S, F) = filter(S, F);

      instance filter(S, F) : seq(T) where S : seq(T), T : delete, F : (&T ~> bool), F : delete {
          empty(&filter(s, _)) = empty(s);
          next(filter(s, f)) = case next(s) {
              just((head, tail)) => if &f[&head] {
                  just((head, filter(tail, f)))
              } else {
                  next(filter(tail, f) del head)
              };
              none => none del f;
          };
      }

      declare last(S) -> maybe(T) where S : seq(T), T : delete;
      declare last_or(S, T) -> T where S : seq(T), T : delete;

      fn last(s) = case next(s) {
          just((head, tail)) => just(last_or(tail, head));
          none => none;
      };

      fn last_or(s, default) = case next(s) {
          just((head, tail)) => last_or(tail, head) del default;
          none => default;
      };

      assert [1, 2, 3].map(n ~> n + 2).nth(1) == just(4);
      assert [1, 2, 3].filter(n ~> *n == 2).nth(0) == just(2);
      assert [1, 2, 3, 4, 5].last == just(5);
      assert [].last == none;
      assert 0.map(n ~> n * 2).nth(10) == just(20);
      assert [\"a\", \"bb\", \"ccc\"].map(s ~> s + \"!\").nth(2) == just(\"ccc!\");") => :ok))

(facts "Neutrino E2E (Flagship Benchmark 2): Deep-Embedded Expression DSL"
  (fact "expr(T), lookup, maybe plus/minus, eval, depends_on, and solve_for with zero leaks"
    (assert-neutrino-passes!
     "union expr(T) = c(T)
                    | v(string)
                    | plus(expr(T), expr(T))
                    | minus(expr(T), expr(T))
                    | zero;

      declare lookup(&list((string, float64)), &string) -> maybe(float64);
      fn lookup(l, key) = case l {
          &[] => none;
          &[&(k1, val) | rest] => if k1 == key {
              just(*val)
          } else {
              lookup(rest, key)
          };
      };

      instance maybe(T) : plus where T : plus, T : delete {
          (+)(a, b) = case a {
              just(a1) => case b {
                  just(b1) => just(a1 + b1);
                  none => none del a1;
              };
              none => none del b;
          };
      }

      instance maybe(T) : minus where T : minus, T : delete {
          (-)(a, b) = case a {
              just(a1) => case b {
                  just(b1) => just(a1 - b1);
                  none => none del a1;
              };
              none => none del b;
          };
      }

      declare eval(&expr(float64), &list((string, float64))) -> maybe(float64);
      fn eval(e, bindings) = case e {
          &c(n) => just(*n);
          &v(var) => lookup(bindings, var);
          &plus(a, b) => eval(a, bindings) + eval(b, bindings);
          &minus(a, b) => eval(a, bindings) - eval(b, bindings);
          &zero => just(0.0);
      };

      instance expr(T) : plus {
          (+)(a, b) = plus(a, b);
      }

      instance expr(T) : minus {
          (-)(a, b) = minus(a, b);
      }

      declare depends_on(&expr(T), &string) -> bool;
      fn depends_on(e, var) = case e {
          &c(_) => false;
          &v(var1) => var == var1;
          &plus(a, b) => depends_on(a, var) || depends_on(b, var);
          &minus(a, b) => depends_on(a, var) || depends_on(b, var);
          &zero => false;
      };

      declare solve_for(expr(T), expr(T), &string) -> expr(T) where T : delete;
      fn solve_for(e1, e2, var) = case e1 {
          c(n) => minus(e2, c(n));
          v(name) => if &name == var {
              e2 del name
          } else {
              minus(e2, v(name))
          };
          plus(a, b) => if depends_on(&a, var) {
              solve_for(a, minus(e2, b), var)
          } else {
              solve_for(b, minus(e2, a), var)
          };
          minus(a, b) => if depends_on(&a, var) {
              solve_for(a, plus(e2, b), var)
          } else {
              solve_for(b, minus(a, e2), var)
          };
          zero => zero del e2;
      };

      declare solve_for(expr(T), &string) -> expr(T) where T : delete;
      fn solve_for(e, var) = solve_for(e, zero, var);

      assert let << {
          e = v(\"X\") + c(2.0) - v(\"Y\");
          bindings = [(\"X\", 3.0), (\"Y\", 4.0)];
          eval(&e, &bindings) == just(1.0) del (e, bindings)
      };

      assert let << {
          e = v(\"X\") + c(2.0) - v(\"Y\");
          var = \"T\";
          not depends_on(&e, &var) del var del e
      };

      assert let << {
          var = \"x\";
          solved = solve_for(v(\"x\") + v(\"y\") - c(2.0), &var) del var;
          ctx = [(\"y\", 3.0)];
          eval(&solved, &ctx) == just(-1.0) del (solved, ctx)
      };") => :ok))

(facts "Neutrino E2E (Flagship Benchmark 3): Linear I/O, Mock World, and Real main(io)"
  (fact "io_world, proc, let_io <<, mock_world, prompt, and greet with zero leaks"
    (assert-neutrino-passes!
     "class W : io_world {
          w_print(W, string) -> (W, result(void));
          w_input(W) -> (W, result(string));
      }

      class P : proc(W, T) {
          do(W, P) -> (W, result(T));
      }

      struct print = print(string);
      struct input = input;

      instance print : proc(W, void) where W : io_world {
          do(w, print(s)) = w_print(w, s);
      }

      instance input : proc(W, string) where W : io_world {
          do(w, input) = w_input(w);
      }

      struct let_io(P, F, T) = let_io(P, F);

      instance let_io(P, F, T1) : proc(W, T1)
          where P : proc(W, T), T : delete, F : (T -> NXT), F : delete, NXT : proc(W, T1) {
          do(w, let_io(op, f)) = let << {
              (w1, res) = do(w, op);
              case res {
                  ok(val) => do(w1, f![val]);
                  error(err) => (w1, error(err)) del f;
              }
          };
      }

      struct return(W, T) = return(T);

      instance return(W, T) : proc(W, T) {
          do(w, return(val)) = (w, ok(val));
      }

      struct mock_world = mock_world(list(string), list(string));

      instance mock_world : io_world {
          w_print(mock_world(inp, out), s) = (mock_world(inp, [s | out]), ok(void));
          w_input(mock_world(inp, out)) = case inp {
              [] => (mock_world([], out), error(\"Premature end of input\"));
              [x | xs] => (mock_world(xs, out), ok(x));
          };
      }

      instance mock_world : eq {
          (==)(mock_world(i1, o1), mock_world(i2, o2)) = (i1, o1) == (i2, o2);
      }

      fn prompt(msg) = let_io << {
          _ = print(msg);
          ret = input;
          return(ret)
      };

      fn greet = let_io << {
          who = prompt(\"Who are you?\");
          _ = print(\"Hello, \" + who);
          return(void)
      };

      assert do(mock_world([\"Neutrino\"], []), greet) ==
          (mock_world([], [\"Hello, Neutrino\", \"Who are you?\"]), ok(void));") => :ok)

  (fact "standalone main(io) performs real stdin/stdout I/O with zero leaks under ASan/LSan"
    (let [code "declare main(io) -> io;
                fn main(w) = let << {
                    (w1, _) = io_print(w, \"Name?\");
                    (w2, res) = io_input(w1);
                    case res {
                        ok(name) => let << {
                            (w3, _) = io_print(w2, \"Hello, \" + name + \"!\");
                            w3
                        };
                        error(_) => w2;
                    }
                };"
          r-slab (neut/compile-and-run-source code {:entry "run_main" :stdin "Neutrino\n" :allocator :slab :opt "O2"})
          r-asan (neut/compile-and-run-source code {:entry "run_main" :stdin "Neutrino\n" :sanitize? true :opt "O1"})]
      (:err r-slab) => nil
      (:exit (:ok r-slab)) => 0
      (:out (:ok r-slab)) => "Name?\nHello, Neutrino!\n"
      (:err r-asan) => nil
      (:exit (:ok r-asan)) => 0
      (:out (:ok r-asan)) => "Name?\nHello, Neutrino!\n"))

  (fact "stdlib import io prints decimal and float values with zero leaks under ASan/LSan"
    (let [code "import io;

                class S : seq(T) {
                    next(S) -> maybe((T, S));
                }
                struct nat = nat(int64);
                instance nat : seq(int64) {
                    next(nat(n)) = just((n, nat(n + 1)));
                }
                struct until(Seq, P) = until(Seq, P);
                instance until(Seq, P) : seq(T)
                    where Seq : seq(T), Seq : delete, T : delete, P : (&T ~> bool), P : delete {
                    next(until(s, p)) = case s.next {
                        just((a, s)) => case &p[&a] {
                            true => none del a del p del s;
                            false => just((a, until(s, p)));
                        };
                        none => none del p;
                    };
                }
                declare fold(Seq, TF, F) -> TF
                    where Seq : seq(T), F : ((TF, T) ~> TF), F : delete, TF : owned;
                fn fold(s, init, f) = case s.next {
                    just((a, s)) => s.fold(&f[(init, a)], f);
                    none => init del f;
                };
                declare main(io) -> io;
                fn main(w) =
                    nat(0).until(n ~> *n > 10)
                    .fold(w, (w, n) ~> w.print_decimal(n).printnl)
                    .print(\"pi=\").print_float(3.5).printnl;"
          expected "0\n1\n2\n3\n4\n5\n6\n7\n8\n9\n10\npi=3.5\n"
          r-slab (neut/compile-and-run-source code {:entry "run_main" :allocator :slab :opt "O2"})
          r-asan (neut/compile-and-run-source code {:entry "run_main" :sanitize? true :opt "O1"})]
      (:err r-slab) => nil
      (:exit (:ok r-slab)) => 0
      (:out (:ok r-slab)) => expected
      (:err r-asan) => nil
      (:exit (:ok r-asan)) => 0
      (:out (:ok r-asan)) => expected)))

(facts "Neutrino E2E (Flagship Benchmark 4 & Multi-Module): assoc_map ~> and import"
  (fact "custom ~> collection assoc_map(K, V) with m[k] syntax and zero leaks"
    (assert-neutrino-passes!
     "declare lookup_ref(&list((K, V)), &K) -> maybe(&V) where K : ref_eq;
      fn lookup_ref(entries, key) = case entries {
          &[] => none;
          &[&(k, v) | rest] => if k == key {
              just(v)
          } else {
              lookup_ref(rest, key)
          };
      };

      struct assoc_map(K, V) = assoc_map(list((K, V)));

      instance assoc_map(K, V) : (&K ~> maybe(&V)) where K : ref_eq {
          ([])(&assoc_map(entries), key) = lookup_ref(entries, key);
      }

      declare get_or_zero(&assoc_map(string, int64), &string) -> int64;
      fn get_or_zero(m, k) = case m[k] {
          just(v) => *v;
          none => 0;
      };

      assert let << {
          m = assoc_map([(\"a\", 10), (\"b\", 20)]);
          k1 = \"a\";
          k2 = \"b\";
          k3 = \"missing\";
          (get_or_zero(&m, &k1) == 10 &&
           get_or_zero(&m, &k2) == 20 &&
           get_or_zero(&m, &k3) == 0) del (m, k1, k2, k3)
      };") => :ok)

  (fact "multi-module import compiles types, classes, instances, and functions across files"
    (let [tmp-dir (java.nio.file.Files/createTempDirectory
                   "neut-mod-"
                   (into-array java.nio.file.attribute.FileAttribute []))
          geom-file (.toFile (.resolve tmp-dir "geom.neut"))]
      (try
        (spit geom-file
              "struct point = point(int64, int64);
               class T : norm {
                   norm_sq(&T) -> int64;
               }
               instance point : norm {
                   norm_sq(&point(x, y)) = *x * *x + *y * *y;
               }
               declare make_origin() -> point;
               fn make_origin() = point(0, 0);")
        (assert-neutrino-passes!
         "import geom;
          declare check_pt(point) -> int64;
          fn check_pt(p) = norm_sq(&p) del p;
          assert check_pt(point(3, 4)) == 25;
          assert check_pt(make_origin()) == 0;"
         {:extra-dirs [(.getAbsolutePath (.toFile tmp-dir))]}) => :ok
        (finally
          (.delete geom-file)
          (.delete (.toFile tmp-dir)))))))
