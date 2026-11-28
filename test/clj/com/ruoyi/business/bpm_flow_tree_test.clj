(ns com.ruoyi.business.bpm-flow-tree-test
  "tree->bpmn 的特征测试: 钉住各类节点生成的 BPMN 片段, 供重构时证明行为未变.
   纯函数测试, 不需要引擎/HTTP."
  (:require
    [clojure.string :as str]
    [clojure.test :refer [deftest testing is]]
    [com.ruoyi.domain.business.bpm-flow :as bpm-flow]))


(defn- chain
  "把节点串成 child-node 单链, 末节点自动接 END_EVENT_NODE."
  [& nodes]
  (reduce (fn [child node] (assoc node :child-node child))
          {:id "end" :type "END_EVENT_NODE" :name "结束"}
          (reverse nodes)))


(defn- xml-of
  [tree & [users groups]]
  (bpm-flow/tree->bpmn tree "flow_key" users groups))


(deftest tree-bpmn-envelope-test
  (let [xml (xml-of (chain {:id "start" :type "START_USER_NODE" :name "发起人"}))]
    (testing "XML 头与命名空间"
      (is (str/starts-with? xml "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"))
      (is (str/includes? xml "http://www.omg.org/spec/BPMN/20100524/MODEL"))
      (is (str/includes? xml "xmlns:flowable=\"http://flowable.org/bpmn\"")))
    (testing "process id 取 model-key"
      (is (str/includes? xml "<process id=\"flow_key\" isExecutable=\"true\">")))
    (testing "链上两节点各有一条顺序流"
      (is (str/includes? xml "<sequenceFlow id=\"start_end\" sourceRef=\"start\" targetRef=\"end\"/>")))))


