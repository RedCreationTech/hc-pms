(ns com.ruoyi.domain.business.bpm-mgmt-test
  "BPM 管理套件通用 CRUD 测试."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.domain.business.bpm-mgmt :as mgmt]))


(deftest update-item-test
  (testing "按模块字段收集参数, 空值补空串, 并补 id 与 update_by"
    (let [captured (atom nil)
          svc {:query-fn (fn [q p] (reset! captured [q p]))}]
      (mgmt/update-item svc :listener 9 {:name "n" :type "t"} "admin")
      (is (= :bpmmgmt/update-listener (first @captured)))
      (is (= {:name "n" :type "t" :event "" :listener "" :status "" :remark ""
              :listener_id 9 :update_by "admin"}
             (second @captured)))))
  (testing "未知模块抛 404"
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"未知的 BPM 管理模块"
          (mgmt/update-item {:query-fn (fn [_ _] nil)} :nope 1 {} "admin")))))
