(ns com.ruoyi.infra.datasource-test
  "代理 DataSource 的热切换: 注册, 切换, 读取与降级."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.infra.datasource :as ds]))
(def ^:private fake-pool
  "最小 DataSource 替身, 只用于身份比较与 toString."
  (memoize
    (fn [name]
      (reify javax.sql.DataSource
        (getConnection [_] (throw (UnsupportedOperationException. "no real connection")))
        (getConnection [_ _ _] (throw (UnsupportedOperationException. "no real connection")))
        Object
        (toString [_] (str "pool:" name))))))
(deftest delegating-datasource-registers-test
  (testing "新建的代理被登记为可热切换"
    (let [d (ds/delegating-datasource (fake-pool "a"))]
      (is (true? (ds/swappable? d)))
      (is (= (fake-pool "a") (ds/get-delegate d)))))
  (testing "非代理对象不可切换"
    (is (false? (ds/swappable? (fake-pool "b"))))
    (is (false? (ds/swappable? nil)))))
(deftest swap-delegate-test
  (testing "切换后返回旧池, 当前池变为新池"
    (let [old (fake-pool "old")
          new (fake-pool "new")
          d (ds/delegating-datasource old)
          returned (ds/swap-delegate! d new)]
      (is (= old returned))
      (is (= new (ds/get-delegate d)))))
  (testing "连接确实被路由到新池"
    (let [new (fake-pool "new")
          d (ds/delegating-datasource (fake-pool "old"))]
      (ds/swap-delegate! d new)
      (is (thrown-with-msg? UnsupportedOperationException #"no real connection"
                            (.getConnection ^javax.sql.DataSource d)))))
  (testing "连续切换以最后一次为准"
    (let [d (ds/delegating-datasource (fake-pool "1"))]
      (ds/swap-delegate! d (fake-pool "2"))
      (ds/swap-delegate! d (fake-pool "3"))
      (is (= "pool:3" (str (ds/get-delegate d)))))))
(deftest non-swappable-degrades-test
  (testing "对不可切换对象, swap 与 get 返回 nil 而不是抛错"
    (is (nil? (ds/swap-delegate! (fake-pool "x") (fake-pool "y"))))
    (is (nil? (ds/get-delegate (fake-pool "x"))))
    (is (nil? (ds/get-delegate nil)))))
(deftest instances-are-independent-test
  (testing "两个代理各自持有独立的委托池"
    (let [a (fake-pool "a") b (fake-pool "b")
          d1 (ds/delegating-datasource a)
          d2 (ds/delegating-datasource b)]
      (ds/swap-delegate! d1 (fake-pool "a2"))
      (is (= "pool:a2" (str (ds/get-delegate d1))))
      (is (= "pool:b" (str (ds/get-delegate d2)))))))