(deftest tree-bpmn-end-event-id-test
  (testing "普通结束节点保留原 id"
    (let [xml (xml-of (chain {:id "start" :type "START_USER_NODE" :name "发起"}
                             {:id "end2" :type "END_EVENT_NODE" :name "结束2"}))]
      (is (str/includes? xml "id=\"end2\""))))
  (testing "reject 前缀的结束节点重命名为 rejectEnd* 避免冲突"
    (let [xml (xml-of (chain {:id "start" :type "START_USER_NODE" :name "发起"}
                             {:id "reject-1" :type "END_EVENT_NODE" :name "驳回"}))]
      (is (re-find #"id=\"rejectEnd\d+\"" xml))
      (is (not (str/includes? xml "id=\"reject-1\""))))))


(deftest tree-bpmn-user-task-test
  (let [users {"1" "alice" "2" "bob"}
        tree (chain {:id "start" :type "START_USER_NODE" :name "发起"}
                    {:id "t1" :type "USER_TASK_NODE" :name "审批"
                     :config {:approve-type "USER" :candidate-strategy "USER"
                              :candidate-param {:user-ids [1 2]}
                              :approve-method "ANY"}})
        xml (xml-of tree users)]
    (testing "生成 userTask 且烘焙候选人"
      (is (str/includes? xml "<userTask"))
      (is (str/includes? xml "flowable:candidateUsers=\"alice,bob\"")))
    (testing "多实例节点带 assignee 与 collection"
      (is (str/includes? xml "flowable:assignee=\"${approver}\""))
      (is (str/includes? xml "flowable:collection=\"${approverList_t1}\"")))
    (testing "挂 create 监听器"
      (is (str/includes? xml "event=\"create\" delegateExpression=\"${bpmTaskListener}\"")))))


(deftest tree-bpmn-transactor-and-copy-test
  (testing "办理人节点标 nodeType=TRANSACTOR"
    (let [xml (xml-of (chain {:id "start" :type "START_USER_NODE" :name "发起"}
                             {:id "x1" :type "TRANSACTOR_NODE" :name "办理"
                              :config {:node-type "TRANSACTOR"}}))]
      (is (str/includes? xml "&quot;nodeType&quot;:&quot;TRANSACTOR&quot;"))))
  (testing "抄送节点标 nodeType=COPY_TASK"
    (let [xml (xml-of (chain {:id "start" :type "START_USER_NODE" :name "发起"}
                             {:id "c1" :type "COPY_TASK_NODE" :name "抄送"
                              :config {:node-type "COPY_TASK"}}))]
      (is (str/includes? xml "&quot;nodeType&quot;:&quot;COPY_TASK&quot;")))))


(deftest tree-bpmn-gateway-and-branch-test
  (testing "条件分支节点展开为排他网关并生成条件线"
    (let [tree {:id "start" :type "START_USER_NODE" :name "发起"
                :child-node {:id "gw" :type "CONDITION_BRANCH_NODE" :name "判断"
                             :child-node {:id "pass" :type "END_EVENT_NODE" :name "通过"}
                             :condition-nodes [{:expression "${days > 3}"
                                                :child-node {:id "reject-x" :type "END_EVENT_NODE" :name "驳回"}}]}}
          xml (xml-of tree)]
      (is (str/includes? xml "<exclusiveGateway"))
      (testing "网关 default 指向默认出线"
        (is (re-find #"default=\"gw_(pass|rejectEnd\d+)\"" xml)))
      (testing "条件出线带 conditionExpression"
        (is (str/includes? xml "<conditionExpression xsi:type=\"tFormalExpression\">${days &gt; 3}</conditionExpression>")))))
  (testing "路由分支节点按 groups 生成目标出线"
    (let [tree {:id "start" :type "START_USER_NODE" :name "发起"
                :child-node {:id "r1" :type "ROUTER_BRANCH_NODE" :name "路由"
                             :config {:groups [{:target-node-id "a1"
                                                :rules [{:left-side "amount" :op-code ">" :right-side 100}]}]}
                             :child-node {:id "a1" :type "END_EVENT_NODE" :name "分支A"}}}
          xml (xml-of tree)]
      (is (str/includes? xml "<exclusiveGateway"))
      (is (re-find #"<sequenceFlow id=\"r1_a1\" sourceRef=\"r1\" targetRef=\"a1\">" xml))
      (is (str/includes? xml "${amount &gt; 100}")))))


(deftest tree-bpmn-trigger-and-child-process-test
  (testing "触发器节点用统一 JavaDelegate 入口"
    (let [xml (xml-of (chain {:id "start" :type "START_USER_NODE" :name "发起"}
                             {:id "tr1" :type "TRIGGER_NODE" :name "触发"
                              :config {:trigger-type "HTTP"}}))]
      (is (str/includes? xml "flowable:delegateExpression=\"${bpmTriggerDelegate}\""))
      (is (str/includes? xml "name=\"nodeConfig\""))))
  (testing "子流程节点指向 calledElement 并透传发起人"
    (let [xml (xml-of (chain {:id "start" :type "START_USER_NODE" :name "发起"}
                             {:id "cp1" :type "CHILD_PROCESS_NODE" :name "子流程"
                              :config {:child-process-key "sub_key"
                                       :initiator-strategy "START_USER"}}))]
      (is (str/includes? xml "<callActivity"))
      (is (str/includes? xml "flowable:calledElement=\"sub_key\""))
      (is (str/includes? xml "<flowable:in source=\"startUserId\" target=\"startUserId\"/>")))))


(deftest tree-bpmn-delay-and-timeout-test
  (testing "延迟器节点生成 timeDuration"
    (let [xml (xml-of (chain {:id "start" :type "START_USER_NODE" :name "发起"}
                             {:id "d1" :type "DELAY_TIMER_NODE" :name "延迟"
                              :config {:time-duration 2 :time-unit "HOUR"}}))]
      (is (str/includes? xml "<intermediateCatchEvent"))
      (is (str/includes? xml "PT2H"))))
  (testing "审批节点超时配置追加边界事件"
    (let [xml (xml-of (chain {:id "start" :type "START_USER_NODE" :name "发起"}
                             {:id "t1" :type "USER_TASK_NODE" :name "审批"
                              :config {:approve-type "USER" :candidate-strategy "USER"
                                       :candidate-param {:user-ids [1]}
                                       :timeout-handler {:enable true :time-duration 6
                                                         :time-unit "HOUR" :type "AUTO_PASS"}}}))]
      (is (str/includes? xml "id=\"timeout_t1\" attachedToRef=\"t1\""))
      (is (str/includes? xml "cancelActivity=\"false\"")))))

(deftest candidate-attrs-strategy-test
  (let [attrs #'bpm-flow/config->candidate-attrs
        users {"1" "alice" "2" "bob" "3" "carol"}
        groups {"9" ["1" "2"] "8" ["3"]}
        run (fn [cfg] (attrs cfg users groups))]
    (testing "USER 策略把 user_id 展开为用户名"
      (is (= " flowable:candidateUsers=\"alice,bob\""
             (run {:candidate-strategy "USER" :candidate-param {:user-ids ["1" "2"]}})))
      (testing "查不到的 user_id 被丢弃"
        (is (= " flowable:candidateUsers=\"alice\""
               (run {:candidate-strategy "USER" :candidate-param {:user-ids ["1" "99"]}})))))
    (testing "USER_GROUP 策略展开分组成员并去重"
      (is (= " flowable:candidateUsers=\"alice,bob,carol\""
             (run {:candidate-strategy "USER_GROUP"
                   :candidate-param {:user-group-ids ["9" "8"]}}))))
    (testing "分组类策略生成 prefix:id 形式的 candidateGroups"
      (is (= " flowable:candidateGroups=\"role:5,role:6\""
             (run {:candidate-strategy "ROLE" :candidate-param {:role-ids [5 6]}})))
      (is (= " flowable:candidateGroups=\"dept:10\""
             (run {:candidate-strategy "DEPT_MEMBER" :candidate-param {:dept-ids [10]}})))
      (is (= " flowable:candidateGroups=\"post:100,post:101\""
             (run {:candidate-strategy "POST" :candidate-param {:post-ids [100 101]}}))))
    (testing "部门负责人策略两种都落到 dept-leader"
      (doseq [s ["DEPT_LEADER" "MULTI_LEVEL_DEPT_LEADER"]]
        (is (= " flowable:candidateGroups=\"dept-leader:10\""
               (run {:candidate-strategy s :candidate-param {:dept-ids [10]}}))
            s)))
    (testing "抄送节点的用户与角色优先于候选策略"
      (is (= " flowable:candidateUsers=\"alice\""
             (run {:candidate-strategy "USER" :copy-user-ids [1]
                   :candidate-param {:user-ids [2]}})))
      (is (= " flowable:candidateGroups=\"role:5\""
             (run {:candidate-strategy "USER" :copy-role-ids [5]}))))
    (testing "运行时策略不生成静态候选"
      (doseq [s ["INITIATOR_SELF" "FORM_USER" "FORM_DEPT_LEADER" "EXPRESSION"]]
        (is (= "" (run {:candidate-strategy s})) s)))
    (testing "无策略返回空串"
      (is (= "" (run {}))))))


;; ── node-shape: 节点 BPMN 形态推导 ─────────────────────────────────────

(deftest node-shape-derives-tag-router-and-branch
  (let [shape #'bpm-flow/node-shape]
    (testing "路由分支节点渲染为排他网关"
      (is (= {:router? true :tag "exclusiveGateway" :branch? false}
             (shape {:type "ROUTER_BRANCH_NODE"}))))
    (testing "普通用户任务按类型映射标签且非分支"
      (is (= {:router? false :tag "userTask" :branch? false}
             (shape {:type "USER_TASK_NODE"}))))
    (testing "条件分支必须有子条件节点才成立"
      (is (true? (:branch? (shape {:type "CONDITION_BRANCH_NODE"
                                   :condition-nodes [{:child-node {:id "a"}}]}))))
      (is (false? (:branch? (shape {:type "CONDITION_BRANCH_NODE" :condition-nodes []}))))
      (is (false? (:branch? (shape {:type "CONDITION_BRANCH_NODE"})))))
    (testing "非 BRANCH 类型无论有无子节点都不是分支"
      (is (false? (:branch? (shape {:type "USER_TASK_NODE"
                                    :condition-nodes [{:child-node {:id "a"}}]})))))))
