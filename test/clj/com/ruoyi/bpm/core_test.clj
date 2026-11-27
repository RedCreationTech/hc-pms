(ns com.ruoyi.bpm.core-test
  "BPM 核心 API 单元测试:在独立的内存 H2 引擎上验证,无需 Integrant 系统."
  (:require
    [cheshire.core]
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.bpm.core :as bpm])
  (:import
    (org.flowable.engine
      ProcessEngineConfiguration)))


(defn- leave-bpmn
  "带排他网关 + 两个审批节点的请假流程."
  []
  (str "<?xml version=\"1.0\"?><definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\" "
       "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xmlns:flowable=\"http://flowable.org/bpmn\" "
       "id=\"d\" targetNamespace=\"http://bpmn.io/schema/bpmn\">"
       "<process id=\"leaveT\" name=\"请假审批\" isExecutable=\"true\">"
       "<startEvent id=\"start\"/>"
       "<userTask id=\"approve\" name=\"部门经理审批\" flowable:candidateUsers=\"admin\"/>"
       "<exclusiveGateway id=\"gw\"/>"
       "<userTask id=\"hr\" name=\"HR确认\" flowable:candidateUsers=\"hr\"/>"
       "<endEvent id=\"end\"/><endEvent id=\"rejectEnd\"/>"
       "<sequenceFlow id=\"f1\" sourceRef=\"start\" targetRef=\"approve\"/>"
       "<sequenceFlow id=\"f2\" sourceRef=\"approve\" targetRef=\"gw\"/>"
       "<sequenceFlow id=\"f3\" sourceRef=\"gw\" targetRef=\"hr\">"
       "<conditionExpression xsi:type=\"tFormalExpression\">${approved == true}</conditionExpression></sequenceFlow>"
       "<sequenceFlow id=\"f4\" sourceRef=\"gw\" targetRef=\"rejectEnd\">"
       "<conditionExpression xsi:type=\"tFormalExpression\">${approved == false}</conditionExpression></sequenceFlow>"
       "<sequenceFlow id=\"f5\" sourceRef=\"hr\" targetRef=\"end\"/>"
       "</process></definitions>"))


(defn- new-engine!
  "创建一个全新的内存 H2 引擎(每测试独立,避免状态污染)."
  []
  (let [cfg (ProcessEngineConfiguration/createStandaloneProcessEngineConfiguration)
        _ (.setJdbcUrl cfg (str "jdbc:h2:mem:bpmtest-" (System/nanoTime) ";DB_CLOSE_DELAY=-1"))
        _ (.setDatabaseSchemaUpdate cfg "true")
        _ (.setAsyncExecutorActivate cfg false)]
    (.buildProcessEngine cfg)))


(defn- with-leave-engine
  "在临时内存引擎上部署请假流程,调用 (f engine),最后关闭引擎."
  [f]
  (let [engine (new-engine!)]
    (try
      (bpm/deploy! engine (leave-bpmn) "leaveT" "请假审批")
      (f engine)
      (finally (.close engine)))))


