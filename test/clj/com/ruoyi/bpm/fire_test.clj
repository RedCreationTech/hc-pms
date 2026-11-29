(ns com.ruoyi.bpm.fire-test
  "分发器转发: 未注册跳过, 异常吞掉不影响主流程, 参数原样透传."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.bpm.core :as bpm]))


(def ^:private fire! (var-get #'com.ruoyi.bpm.core/fire!))


(deftest unregistered-is-noop-test
  (testing "未注册分发器时不调用也不抛错"
    (let [d (atom nil)]
      (is (nil? (fire! d "x" 1 2))))))


(deftest registered-receives-event-and-payload-test
  (testing "分发器收到事件名与载荷"
    (let [seen (atom nil)
          d (atom (fn [ev x] (reset! seen [ev x])))]
      (fire! d "label" :created {:id 1})
      (is (= [:created {:id 1}] @seen)))))


(deftest throwing-dispatcher-is-swallowed-test
  (testing "分发器抛异常被吞掉, 不冒泡到调用方"
    (let [d (atom (fn [_ _] (throw (RuntimeException. "boom"))))]
      (is (nil? (fire! d "[test]" :ev nil))))))


(deftest fire-webhook-passes-info-test
  (testing "webhook 转发把事件名与 info 交给已注册分发器"
    (let [seen (atom nil)]
      (bpm/set-webhook-dispatcher! (fn [ev info] (reset! seen [ev info])))
      (try
        (#'com.ruoyi.bpm.core/fire-webhook! "task_end" {:task-id "t1"})
        (is (= ["task_end" {:task-id "t1"}] @seen))
        (finally (bpm/set-webhook-dispatcher! nil))))))


(deftest status-errors-carry-status-test
  (testing "三个业务异常构造器各自带正确的 HTTP 状态"
    (doseq [[f status] [[bpm/invalid! 400] [bpm/not-found! 404] [bpm/conflict! 409]]]
      (let [e (try (f "m" {:k 1}) (catch clojure.lang.ExceptionInfo e e))]
        (is (= status (:status (ex-data e))) (str status))
        (is (= "m" (.getMessage e)))
        (is (= 1 (:k (ex-data e))) "附带数据保留")))))
