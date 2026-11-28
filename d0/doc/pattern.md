```clojure
(ns d0.pattern-test
  (:require [midje.sweet :refer [fact =>]]
            [d0.pattern :as p]))

(fact "keyword, symbol, empty list/vector patterns match accurately"
      (p/match-pattern :foo #{} :foo) => {:bindings {}}
      (p/match-pattern :foo #{} :bar) => nil
      (p/match-pattern 'd0/foo #{} 'c0/foo) => {:bindings {}}
      (p/match-pattern 'd0/foo #{} 'c0/bar) => nil
      (p/match-pattern () #{} ()) => {:bindings {}}
      (p/match-pattern () #{} []) => nil
      (p/match-pattern [] #{} []) => {:bindings {}}
      (p/match-pattern [] #{} ()) => nil)

(fact "wildcard free-var pattern matches any node and binds it"
      (p/match-pattern 'd0/v #{'d0/v} 'c0/x) => {:bindings {'d0/v 'c0/x}}
      (p/match-pattern 'd0/v #{'d0/v} [:int 42]) => {:bindings {'d0/v [:int 42]}})

(fact "fixed and variadic vector/list patterns bind elements cleanly"
      (p/match-pattern [:add 'd0/a 'd0/b] #{'d0/a 'd0/b} [:add [:int 1] [:int 2]])
      => {:bindings {'d0/a [:int 1] 'd0/b [:int 2]}}

      (p/match-pattern [:add 'd0/a 'd0/b] #{'d0/a 'd0/b} [:add [:int 1]])
      => nil

      (p/match-pattern [:func_call 'd0/f 'd0.core/& 'd0/args]
                       #{'d0/f 'd0/args}
                       [:func_call 'c0/foo [:int 1] [:int 2]])
      => {:bindings {'d0/f 'c0/foo 'd0/args [[:int 1] [:int 2]]}}

      (p/match-pattern [:func_call 'd0/f 'd0.core/& 'd0/args]
                       #{'d0/f 'd0/args}
                       [:func_call 'c0/foo])
      => {:bindings {'d0/f 'c0/foo 'd0/args []}}

      (p/match-pattern '(d0/h d0.core/& d0/t)
                       #{'d0/h 'd0/t}
                       '(:a 1 2))
      => {:bindings {'d0/h :a 'd0/t '(1 2)}})

(fact "select-best-impl ranks concrete > literal/exact > variadic > wildcard-head > wildcard"
      (let [i-wild   {:pattern 'd0/v :free-vars #{'d0/v} :id :wild}
            i-var    {:pattern [:add 'd0/a 'd0.core/& 'd0/rest] :free-vars #{'d0/a 'd0/rest} :id :var}
            i-exact  {:pattern [:add 'd0/a 'd0/b] :free-vars #{'d0/a 'd0/b} :id :exact}
            i-conc   {:concrete-node [:add [:int 1] [:int 2]] :id :concrete}]
        (:id (:impl (p/select-best-impl [i-wild i-var i-exact] [:add [:int 1] [:int 2]]))) => :exact
        (:id (:impl (p/select-best-impl [i-wild i-var] [:add [:int 1] [:int 2]]))) => :var
        (:id (:impl (p/select-best-impl [i-wild i-var i-exact] [:sub [:int 1] [:int 2]]))) => :wild
        (:id (:impl (p/select-best-impl [i-wild i-exact i-conc] [:add [:int 1] [:int 2]]))) => :concrete))
```