(deftest full-approval-cycle
  (testing "完整审批周期：发起->经理审批->HR审批->结束, 已办/历史可追踪"
    (with-leave-engine
      (fn [engine]
        (let [started (bpm/start! engine "leaveT" "biz-1" {:days 3})
              pid (:process-instance-id started)]
          (is (some? pid))
          (is (= "biz-1" (:business-key started)))
          (is (= ["部门经理审批"] (mapv :name (bpm/todo-list engine "admin"))))
          (is (= 1 (bpm/todo-count engine "admin")))
          (is (= 1 (bpm/instance-count engine)))
          ;; 经理审批通过 -> HR 待办
          (let [t1 (first (bpm/todo-list engine "admin"))]
            (is (true? (bpm/approve! engine (:task-id t1) "admin" "同意")))
            (is (empty? (bpm/todo-list engine "admin")))
            (is (= ["HR确认"] (mapv :name (bpm/todo-list engine "hr")))))
          ;; HR 审批 -> 流程结束
          (let [t2 (first (bpm/todo-list engine "hr"))]
            (is (true? (bpm/approve! engine (:task-id t2) "hr" "OK")))
            (is (= 0 (bpm/instance-count engine))))
          ;; 已办可追踪操作人
          (is (some #(and (= "部门经理审批" (:name %)) (= "admin" (:assignee %)))
                    (bpm/done-list engine "admin")))
          ;; 历史包含两个审批节点
          (let [acts (bpm/history-of engine pid)]
            (is (some #(= "部门经理审批" (:activity-name %)) acts))
            (is (some #(= "HR确认" (:activity-name %)) acts))))))))


(deftest reject-path
  (testing "驳回：approved=false 走排他网关到终止节点"
    (with-leave-engine
      (fn [engine]
        (let [started (bpm/start! engine "leaveT" "biz-2" {:days 1})
              pid (:process-instance-id started)
              t1 (first (bpm/todo-list engine "admin"))]
          (is (true? (bpm/reject! engine (:task-id t1) "admin" "不同意")))
          (is (empty? (bpm/todo-list engine "admin")))
          (is (= 0 (bpm/instance-count engine)))
          (is (some #(= "rejectEnd" (:activity-id %)) (bpm/history-of engine pid))))))))


(deftest transfer-and-claim
  (testing "认领与转办"
    (with-leave-engine
      (fn [engine]
        (let [started (bpm/start! engine "leaveT" "biz-3")
              t1 (first (bpm/todo-list engine "admin"))]
          (is (true? (bpm/claim! engine (:task-id t1) "admin")))
          (is (= "admin" (:assignee (first (bpm/todo-list engine "admin")))))
          (is (true? (bpm/transfer! engine (:task-id t1) "admin" "manager")))
          (is (= ["部门经理审批"] (mapv :name (bpm/todo-list engine "manager"))))
          (is (empty? (bpm/todo-list engine "admin"))))))))


(deftest cmp-values-test
  (let [cmp #'bpm/cmp-values]
    (testing "两端都是数字时按数值比较"
      (is (true? (cmp ">" 5 "3")))
      (is (true? (cmp ">=" 3 3.0)))
      (is (true? (cmp "<" 2 10)))
      (is (true? (cmp "<=" "4" 4)))
      (is (true? (cmp "!=" 1 2)))
      (is (true? (cmp "==" 1 1)))
      (is (false? (cmp "==" 1 2))))
    (testing "另一端不是数字时按字符串比较"
      (is (true? (cmp "==" "abc" "abc")))
      (is (true? (cmp "!=" "abc" "abd")))
      (is (true? (cmp "==" 123 "123")))
      (is (false? (cmp "!=" "x" "x"))))
    (testing "nil 参与为非数字路径"
      (is (true? (cmp "==" nil "")))
      (is (true? (cmp "!=" nil "abc"))))
    (testing "未知操作码按等值处理"
      (is (true? (cmp "~=" 2 2))))))

(deftest eval-trigger-conditions-test
  (let [eval-cond #'bpm/eval-trigger-conditions]
    (testing "空规则视为通过"
      (is (true? (eval-cond nil {})))
      (is (true? (eval-cond [] {:a 1}))))
    (testing "变量与字面量比较"
      (is (true? (eval-cond [{:left-side "amount" :op-code ">" :right-side "100"}] {:amount 200}))))
    (testing "关键字变量名也能取到"
      (is (true? (eval-cond [{:left-side "amount" :op-code ">=" :right-side "100"}] {:amount "150"}))))
    (testing "right-side 支持 ${field} 占位"
      (is (true? (eval-cond [{:left-side "amount" :op-code "<" :right-side "${limit}"}]
                            {:amount 5 :limit 10}))))
    (testing "多条规则全部满足才通过"
      (is (false? (eval-cond [{:left-side "a" :op-code "==" :right-side "1"}
                              {:left-side "b" :op-code "==" :right-side "2"}]
                             {:a 1 :b 3}))))
    (testing "缺省操作码按等值"
      (is (true? (eval-cond [{:left-side "x" :right-side "hi"}] {:x "hi"}))))))

(deftest node-config-of-test
  (testing "非 Task 且无 task-id 时直接返回 nil"
    (is (nil? (bpm/node-config-of nil {})))
    (is (nil? (bpm/node-config-of nil {:name "x"}))))
  (testing "非 Task 的 map 带 task-id: 查询走 task 分支并解析节点配置"
    (let [xml (str "<?xml version=\"1.0\"?><definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\" "
                   "xmlns:flowable=\"http://flowable.org/bpmn\" "
                   "id=\"d\" targetNamespace=\"http://bpmn.io/schema/bpmn\">"
                   "<process id=\"cfg\" isExecutable=\"true\">"
                   "<startEvent id=\"start\"/><endEvent id=\"end\"/>"
                   "<userTask id=\"approve\" name=\"审批\">"
                   "<extensionElements><flowable:properties>"
                   "<flowable:property name=\"nodeConfig\" value=\"{&quot;formId&quot;:&quot;F1&quot;}\"/>"
                   "</flowable:properties></extensionElements></userTask>"
                   "<sequenceFlow id=\"f1\" sourceRef=\"start\" targetRef=\"approve\"/>"
                   "<sequenceFlow id=\"f2\" sourceRef=\"approve\" targetRef=\"end\"/>"
                   "</process></definitions>")
          engine (-> (ProcessEngineConfiguration/createStandaloneInMemProcessEngineConfiguration)
                     (.setJdbcUrl "jdbc:h2:mem:bpm-cfg-test;DB_CLOSE_DELAY=-1")
                     (.setDatabaseSchemaUpdate ProcessEngineConfiguration/DB_SCHEMA_UPDATE_TRUE)
                     (.setAsyncExecutorActivate false)
                     .buildProcessEngine)]
      (try
        (bpm/deploy! engine xml "cfg" "配置流程")
        (let [{pi :process-instance-id} (bpm/start! engine "cfg" "cfg-1")
              t (first (bpm/active-tasks-of engine pi))]
          (testing "Task 对象直接解析"
            (is (= "F1" (:formId (bpm/node-config-of engine t)))))
          (testing "task->map 形式带 :task-id 也能解析"
            (is (= "F1" (:formId (bpm/node-config-of engine {:task-id (:task-id t)})))))
          (testing "task->map 的 :id 键同样可用"
            (is (= "F1" (:formId (bpm/node-config-of engine {:id (:task-id t)})))))
          (testing "未知 task-id 不出错, 返回 nil"
            (is (nil? (bpm/node-config-of engine {:task-id "no-such-task"}))))
          (is (true? (bpm/complete! engine (:task-id t) "admin" {}))))
        (finally
          (.close engine))))))


(deftest deployment-exists-test
  (testing "已部署的 deployment 返回 true, 不存在的返回 false"
    (with-leave-engine
      (fn [engine]
        (let [dep-id (:deployment-id (first (bpm/definitions engine)))]
          (is (true? (bpm/deployment-exists? engine dep-id)))
          (is (true? (bpm/deployment-exists? engine (str dep-id))))
          (is (false? (bpm/deployment-exists? engine "no-such-deployment")))))))
  (testing "空 deployment-id 直接 false, 不查引擎"
    (is (false? (bpm/deployment-exists? nil nil)))
    (is (false? (bpm/deployment-exists? nil "")))))


;; ── 超时处理: 配置解读与任务挑选(纯函数, 无需引擎)─────────────────────

(deftest timeout-action-test
  (let [action #'bpm/timeout-action]
    (testing "新形状 {:timeout {:action ...}}"
      (is (= "AUTO_PASS" (action {:timeout {:action "AUTO_PASS"}})))
      (is (= "AUTO_REJECT" (action {:timeout {:action "AUTO_REJECT"}}))))
    (testing "旧形状 {:timeout-handler {:type ...}}"
      (is (= "AUTO_PASS" (action {:timeout-handler {:type "AUTO_PASS"}}))))
    (testing "action 优先于 type"
      (is (= "REMINDER" (action {:timeout {:action "REMINDER" :type "AUTO_PASS"}}))))
    (testing "未配置时默认 REMINDER"
      (is (= "REMINDER" (action {})))
      (is (= "REMINDER" (action nil)))
      (is (= "REMINDER" (action {:timeout {}}))))))


;; ── 超时处理: 监听器分支(假引擎, 验证 REMINDER/AUTO_REJECT/未知动作)─────

(defn- timeout-boundary
  "构造带 nodeConfig 超时配置的边界事件, 挂靠 t1."
  [action]
  (let [props (doto (org.flowable.bpmn.model.ExtensionElement.) (.setName "properties"))
        p (doto (org.flowable.bpmn.model.ExtensionElement.)
            (.setName "property")
            (.addAttribute (doto (org.flowable.bpmn.model.ExtensionAttribute.)
                             (.setName "name") (.setValue "nodeConfig")))
            (.addAttribute (doto (org.flowable.bpmn.model.ExtensionAttribute.)
                             (.setName "value")
                             (.setValue (cheshire.core/generate-string {:timeout {:action action}})))))
        be (doto (org.flowable.bpmn.model.BoundaryEvent.)
             (.setId "timeout_t1")
             (.setAttachedToRef (doto (org.flowable.bpmn.model.UserTask.) (.setId "t1"))))]
    (.addChildElement props p)
    (.addExtensionElement be props)
    be))


(defn- task-query-of
  "三层链式 TaskQuery 代理: processInstanceId → taskDefinitionKey → list, 返回 tasks."
  [tasks]
  (let [q-list (proxy [org.flowable.task.api.TaskQuery] [] (list [] tasks))
        q-key (proxy [org.flowable.task.api.TaskQuery] [] (taskDefinitionKey [_] q-list))]
    (proxy [org.flowable.task.api.TaskQuery] [] (processInstanceId [_] q-key))))


(defn- instance-query-of
  "ProcessInstanceQuery 代理: 恒返回一个运行中实例."
  []
  (let [q-count (proxy [org.flowable.engine.runtime.ProcessInstanceQuery] [] (count [] 1))]
    (proxy [org.flowable.engine.runtime.ProcessInstanceQuery] [] (processInstanceId [_] q-count))))


(defn- fake-engine
  "假引擎: 固定 BpmnModel, 任务查询返回 tasks, 并记录 complete/setVariableLocal 调用."
  [be tasks calls]
  (let [model (doto (org.flowable.bpmn.model.BpmnModel.)
                (.addProcess (doto (org.flowable.bpmn.model.Process.)
                               (.setId "p") (.addFlowElement be))))
        repo (proxy [org.flowable.engine.RepositoryService] [] (getBpmnModel [_] model))
        runtime (proxy [org.flowable.engine.RuntimeService] []
                  (createProcessInstanceQuery [] (instance-query-of)))
        ts (proxy [org.flowable.engine.TaskService] []
             (createTaskQuery [] (task-query-of tasks))
             (setVariableLocal [id k v] (swap! calls conj [:local id k v]) nil)
             (complete [id vars] (swap! calls conj [:complete id (into {} vars)]) nil))]
    (proxy [org.flowable.engine.ProcessEngine] []
      (getRepositoryService [] repo)
      (getRuntimeService [] runtime)
      (getTaskService [] ts))))


(defn- fake-execution
  []
  (proxy [org.flowable.engine.delegate.DelegateExecution] []
    (getProcessDefinitionId [] "d1")
    (getCurrentActivityId [] "timeout_t1")
    (getProcessInstanceId [] "p1")))


(defn- fire-timeout!
  "在假引擎上触发一次超时监听器, 返回调用记录."
  [action tasks]
  (let [calls (atom [])]
    (bpm/register-engine! (fake-engine (timeout-boundary action) tasks calls))
    (try
      (.notify (bpm/make-timeout-handler) (fake-execution))
      @calls
      (finally (bpm/register-engine! nil)))))


(deftest timeout-boundary-config-test
  (testing "nodeConfig 从边界事件读回"
    (is (= "REMINDER" (#'bpm/timeout-action (#'bpm/element-node-config (timeout-boundary "REMINDER")))))
    (is (= "AUTO_PASS" (#'bpm/timeout-action (#'bpm/element-node-config (timeout-boundary "AUTO_PASS")))))))


(deftest timeout-handler-reminder-test
  (testing "REMINDER 只记日志, 不碰任务"
    (is (= [] (fire-timeout! "REMINDER" [(proxy [org.flowable.task.api.Task] [] (getId [] "task-1"))])))))


(deftest timeout-handler-auto-reject-test
  (let [calls (fire-timeout! "AUTO_REJECT" [(proxy [org.flowable.task.api.Task] [] (getId [] "task-1"))])
        locals (filter #(= :local (first %)) calls)
        completed (filter #(= :complete (first %)) calls)]
    (testing "写任务局部变量 approved=false 与驳回备注"
      (is (some #(= [:local "task-1" "approved" false] %) locals))
      (is (some #(= [:local "task-1" "comment" "超时自动驳回"] %) locals)))
    (testing "完成任务并带流程变量 approved=false"
      (is (= 1 (count completed)))
      (is (= false (get (nth (first completed) 2) "approved"))))))


(deftest timeout-handler-unknown-action-test
  (testing "未知动作不完成任何任务"
    (is (= [] (fire-timeout! "FOO" [(proxy [org.flowable.task.api.Task] [] (getId [] "task-1"))])))))


(deftest move-to-activity-paths
  ;; 流程实例迁移: 目标节点有效性检查 + 目标节点查找的两条定义来源
  (with-leave-engine
    (fn [engine]
      (let [started (bpm/start! engine "leaveT" "mv-1" {:days 2})
            t1 (first (bpm/todo-list engine "admin"))]
        (testing "目标节点不存在: 抛可读业务错误而非 Flowable 的 NPE"
          (let [e (try (bpm/reject! engine (:task-id t1) "admin" "退回" "no-such-node")
                       nil
                       (catch clojure.lang.ExceptionInfo ex ex))]
            (is (some? e))
            (is (= 400 (:status (ex-data e))))
            (is (re-find #"no-such-node" (ex-message e)))))
        (testing "驳回自身节点: 运行中实例仍能从定义里找到目标节点, 任务重新激活"
          (is (true? (bpm/reject! engine (:task-id t1) "admin" "重新审批" "approve")))
          (is (some #(= "部门经理审批" (:name %)) (bpm/todo-list engine "admin"))))))))


(deftest move-to-activity-ended-instance
  ;; 实例结束后运行态记录已删除, 目标节点查找必须退回历史实例,
  ;; 否则撤回会把"实例已结束"误报成"没找到定义"
  (with-leave-engine
    (fn [engine]
      (let [started (bpm/start! engine "leaveT" "mv-2" {:days 2})
            pid (:process-instance-id started)
            _ (bpm/approve! engine (:task-id (first (bpm/todo-list engine "admin"))) "admin" "同意")
            hr-id (:task-id (first (bpm/todo-list engine "hr")))]
        (is (some? hr-id))
        (bpm/complete! engine hr-id "hr" {:approved false})
        (is (= 0 (bpm/instance-count engine)) "实例已结束")
        (testing "已结束实例: 目标节点查找退回历史实例, 报的是实例已结束"
          (is (some? ((deref (resolve 'com.ruoyi.bpm.core/instance-definition-id))
                      engine pid))
              "实例已结束, 定义 id 只能从历史实例查到"))
        (let [e (try (bpm/withdraw! engine hr-id "hr") nil
                       (catch clojure.lang.ExceptionInfo ex ex))]
            (is (some? e))
            (is (= 409 (:status (ex-data e))) "应是流程已结束的冲突, 而不是节点不存在")
            (is (re-find #"已结束" (ex-message e))))))))


(deftest complete-impl-paths
  ;; complete-impl 的三类副作用: 已审人去重变量 / 无权办理校验 / 实例结束回写与 webhook
  (with-leave-engine
    (fn [engine]
      (let [events (atom [])
            ended (atom [])
            started (bpm/start! engine "leaveT" "cp-1" {:days 2})
            pid (:process-instance-id started)]
        (bpm/set-webhook-dispatcher! (fn [ev info] (swap! events conj [ev info])))
        (bpm/set-instance-end-handler! (fn [info] (swap! ended conj info)))
        (try
          (testing "审批人未认领即办理: 记录已审人与最后审批人, 发 task_end"
            (let [t (first (bpm/todo-list engine "admin"))]
              (bpm/complete! engine (:task-id t) "admin" {:approved true}))
            (let [rt (.getRuntimeService engine)]
              (is (= ["admin"] (vec (.getVariable rt pid "bpmApprovedUsers"))))
              (is (= "admin" (.getVariable rt pid "bpmLastApprover")))
              (is (= ["task_end"] (mapv first @events)))))
          (testing "任务已被认领给他人: 非本人办理被拒, 状态码是 409(与并发冲突同档)"
            (let [t (first (bpm/todo-list engine "hr"))]
              (bpm/claim! engine (:task-id t) "hr")
              (let [e (try (bpm/complete! engine (:task-id t) "admin" {:approved true}) nil
                           (catch clojure.lang.ExceptionInfo ex ex))]
                (is (some? e) "admin 不是 hr 任务的处理人")
                (is (= "无权办理该任务(非本人)" (ex-message e))))))
          (testing "hr 驳回终止实例: 发 process_end, 回写 result=:reject"
            (reset! events [])
            (let [t (first (bpm/todo-list engine "hr"))]
              (bpm/complete! engine (:task-id t) "hr" {:approved false}))
            (is (= ["task_end" "process_end"] (mapv first @events)))
            (is (= 1 (count @ended)))
            (is (= :reject (:result (first @ended))))
            (is (= pid (:process-instance-id (first @ended)))))
          (finally
            (bpm/set-webhook-dispatcher! nil)
            (bpm/set-instance-end-handler! nil)))))))


(defn- with-mock-http
  "把 clj-http 的 get/post 换成记录请求并返回固定响应的桩."
  [response calls f]
  (with-redefs [clj-http.client/get (fn [url req] (swap! calls conj [:get url req]) response)
                clj-http.client/post (fn [url req] (swap! calls conj [:post url req]) response)]
    (f)))


(deftest trigger-http-test
  (let [trigger #'bpm/trigger-http!
        exec (fn [] (proxy [org.flowable.engine.delegate.DelegateExecution] []
                      (getVariables [] {"who" "admin"})
                      (setVariable [_ _] nil)))]
    (testing "缺少 url: 不发请求"
      (let [calls (atom [])]
        (with-mock-http {:status 200} calls #(trigger (exec) {}))
        (is (empty? @calls))))
    (testing "GET: 用 get 且 method 大小写不敏感"
      (let [calls (atom [])]
        (with-mock-http {:status 200 :body "{}"} calls
                        #(trigger (exec) {:url "http://x.test/a" :method "Get"}))
        (is (= :get (ffirst @calls)))
        (is (= "http://x.test/a" (second (first @calls))))))
    (testing "POST 默认: 无 body-params 时不带 form-params; 头里 ${who} 被解析"
      (let [calls (atom [])]
        (with-mock-http {:status 201 :body "{}"} calls
                        #(trigger (exec) {:url "http://x.test/b"
                                          :headers [{:key "X-Who" :value "hi ${who}"}
                                                    {:key "" :value "drop"}]}))
        (let [[[_ _ req]] @calls]
          (is (= {"X-Who" "hi admin"} (:headers req)))
          (is (nil? (:form-params req)))
          (is (false? (:throw-exceptions req))))))
    (testing "有 body-params: 作为 JSON 表单参数发送且值解析占位符"
      (let [calls (atom [])]
        (with-mock-http {:status 200 :body "{}"} calls
                        #(trigger (exec) {:url "http://x.test/c"
                                          :body-params [{:key "actor" :value "${who}"}]}))
        (let [[[_ _ req]] @calls]
          (is (= {:actor "admin"} (:form-params req)))
          (is (= :json (:content-type req))))))
    (testing "2xx: 按 response-mappings 回写, 空 source/target 的映射跳过"
      (let [calls (atom []) sink (atom {})]
        (let [exec (proxy [org.flowable.engine.delegate.DelegateExecution] []
                     (getVariables [] {})
                     (setVariable [k v] (swap! sink assoc k v)))]
          (with-mock-http {:status 200 :body "{\"data\":{\"id\":42}}"} calls
                          #(trigger exec {:url "http://x.test/e"
                                          :response-mappings [{:source "data.id" :target "rid"}
                                                              {:source "" :target "ignored"}
                                                              {:source "data.id" :target ""}]})))
        (is (= {"rid" 42} @sink))))
    (testing "2xx 但响应体不是 JSON: 解析为 nil, 不抛异常"
      (let [calls (atom []) sink (atom {})]
        (let [exec (proxy [org.flowable.engine.delegate.DelegateExecution] []
                     (getVariables [] {})
                     (setVariable [k v] (swap! sink assoc k v)))]
          (with-mock-http {:status 200 :body "not json"} calls
                          #(trigger exec {:url "http://x.test/f"
                                          :response-mappings [{:source "data.id" :target "rid"}]})))
        (is (contains? @sink "rid"))
        (is (nil? (get @sink "rid")))))
    (testing "非 2xx: 不回写变量"
      (let [calls (atom []) sink (atom {})]
        (let [exec (proxy [org.flowable.engine.delegate.DelegateExecution] []
                     (getVariables [] {"who" "admin"})
                     (setVariable [k v] (swap! sink assoc k v)))]
          (with-mock-http {:status 500 :body "{}"} calls
                          #(trigger exec {:url "http://x.test/d"
                                          :response-mappings [{:source "data.id" :target "rid"}]})))
        (is (empty? @sink))))))


(defn- next-node-bpmn
  "start -> a -> gw -> (b1 | b2 loop back to a) -> end, 节点都带 nodeConfig.formId."
  []
  (let [task (fn [id fid]
               (str "<userTask id=\"" id "\" name=\"" id "\"><extensionElements><flowable:properties>"
                    "<flowable:property name=\"nodeConfig\" value=\"{&quot;formId&quot;:&quot;" fid "&quot;}\"/>"
                    "</flowable:properties></extensionElements></userTask>"))]
    (str "<?xml version=\"1.0\"?><definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\" "
         "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xmlns:flowable=\"http://flowable.org/bpmn\" "
         "id=\"d\" targetNamespace=\"http://bpmn.io/schema/bpmn\">"
         "<process id=\"nx\" isExecutable=\"true\">"
         "<startEvent id=\"start\"/>" (task "a" "FA") (task "b1" "FB1")
         "<exclusiveGateway id=\"gw\"/>"
         "<endEvent id=\"end\"/>"
         "<sequenceFlow id=\"f1\" sourceRef=\"start\" targetRef=\"a\"/>"
         "<sequenceFlow id=\"f2\" sourceRef=\"a\" targetRef=\"gw\"/>"
         "<sequenceFlow id=\"f3\" sourceRef=\"gw\" targetRef=\"b1\">"
         "<conditionExpression xsi:type=\"tFormalExpression\">${go == true}</conditionExpression></sequenceFlow>"
         "<sequenceFlow id=\"f4\" sourceRef=\"gw\" targetRef=\"a\">"
         "<conditionExpression xsi:type=\"tFormalExpression\">${go == false}</conditionExpression></sequenceFlow>"
         "<sequenceFlow id=\"f5\" sourceRef=\"b1\" targetRef=\"end\"/>"
         "</process></definitions>")))


(deftest next-node-config-test
  (let [engine (new-engine!)]
    (try
      (bpm/deploy! engine (next-node-bpmn) "nx" "下一节点")
      (let [started (bpm/start! engine "nx" "nx-1" {:go true})
            t (first (bpm/active-tasks-of engine (:process-instance-id started)))]
        (testing "Task 对象: 穿过排他网关找到下一用户任务"
          (is (= "FB1" (:formId (bpm/next-node-config-of engine t)))))
        (testing "map 形式带 :task-id/:id 同样可用"
          (is (= "FB1" (:formId (bpm/next-node-config-of engine {:task-id (:task-id t)}))))
          (is (= "FB1" (:formId (bpm/next-node-config-of engine {:id (:task-id t)})))))
        (testing "条件为假时会绕回自身, 防环后仍能在有限步内收敛"
          (is (some? (bpm/next-node-config-of engine t))))
        (testing "未知 task-id 返回 nil 而非抛异常"
          (is (nil? (bpm/next-node-config-of engine {:task-id "no-such-task"})))))
      (finally (.close engine)))))



;; ── 触发器节点统一委托 make-trigger-delegate 的四种分发 ─────────────────

(defn- trigger-node
  "构造带 nodeConfig 触发器配置的用户任务节点(id=tg1)."
  [cfg]
  (let [props (doto (org.flowable.bpmn.model.ExtensionElement.) (.setName "properties"))
        p (doto (org.flowable.bpmn.model.ExtensionElement.)
            (.setName "property")
            (.addAttribute (doto (org.flowable.bpmn.model.ExtensionAttribute.)
                             (.setName "name") (.setValue "nodeConfig")))
            (.addAttribute (doto (org.flowable.bpmn.model.ExtensionAttribute.)
                             (.setName "value")
                             (.setValue (cheshire.core/generate-string cfg)))))
        node (doto (org.flowable.bpmn.model.UserTask.) (.setId "tg1"))]
    (.addChildElement props p)
    (.addExtensionElement node props)
    node))

(defn- engine-of
  "假引擎: getBpmnModel 恒返回挂有 node 的模型."
  [node]
  (let [model (doto (org.flowable.bpmn.model.BpmnModel.)
                (.addProcess (doto (org.flowable.bpmn.model.Process.)
                               (.setId "p") (.addFlowElement node))))
        repo (proxy [org.flowable.engine.RepositoryService] [] (getBpmnModel [_] model))]
    (proxy [org.flowable.engine.ProcessEngine] []
      (getRepositoryService [] repo))))

(defn- trigger-execution
  "记录 setVariable 调用的 DelegateExecution, 变量取自 vars."
  [vars writes]
  (proxy [org.flowable.engine.delegate.DelegateExecution] []
    (getProcessDefinitionId [] "d1")
    (getCurrentActivityId [] "tg1")
    (getProcessInstanceId [] "p1")
    (getVariables [] vars)
    (setVariable [k v] (swap! writes assoc k v) nil)))

(defn- fire-trigger!
  "在假引擎上执行一次触发器委托, 返回 setVariable 写入 map."
  [cfg vars]
  (let [writes (atom {})]
    (bpm/register-engine! (engine-of (trigger-node cfg)))
    (try
      (.execute (bpm/make-trigger-delegate) (trigger-execution vars writes))
      @writes
      (finally (bpm/register-engine! nil)))))

(deftest make-trigger-delegate-dispatch-test
  (testing "UPDATE_FORM 条件满足时把字段写入流程变量"
    (let [writes (fire-trigger! {:trigger-type "UPDATE_FORM"
                                 :fields [{:field "status" :value "done"}
                                          {:field "level" :value "2"}]
                                 :conditions []}
                                {})]
      (is (= "done" (get writes "status")))
      (is (= 2 (get writes "level")))))
  (testing "UPDATE_FORM 条件不满足时不写变量"
    (is (= {} (fire-trigger! {:trigger-type "UPDATE_FORM"
                              :fields [{:field "x" :value "1"}]
                              :conditions [{:left-side "gate" :op-code "==" :right-side "on"}]}
                             {:gate "off"}))))
  (testing "DELETE_FORM 把字段置 nil"
    (let [writes (fire-trigger! {:trigger-type "DELETE_FORM" :fields ["a" "b"]} {"a" 1})]
      (is (contains? writes "a"))
      (is (nil? (get writes "a")))
      (is (contains? writes "b"))))
  (testing "HTTP_REQUEST 缺 url 时跳过, 不写任何变量"
    (is (= {} (fire-trigger! {:trigger-type "HTTP_REQUEST"} {}))))
  (testing "trigger-type 缺省回落 type, 再缺省回落 HTTP_REQUEST(缺 url 即跳过)"
    (is (= {} (fire-trigger! {:type "HTTP_REQUEST"} {})))
    (is (= {} (fire-trigger! {} {}))))
  (testing "HTTP_CALLBACK 降级为直接通过, 不写变量"
    (is (= {} (fire-trigger! {:trigger-type "HTTP_CALLBACK"} {}))))
  (testing "未知触发器类型只记日志, 不写变量"
    (is (= {} (fire-trigger! {:trigger-type "BOGUS"} {})))))

(deftest make-trigger-delegate-nil-engine-test
  (testing "无引擎时 execute 直接返回, 不抛异常"
    (bpm/register-engine! nil)
    (let [writes (atom {})]
      (.execute (bpm/make-trigger-delegate) (trigger-execution {} writes))
      (is (= {} @writes)))))


;; ── apply-action: create 处理器动作落地 ─────────────────────────────────

(defn- id-link
  "假 IdentityLink: 只带 userId 或 groupId."
  [uid gid]
  (proxy [org.flowable.identitylink.api.IdentityLink] []
    (getUserId [] uid)
    (getGroupId [] gid)))

(defn- record-task
  "假 DelegateTask: 记录 addCandidateUsers/setAssignee/delete*, candidates 取自 links."
  [links log]
  (proxy [org.flowable.task.service.delegate.DelegateTask] []
    (getId [] "tk1")
(getCandidates [] (java.util.HashSet. ^java.util.Collection (vec links)))
    (addCandidateUsers [users] (swap! log conj [:add-candidates (vec users)]) nil)
    (deleteCandidateUser [u] (swap! log conj [:del-user u]) nil)
    (deleteCandidateGroup [g] (swap! log conj [:del-group g]) nil)
    (setAssignee [u] (swap! log conj [:assignee u]) nil)))

(deftest apply-action-branches-test
  (let [apply! (fn [action links]
                 (let [log (atom [])]
                   (bpm/register-engine! nil)
                   (#'bpm/apply-action (record-task links log) action)
                   @log))]
    (testing ":candidates 添加候选人"
      (is (= [[:add-candidates ["u1" "u2"]]]
             (apply! [:candidates ["u1" "u2"]] []))))
    (testing ":assign 单人: 清空候选人后指派"
      (is (= [[:del-user "old"] [:assignee "u1"]]
             (apply! [:assign ["u1"]] [(id-link "old" nil)]))))
    (testing ":assign 多人: 首人指派, 其余留作候选"
      (is (= [[:del-user "old"] [:assignee "u1"] [:add-candidates ["u2" "u3"]]]
             (apply! [:assign ["u1" "u2" "u3"]] [(id-link "old" nil)]))))
    (testing ":assign 按组删候选人"
      (is (= [[:del-group "role:1"] [:assignee "u1"]]
             (apply! [:assign ["u1"]] [(id-link nil "role:1")]))))
    (testing ":assign 空列表: 只清空, 不指派"
      (is (= [[:del-user "old"]]
             (apply! [:assign []] [(id-link "old" nil)]))))
    (testing "未知 action 只记日志, 不改任务"
      (is (= [] (apply! [:bogus ["x"]] []))))
    (testing "nil / 非 vector action 一律忽略"
      (is (= [] (apply! nil [])))
      (is (= [] (apply! "not-a-vector" []))))))


;; ── withdraw-to-start!: 撤回到起始节点 ─────────────────────────────────

(defn- hist-act
  "假 HistoricActivityInstance: 只带 activity-id."
  [activity-id]
  (proxy [org.flowable.engine.history.HistoricActivityInstance] []
    (getActivityId [] activity-id)))

(defn- withdraw-engine
  "假引擎: 历史 startEvent 依据 start-act(nil 表示无), 活动节点取自 active,
   记录 changeState 的 move 调用."
  [start-act active moves always-throw-active?]
(let [qref (atom nil)
        q (proxy [org.flowable.engine.history.HistoricActivityInstanceQuery] []
            (processInstanceId [_] @qref)
            (activityType [_] @qref)
            (orderByHistoricActivityInstanceStartTime [] @qref)
            (asc [] @qref)
            (list [] (if start-act [(hist-act start-act)] [])))
        _ (reset! qref q)
        hs (proxy [org.flowable.engine.HistoryService] []
             (createHistoricActivityInstanceQuery [] q))
        runtime (proxy [org.flowable.engine.RuntimeService] []
                  (getActiveActivityIds [_]
                    (if always-throw-active?
                      (throw (ex-info "boom" {}))
                      active))
                  (createChangeActivityStateBuilder []
                    (proxy [org.flowable.engine.runtime.ChangeActivityStateBuilder] []
                      (processInstanceId [_] nil)
                      (moveActivityIdTo [from to] (swap! moves conj [from to]) nil)
                      (changeState [] nil))))]
    (proxy [org.flowable.engine.ProcessEngine] []
      (getHistoryService [] hs)
      (getRuntimeService [] runtime))))

(deftest withdraw-to-start-branches-test
  (testing "正常撤回: 每个活动节点迁回 startEvent"
    (let [moves (atom [])]
      (is (true? (bpm/withdraw-to-start! (withdraw-engine "start" ["a1" "a2"] moves false) "p1")))
      (is (= [["a1" "start"] ["a2" "start"]] @moves))))
  (testing "无活动节点(已结束)抛冲突"
    (let [moves (atom [])]
      (is (thrown? clojure.lang.ExceptionInfo
                   (bpm/withdraw-to-start! (withdraw-engine "start" [] moves false) "p1")))
      (is (thrown? clojure.lang.ExceptionInfo
                   (bpm/withdraw-to-start! (withdraw-engine "start" nil moves true) "p1")))
      (is (= [] @moves))))
  (testing "有活动但历史无 startEvent 抛未找到"
    (let [moves (atom [])]
      (is (thrown? clojure.lang.ExceptionInfo
                   (bpm/withdraw-to-start! (withdraw-engine nil ["a1"] moves false) "p1")))
      (is (= [] @moves)))))


(deftest timeout-handler-auto-pass-test
  (let [calls (fire-timeout! "AUTO_PASS" [(proxy [org.flowable.task.api.Task] [] (getId [] "task-1"))])
        locals (filter #(= :local (first %)) calls)
        completed (filter #(= :complete (first %)) calls)]
    (testing "写任务局部变量 approved=true 与通过备注"
      (is (some #(= [:local "task-1" "approved" true] %) locals))
      (is (some #(= [:local "task-1" "comment" "超时自动通过"] %) locals)))
    (testing "完成任务并带流程变量 approved=true"
      (is (= 1 (count completed)))
      (is (= true (get (nth (first completed) 2) "approved"))))))

(deftest timeout-handler-no-engine-test
  (testing "无引擎时 notify 直接返回, 不抛异常"
    (bpm/register-engine! nil)
    (.notify (bpm/make-timeout-handler) (fake-execution))
    (is true)))

(deftest timeout-handler-non-boundary-element-test
  (testing "当前活动不是边界事件: 视为无超时配置, 默认 REMINDER, 不碰任务"
    (let [calls (atom [])
          task (proxy [org.flowable.task.api.Task] [] (getId [] "task-1"))
          ;; 模型里放一个 UserTask(非 BoundaryEvent), 且其 id 与执行活动 id 一致
          user-task (doto (org.flowable.bpmn.model.UserTask.) (.setId "timeout_t1"))
          engine (let [model (doto (org.flowable.bpmn.model.BpmnModel.)
                               (.addProcess (doto (org.flowable.bpmn.model.Process.)
                                              (.setId "p") (.addFlowElement user-task))))
                       repo (proxy [org.flowable.engine.RepositoryService] [] (getBpmnModel [_] model))
                       ts (proxy [org.flowable.engine.TaskService] []
                            (createTaskQuery [] (task-query-of [task]))
                            (setVariableLocal [id k v] (swap! calls conj [:local id k v]) nil)
                            (complete [id vars] (swap! calls conj [:complete id (into {} vars)]) nil))]
                   (proxy [org.flowable.engine.ProcessEngine] []
                     (getRepositoryService [] repo)
                     (getTaskService [] ts)))]
      (bpm/register-engine! engine)
      (try
        (.notify (bpm/make-timeout-handler) (fake-execution))
        (finally (bpm/register-engine! nil)))
      (is (= [] @calls)))))
