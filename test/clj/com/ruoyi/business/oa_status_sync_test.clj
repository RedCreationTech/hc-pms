(ns com.ruoyi.business.oa-status-sync-test
  "请假/报销单状态同步的门控测试: 流程运行中=1, 已结束且驳回=3, 否则=2.
   该映射直接写库, 错一位就会把驳回单显示成已完成, 因此用真实流程逐档走完.
   注意: 这里必须用真实引擎而非 proxy - 生成式的 count/processInstanceId
   经反射调用不会回填, running? 会被误判为已结束."
  (:require
    [clojure.test :refer [deftest is testing use-fixtures]]
    [com.ruoyi.bpm.core :as bpm]
    [com.ruoyi.domain.business.leave :as leave]
    [com.ruoyi.domain.business.reimburse :as reimburse]
    [com.ruoyi.test-utils :refer [system-state system-fixture]]))


(use-fixtures :once (system-fixture))


(defn- bpmn
  "start -> approve1 -> gw0 ->(approved=true) end /(false) rejectEnd."
  [key]
  (str "<?xml version=\"1.0\"?><definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\" "
       "xmlns:flowable=\"http://flowable.org/bpmn\" id=\"d\" targetNamespace=\"http://bpmn.io/schema/bpmn\">"
       "<process id=\"" key "\" name=\"状态同步\" isExecutable=\"true\">"
       "<startEvent id=\"start\"/>"
       "<userTask id=\"approve1\" name=\"审批1\" flowable:candidateUsers=\"admin\"/>"
       "<exclusiveGateway id=\"gw0\"/>"
       "<endEvent id=\"end\"/>"
       "<endEvent id=\"rejectEnd\"/>"
       "<sequenceFlow id=\"f1\" sourceRef=\"start\" targetRef=\"approve1\"/>"
       "<sequenceFlow id=\"f2\" sourceRef=\"approve1\" targetRef=\"gw0\"/>"
       "<sequenceFlow id=\"f3\" sourceRef=\"gw0\" targetRef=\"end\">"
       "<conditionExpression>${approved == true}</conditionExpression></sequenceFlow>"
       "<sequenceFlow id=\"f4\" sourceRef=\"gw0\" targetRef=\"rejectEnd\">"
       "<conditionExpression>${approved == false}</conditionExpression></sequenceFlow>"
       "</process></definitions>"))


(def ^:private sync-bpmn (bpmn "statusSync"))


(defn- engine
  []
  (:engine (:app.business/bpm-service (system-state))))


(defn- write-log
  "假 query-fn: 记录每次写库, 返回 1."
  [writes]
  (fn [q params] (swap! writes conj [q params]) 1))


(defn- start-flow!
  "部署并启动 statusSync 流程, 返回 pid."
  []
  (let [e (engine)]
    (bpm/deploy! e sync-bpmn "statusSync" "状态同步")
    (:process-instance-id (bpm/start! e "statusSync" (str "oa-" (System/currentTimeMillis))))))


(defn- finish-first-task!
  "办结实例当前第一个任务, approved 决定走 end 还是 rejectEnd."
  [pid approved]
  (let [task-id (:task-id (first (filter #(= pid (:process-instance-id %))
                                         (bpm/todo-list (engine) "admin"))))]
    (bpm/complete! (engine) task-id "admin" {"approved" approved})))


(deftest leave-status-maps-running-rejected-and-closed
  (testing "运行中 -> 1"
    (let [writes (atom [])
          pid (start-flow!)]
      (is (= "1" (leave/sync-status! {:engine (engine) :query-fn (write-log writes)} pid)))
      (is (= [[:oa/update-leave-status {:process_instance_id pid :status "1"}]] @writes))))
  (testing "已结束且走 rejectEnd -> 3"
    (let [writes (atom [])
          pid (start-flow!)]
      (finish-first-task! pid false)
      (is (= "3" (leave/sync-status! {:engine (engine) :query-fn (write-log writes)} pid)))
      (is (= [[:oa/update-leave-status {:process_instance_id pid :status "3"}]] @writes))))
  (testing "已结束且正常走 end -> 2"
    (let [writes (atom [])
          pid (start-flow!)]
      (finish-first-task! pid true)
      (is (= "2" (leave/sync-status! {:engine (engine) :query-fn (write-log writes)} pid)))
      (is (= [[:oa/update-leave-status {:process_instance_id pid :status "2"}]] @writes)))))


(deftest reimburse-status-maps-running-rejected-and-closed
  (testing "运行中 -> 1"
    (let [writes (atom [])
          pid (start-flow!)]
      (is (= "1" (reimburse/sync-status! {:engine (engine) :query-fn (write-log writes)} pid)))
      (is (= [[:oa/update-reimburse-status {:process_instance_id pid :status "1"}]] @writes))))
  (testing "已结束且走 rejectEnd -> 3"
    (let [writes (atom [])
          pid (start-flow!)]
      (finish-first-task! pid false)
      (is (= "3" (reimburse/sync-status! {:engine (engine) :query-fn (write-log writes)} pid)))
      (is (= [[:oa/update-reimburse-status {:process_instance_id pid :status "3"}]] @writes))))
  (testing "已结束且正常走 end -> 2"
    (let [writes (atom [])
          pid (start-flow!)]
      (finish-first-task! pid true)
      (is (= "2" (reimburse/sync-status! {:engine (engine) :query-fn (write-log writes)} pid)))
      (is (= [[:oa/update-reimburse-status {:process_instance_id pid :status "2"}]] @writes)))))