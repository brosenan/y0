(ns d0.neutrino-e2e-test
  (:require [d0.llvm.neutrino :as neut]
            [midje.sweet :refer [fact facts => truthy]]))

(defn- assert-neutrino-passes!
  "Compile and execute Neutrino `code` (running all top-level `assert` statements)
  under BOTH the default `-O2` slab allocator AND AddressSanitizer + LeakSanitizer
  (`:sanitize? true`). Asserts exit code 0 and zero sanitizer errors/leaks."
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

(facts "Neutrino E2E (Core): primitives, expressions, and control flow"
  (fact "integers, floats, booleans, strings, if, and del"
    (assert-neutrino-passes!
     "assert 1 + 2 * 3 == 7;
      assert (10 - 3) * 4 == 28;
      assert 20 / 4 == 5;
      assert 17 % 5 == 2;
      assert 10 % 2 == 0;
      assert 1 + 17 % 5 == 3;
      assert 5.5 % 2.0 == 1.5;
      assert -5 + 8 == 3;
      assert 1.5 + 2.25 == 3.75;
      assert 2.0 * 3.5 == 7.0;
      assert true && (not false);
      assert false || (3 < 4);
      assert 5 <= 5 && 6 > 2 && 6 >= 6 && 3 != 4;
      assert \"hello, \" + \"neutrino\" == \"hello, neutrino\";
      assert (if 2 < 3 { 10 } else { 20 }) == 10;
      assert (if false { \"a\" } else { \"b\" }) == \"b\";
      assert (42 del \"unused string\") == 42;") => :ok)

  (fact "failing assertion aborts with non-zero exit code"
    (let [res (neut/compile-and-run-source "assert 1 + 1 == 3;" {:sanitize? true})]
      (:ok res) => truthy
      (not= 0 (:exit (:ok res))) => true)))

(facts "Neutrino E2E (Core): functions, recursion, and tail recursion"
  (fact "monomorphic, recursive fibonacci, tail-recursive sum (100k iters), and mutual recursion"
    (assert-neutrino-passes!
     "declare add(int64, int64) -> int64;
      fn add(a, b) = a + b;
      assert add(19, 23) == 42;

      declare fib(int64) -> int64;
      fn fib(n) = if n <= 1 { n } else { fib(n - 1) + fib(n - 2) };
      assert fib(10) == 55;

      declare sum_to(int64, int64) -> int64;
      fn sum_to(n, acc) = if n <= 0 { acc } else { sum_to(n - 1, acc + n) };
      assert sum_to(100000, 0) == 50000 * 100001;

      declare is_even(int64) -> bool;
      declare is_odd(int64) -> bool;
      fn is_even(n) = if n == 0 { true } else { is_odd(n - 1) };
      fn is_odd(n) = if n == 0 { false } else { is_even(n - 1) };
      assert is_even(42) && is_odd(41) && (not is_even(17));") => :ok))

(facts "Neutrino E2E (Core): structs, tuples, borrowing (&/*), and wildcards"
  (fact "structs, nested destructuring, 0-arity structs, wildcards, and &/* refs with zero leaks"
    (assert-neutrino-passes!
     "struct point = point(int64, int64);
      struct labeled = labeled(string, point);
      struct marker = marker;

      declare dist_sq(&point) -> int64;
      fn dist_sq(&point(x, y)) = *x * *x + *y * *y;

      declare take_label(labeled) -> string;
      fn take_label(labeled(s, _)) = s;

      declare consume_marker(marker) -> int64;
      fn consume_marker(marker) = 7;

      declare use_point(point) -> int64;
      fn use_point(p) = dist_sq(&p) del p;

      assert use_point(point(3, 4)) == 25;
      assert take_label(labeled(\"origin\", point(0, 0))) == \"origin\";
      assert consume_marker(marker) == 7;
      assert (1, \"hi\") == (1, \"hi\");
      assert (1, \"hi\") != (1, \"bye\");
      assert (1, \"hi\") != (2, \"hi\");") => :ok))

(facts "Neutrino E2E (Core): unions, case (owned & borrowed), lists, and polymorphism"
  (fact "enum unions, recursive lists, maybe, owned & borrowed case, and zero leaks"
    (assert-neutrino-passes!
     "union color = red | green | blue;
      fn color_num(c) = case c {
          red => 1;
          green => 2;
          blue => 3;
      };
      assert color_num(red) == 1 && color_num(green) == 2 && color_num(blue) == 3;
      declare color_eq(&color, &color) -> bool;
      fn color_eq(a, b) = color_num(*a) == color_num(*b);
      declare check_color_eq(color, color) -> bool;
      fn check_color_eq(a, b) = color_eq(&a, &b) del a del b;
      assert check_color_eq(red, red) && (not check_color_eq(red, blue));

      declare list_sum(list(int64)) -> int64;
      fn list_sum(l) = case l {
          [] => 0;
          [h | t] => h + list_sum(t);
      };
      assert list_sum([1, 2, 3, 4, 5]) == 15;

      declare inc_list(list(int64)) -> list(int64);
      fn inc_list(l) = case l {
          [] => [];
          [h | t] => [h + 1 | inc_list(t)];
      };
      assert inc_list([10, 20, 30]) == [11, 21, 31];
      assert [\"a\", \"b\"] == [\"a\", \"b\"];
      assert [\"a\", \"b\"] != [\"a\", \"c\"];
      assert (1 del [\"drop\", \"me\", \"cleanly\"]) == 1;

      declare sum_str_lens(&list(string)) -> int64;
      fn sum_str_lens(l) = case l {
          &[] => 0;
          &[h | t] => strlen(h) + sum_str_lens(t);
      };
      declare check_lens(list(string)) -> int64;
      fn check_lens(xs) = sum_str_lens(&xs) del xs;
      assert check_lens([\"hi\", \"neutrino\"]) == 10;

      declare unwrap_or(maybe(string), string) -> string;
      fn unwrap_or(m, d) = case m {
          just(s) => s del d;
          none => d;
      };
      assert unwrap_or(just(\"ok\"), \"fallback\") == \"ok\";
      assert unwrap_or(none, \"fallback\") == \"fallback\";") => :ok)

  (fact "polymorphic functions monomorphize across distinct concrete types"
    (assert-neutrino-passes!
     "struct pair(A, B) = pair(A, B);

      declare id(T) -> T;
      fn id(x) = x;

      declare swap(pair(A, B)) -> pair(B, A);
      fn swap(pair(a, b)) = pair(b, a);

      declare list_len(&list(T)) -> int64;
      fn list_len(l) = case l {
          &[] => 0;
          &[_ | t] => 1 + list_len(t);
      };

      declare len_and_drop(list(T)) -> int64 where T : delete;
      fn len_and_drop(xs) = list_len(&xs) del xs;

      declare first_of(pair(A, B)) -> A where B : delete;
      fn first_of(pair(a, _)) = a;

      assert id(42) == 42;
      assert id(\"poly\") == \"poly\";
      assert first_of(swap(pair(10, \"ten\"))) == \"ten\";
      assert first_of(swap(pair(\"ten\", 10))) == 10;
      assert len_and_drop([1, 2, 3, 4]) == 4;
      assert len_and_drop([\"a\", \"b\"]) == 2;") => :ok))

(facts "Neutrino E2E (Type Classes): dispatch, operators, superclasses, tuples, and coinductive delete"
  (fact "type classes, recursive instances, &T instances, and generic functions"
    (assert-neutrino-passes!
     "class T : named_type {
          type_name(T) -> string;
      }

      instance int64 : named_type {
          type_name(_) = \"int64\";
      }

      instance float64 : named_type {
          type_name(_) = \"float64\";
      }

      instance list(T) : named_type where T : named_type, T : delete {
          type_name(l) = case l {
              [] => \"nil\";
              [elem | _] => \"list(\" + type_name(elem) + \")\";
          };
      }

      class T : ref_named {
          ref_type_name(&T) -> string;
      }

      instance string : ref_named {
          ref_type_name(_) = \"string\";
      }

      instance &T : named_type where T : ref_named {
          type_name(r) = ref_type_name(r);
      }

      declare greet_type(string, T) -> string where T : named_type;
      fn greet_type(greeting, obj) = greeting + \", \" + type_name(obj);

      declare borrow_greet(string) -> string;
      fn borrow_greet(s) = greet_type(\"hi\", &s) del s;

      assert greet_type(\"hello\", 42) == \"hello, int64\";
      assert greet_type(\"hello\", 3.14) == \"hello, float64\";
      assert greet_type(\"hello\", [1, 2, 3]) == \"hello, list(int64)\";
      assert greet_type(\"hello\", [[1], [2]]) == \"hello, list(list(int64))\";
      assert borrow_greet(\"world\") == \"hi, string\";") => :ok)

  (fact "custom operator instances (+, -, ==, ord, ref_eq, delete), string ord, and result(T)"
    (assert-neutrino-passes!
     "struct vec2 = vec2(int64, int64);

      instance vec2 : plus {
          (+)(vec2(x1, y1), vec2(x2, y2)) = vec2(x1 + x2, y1 + y2);
      }
      instance vec2 : minus {
          (-)(vec2(x1, y1), vec2(x2, y2)) = vec2(x1 - x2, y1 - y2);
      }
      instance vec2 : eq {
          (==)(vec2(x1, y1), vec2(x2, y2)) = x1 == x2 && y1 == y2;
      }
      instance vec2 : ref_eq {
          eq_ref(&vec2(x1, y1), &vec2(x2, y2)) = *x1 == *x2 && *y1 == *y2;
      }
      instance vec2 : ord {
          (<)(vec2(x1, y1), vec2(x2, y2)) = x1 + y1 < x2 + y2;
          (<=)(vec2(x1, y1), vec2(x2, y2)) = x1 + y1 <= x2 + y2;
          (>)(vec2(x1, y1), vec2(x2, y2)) = x1 + y1 > x2 + y2;
          (>=)(vec2(x1, y1), vec2(x2, y2)) = x1 + y1 >= x2 + y2;
      }

      declare cmp_vec_refs(vec2, vec2) -> bool;
      fn cmp_vec_refs(a, b) = (&a == &b) del a del b;

      struct box_str = box_str(string);

      assert vec2(1, 2) + vec2(3, 4) == vec2(4, 6);
      assert vec2(10, 7) - vec2(3, 2) == vec2(7, 5);
      assert vec2(1, 2) != vec2(1, 3);
      assert vec2(1, 2) < vec2(2, 2) && vec2(1, 2) <= vec2(2, 1);
      assert vec2(3, 4) > vec2(1, 2) && vec2(3, 4) >= vec2(4, 3);
      assert cmp_vec_refs(vec2(5, 6), vec2(5, 6));
      assert not cmp_vec_refs(vec2(5, 6), vec2(5, 7));
      assert (99 del box_str(\"cleaned up\")) == 99;

      assert \"apple\" < \"banana\";
      assert \"apple\" <= \"apple\";
      assert \"zebra\" > \"apple\";
      assert \"zebra\" >= \"zebra\";

      assert ok(42) == ok(42);
      assert ok(\"a\") != error(\"a\");
      assert error(\"boom\") == error(\"boom\");
      assert (7 del ok(\"drop\")) == 7;
      assert (8 del error(\"drop\")) == 8;") => :ok)

  (fact "superclass constraints, method-local polymorphism, parametric tuple instances, and coinductive weird(A, B) delete"
    (assert-neutrino-passes!
     "class T : base_cls {
          base_op(T) -> int64;
      }
      class T : sub_cls where T : base_cls {
          sub_op(T) -> int64;
      }
      instance int64 : base_cls {
          base_op(x) = x + 1;
      }
      instance int64 : sub_cls {
          sub_op(x) = base_op(x) * 2;
      }
      declare use_sub(T) -> int64 where T : sub_cls, T : basic_type;
      fn use_sub(x) = base_op(x) + sub_op(x);

      class T : wrap {
          pair_with(T, U) -> (T, U);
      }
      instance list(A) : wrap {
          pair_with(xs, u) = (xs, u);
      }

      class T : show {
          to_str(T) -> string;
      }
      instance int64 : show {
          to_str(n) = if n == 0 { \"0\" } else { \"N\" };
      }
      instance string : show {
          to_str(s) = s;
      }
      instance (A, B) : show where A : show, B : show {
          to_str((a, b)) = \"(\" + to_str(a) + \",\" + to_str(b) + \")\";
      }
      instance (A, B, C) : show where A : show, B : show, C : show {
          to_str((a, b, c)) = \"(\" + to_str(a) + \",\" + to_str(b) + \",\" + to_str(c) + \")\";
      }

      union weird(A, B) = w_nil | w_cons(A, weird(B, A));
      declare drop_weird(weird(string, int64)) -> int64;
      fn drop_weird(w) = 123 del w;

      assert use_sub(5) == 18;
      assert pair_with([1, 2], \"hi\") == ([1, 2], \"hi\");
      assert to_str((0, \"hi\")) == \"(0,hi)\";
      assert to_str((0, \"mid\", 1)) == \"(0,mid,N)\";
      assert drop_weird(w_cons(\"a\", w_cons(1, w_cons(\"b\", w_nil)))) == 123;") => :ok))

(fact "Optional parameter type annotations compile and execute natively"
  (assert-neutrino-passes!
    "struct map_seq(Seq, F) = map_seq(Seq, F);
     struct nat = nat(int64);
     fn scale_shift(from: int64, step) =
         nat(0).map_seq(n ~> n * step + from);
     fn add_ann(x: int64, y) = x + y;
     assert add_ann(3, 4) == 7;
     assert let << {
         map_seq(nat(n), f) = scale_shift(10, 2);
         &f[n + 3] == 16 del f
     };") => :ok)
