(ns com.ruoyi.business.bpm-model-copy-test
  "模型复制 BPMN process key 改写的纯函数单测 (2026-12-02).

  背景: 复制模型时原先直接照搬 bpmn_xml, 导致副本部署后 Flowable 里的流程定义
  key 仍是原模型的 key, 按副本 key 发起会报
      No process definition found for key '<原 key>_copy'
  端到端测试要跑起引擎才能暴露该问题, 这里直接锁定 XML 改写这一最小环节:
     1) <process id> 必须改成副本 key;
     2) 带 key 属性的方言写法也要改;
     3) 非 process 标签上的同名属性不能被误改;
     4) 空 XML 原样返回, 不炸."
  (:require
    [clojure.string :as str]
    [clojure.test :refer [deftest is testing]]))


(defn- call
  "调用领域层私有函数."
  [sym & args]
  (apply (requiring-resolve (symbol "com.ruoyi.domain.business.bpm" (name sym))) args))


(def ^:private xml
  (str "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
       "<definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\""
       " xmlns:flowable=\"http://flowable.org/bpmn\" id=\"def\">"
       "<process id=\"leaveApproval\" name=\"请假审批\" isExecutable=\"true\">"
       "<startEvent id=\"start-node\" name=\"发起\"/>"
       "<userTask id=\"task-1\" name=\"经理审批\"/>"
       "</process>"
       "</definitions>"))


(deftest rewrite-process-id-test
  (testing "process id 改写为副本 key"
    (let [out (call 'rewrite-process-key xml "leaveApproval_copy")]
      (is (str/includes? out "<process id=\"leaveApproval_copy\""))
      (is (not (str/includes? out "<process id=\"leaveApproval\"")))))
  (testing "流程名与非 process 标签不受影响"
    (let [out (call 'rewrite-process-key xml "leaveApproval_copy")]
      (is (str/includes? out "name=\"请假审批\""))
      (is (str/includes? out "<startEvent id=\"start-node\""))
      (is (str/includes? out "<userTask id=\"task-1\""))
      (is (str/includes? out "id=\"def\""))))
  (testing "带 key 属性的方言写法同步改写"
    (let [src "<process id=\"old\" key=\"old\" name=\"x\"/>"
          out (call 'rewrite-process-key src "new_key")]
      (is (= out "<process id=\"new_key\" key=\"new_key\" name=\"x\"/>"))))
  (testing "空/ nil XML 原样返回"
    (is (nil? (call 'rewrite-process-key nil "k")))
    (is (= "" (call 'rewrite-process-key "" "k"))))
  (testing "重复改写幂等"
    (let [once (call 'rewrite-process-key xml "a_copy")
          twice (call 'rewrite-process-key once "a_copy")]
      (is (= once twice)))))
