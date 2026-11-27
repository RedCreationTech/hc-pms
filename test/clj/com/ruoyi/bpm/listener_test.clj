(ns com.ruoyi.bpm.listener-test
  "任务监听器的动作落地: 候选人/指派/自动完成三种 action, 以及抄送与人工节点分发.
   用 proxy 假 task 驱动, 不需要引擎."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.bpm.core :as bpm])
  (:import
    (org.flowable.task.service.delegate DelegateTask)
    (org.flowable.identitylink.api IdentityLink)))


(defn- link
  [uid gid]
  (reify IdentityLink
    (getUserId [_] uid)
    (getGroupId [_] gid)))


(defn- recording-task
  "记录所有变更调用的假任务; candidates 为初始候选人."
  [calls & [candidates]]
  (proxy [DelegateTask] []
    (getId [] "task-1")
    (getProcessInstanceId [] "p1")
    (getName [] "审批")
    (getCandidates [] (java.util.LinkedHashSet. (vec candidates)))
    (addCandidateUsers [us] (swap! calls conj [:add-users (vec us)]) nil)
    (deleteCandidateUser [u] (swap! calls conj [:del-user u]) nil)
    (deleteCandidateGroup [g] (swap! calls conj [:del-group g]) nil)
    (setAssignee [a] (swap! calls conj [:assignee a]) nil)))


(deftest clear-candidates-test
  (testing "用户候选按 userId 删, 组候选按 groupId 删"
    (let [calls (atom [])
          task (recording-task calls [(link "alice" nil) (link nil "role:5")])]
      (#'bpm/clear-candidates! task)
      (is (= [[:del-user "alice"] [:del-group "role:5"]] @calls))))
  (testing "无候选人时不做任何调用"
    (let [calls (atom [])]
      (#'bpm/clear-candidates! (recording-task calls))
      (is (= [] @calls)))))


(deftest apply-action-candidates-test
  (testing "candidates 直接添加候选人"
    (let [calls (atom [])]
      (#'bpm/apply-action (recording-task calls) [:candidates ["alice" "bob"]])
      (is (= [[:add-users ["alice" "bob"]]] @calls))))
  (testing "nil 或非向量 action 忽略"
    (let [calls (atom [])]
      (#'bpm/apply-action (recording-task calls) nil)
      (#'bpm/apply-action (recording-task calls) "nope")
      (is (= [] @calls)))))


(deftest apply-action-assign-test
  (testing "assign 先清候选人, 首人为 assignee, 其余作候选"
    (let [calls (atom [])
          task (recording-task calls [(link "old" nil)])]
      (#'bpm/apply-action task [:assign ["alice" "bob"]])
      (is (= [:del-user "old"] (first @calls)) "先清掉旧候选人")
      (is (some #(= [:assignee "alice"] %) @calls))
      (is (some #(= [:add-users ["bob"]] %) @calls) "第二人起作候选人")))
  (testing "只有一人时不添加额外候选人"
    (let [calls (atom [])]
      (#'bpm/apply-action (recording-task calls) [:assign ["alice"]])
      (is (not-any? #(= :add-users (first %)) @calls))))
  (testing "空列表只清候选人, 不设 assignee"
    (let [calls (atom [])]
      (#'bpm/apply-action (recording-task calls [(link "old" nil)]) [:assign []])
      (is (not-any? #(= :assignee (first %)) @calls)))))


(deftest apply-action-complete-test
  (testing "无引擎时自动完成被跳过而不是抛错"
    (bpm/register-engine! nil)
    (let [calls (atom [])]
      (is (nil? (#'bpm/apply-action (recording-task calls) [:complete true])))
      (is (= [] @calls)))))


(deftest dispatch-task-test
  (testing "COPY_TASK 节点交给抄送处理器, 不再走候选解析"
    (let [copied (atom [])
          resolved (atom 0)]
      (bpm/set-copy-handler! (fn [task cfg] (swap! copied conj cfg)))
      (bpm/set-node-create-handler! (fn [_ _] (swap! resolved inc) nil))
      (try
        (#'bpm/dispatch-task! (recording-task (atom [])) {:nodeType "COPY_TASK"})
        (is (= 1 (count @copied)))
        (is (zero? @resolved))
        (finally (bpm/set-copy-handler! nil) (bpm/set-node-create-handler! nil)))))
  (testing "普通节点交给 create 处理器并落地其 action"
    (let [calls (atom [])]
      (bpm/set-node-create-handler! (fn [_ _] [:candidates ["alice"]]))
      (try
        (#'bpm/dispatch-task! (recording-task calls) {})
        (is (= [[:add-users ["alice"]]] @calls))
        (finally (bpm/set-node-create-handler! nil)))))
  (testing "nodeConfig 为空(NIL)时按空 map 传, 不抛错"
    (let [seen (atom ::none)]
      (bpm/set-node-create-handler! (fn [_ cfg] (reset! seen cfg) nil))
      (try
        (#'bpm/dispatch-task! (recording-task (atom [])) {})
        (is (= {} @seen))
        (finally (bpm/set-node-create-handler! nil)))))
  (testing "处理器抛错被吞掉并记日志, 不影响创建任务"
    (bpm/set-node-create-handler! (fn [_ _] (throw (ex-info "boom" {}))))
    (try
      (is (nil? (#'bpm/dispatch-task! (recording-task (atom [])) {})))
      (finally (bpm/set-node-create-handler! nil)))))