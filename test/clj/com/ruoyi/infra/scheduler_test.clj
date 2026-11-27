(ns com.ruoyi.infra.scheduler-test
  "调度器公共函数测试."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.infra.scheduler :as scheduler]))


(deftest test-invoke-target-allowed?
  (testing "允许合法命名空间内的目标"
    (is (scheduler/invoke-target-allowed? "com.ruoyi.task/ry-no-params"))
    (is (scheduler/invoke-target-allowed? "com.ruoyi.task/ry-params('hello')")))
  (testing "拒绝危险协议"
    (is (not (scheduler/invoke-target-allowed? "http://example.com")))
    (is (not (scheduler/invoke-target-allowed? "rmi://example.com")))
    (is (not (scheduler/invoke-target-allowed? "ldap://example.com")))
    (is (not (scheduler/invoke-target-allowed? "ldaps://example.com"))))
  (testing "拒绝非允许命名空间"
    (is (not (scheduler/invoke-target-allowed? "java.lang.System/exit")))
    (is (not (scheduler/invoke-target-allowed? "clojure.core/eval")))))


(deftest parse-arg-test
  (let [parse-arg #'scheduler/parse-arg]
    (testing "引号包裹的字符串剥掉首尾引号并保留内部空格"
      (is (= "hello" (parse-arg "'hello'")))
      (is (= "hello world" (parse-arg "\"hello world\""))))
    (testing "整数与负数"
      (is (= 42 (parse-arg "42")))
      (is (= -7 (parse-arg "-7"))))
    (testing "小数"
      (is (= 1.5 (parse-arg "1.5")))
      (is (= -0.25 (parse-arg "-0.25"))))
    (testing "布尔字面量"
      (is (true? (parse-arg "true")))
      (is (false? (parse-arg "false"))))
    (testing "其他内容按原字符串返回并去掉首尾空白"
      (is (= "abc" (parse-arg "  abc  ")))
      (is (= "1.2.3" (parse-arg "1.2.3")))
      (is (= "TRUE" (parse-arg "TRUE"))))))
