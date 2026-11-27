(ns com.ruoyi.domain.pms.cancellation-test
  "项目取消范围判定测试."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.domain.pms.cancellation :as cancel]))


(deftest stop-scope-test
  (testing "无已批准记录不覆盖"
    (is (false? (#'cancel/stop-scope? [] "N1")))
    (is (false? (#'cancel/stop-scope? [{:status "pending" :target "project"}] "N1"))))
  (testing "整项目取消覆盖任意节点"
    (is (true? (#'cancel/stop-scope? [{:status "approved" :target "project"}] "N1"))))
  (testing "节点取消仅覆盖受影响节点"
    (let [recs [{:status "approved" :target "node"
                 :affected_nodes [{:id "N1"} {:id "N2"}]}]]
      (is (true? (#'cancel/stop-scope? recs "N1")))
      (is (true? (#'cancel/stop-scope? recs "N2")))
      (is (false? (#'cancel/stop-scope? recs "N3")))))
  (testing "未知 target 视为不覆盖"
    (is (false? (#'cancel/stop-scope? [{:status "approved" :target "other"}] "N1")))))
