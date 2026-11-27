(ns com.ruoyi.domain.business.bpm-stats-test
  "办公综合统计看板测试."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.bpm.core :as bpm]
    [com.ruoyi.domain.business.bpm :as biz]))


(defn- stub-service []
  {:engine ::engine
   :query-fn (fn [q _]
               (case q
                 :stats/leave-by-status [{:status "1" :cnt 2}
                                         {:status "2" :cnt 3}
                                         {:status "3" :cnt 1}]
                 :stats/reimburse-by-status [{:status "1" :cnt 1 :total_amount 100}
                                             {:status "2" :cnt 2 :total_amount 300}]
                 :stats/leave-total {:total 10}
                 :stats/reimburse-total {:total 5}
                 :stats/employee-total {:total 20}
                 :stats/customer-total {:total 7}
                 nil))})


(deftest office-stats-test
  (with-redefs [bpm/instance-count (constantly 4)
                bpm/definitions (constantly [1 2 3])
                bpm/todo-count (constantly 6)]
    (let [s (biz/office-stats (stub-service) "admin")]
      (testing "请假按状态拆分"
        (is (= 10 (get-in s [:leave :total])))
        (is (= 2 (get-in s [:leave :pending])))
        (is (= 3 (get-in s [:leave :approved])))
        (is (= 1 (get-in s [:leave :rejected]))))
      (testing "报销统计含金额汇总"
        (is (= 5 (get-in s [:reimburse :total])))
        (is (= 400 (get-in s [:reimburse :total-amount])))
        (is (= 100 (get-in s [:reimburse :pending-amount])))
        (is (= 300 (get-in s [:reimburse :approved-amount]))))
      (testing "流程与人员/客户汇总"
        (is (= 4 (get-in s [:process :running])))
        (is (= 3 (get-in s [:process :definitions])))
        (is (= 6 (get-in s [:process :my-todo])))
        (is (= 20 (get-in s [:hrm :employee-total])))
        (is (= 7 (get-in s [:crm :customer-total]))))))
  (testing "查询返回空时计数回退为 0"
    (with-redefs [bpm/instance-count (constantly 0)
                  bpm/definitions (constantly [])
                  bpm/todo-count (constantly 0)]
      (let [s (biz/office-stats {:engine ::e
                                 :query-fn (fn [q _] (case q
                                                       :stats/leave-total {:total 0}
                                                       :stats/reimburse-total {:total 0}
                                                       :stats/employee-total {:total 0}
                                                       :stats/customer-total {:total 0}
                                                       []))}
                            nil)]
        (is (= 0 (get-in s [:leave :pending])))
        (is (= 0 (get-in s [:reimburse :total-amount])))
        (is (= 0 (get-in s [:process :running])))))))
