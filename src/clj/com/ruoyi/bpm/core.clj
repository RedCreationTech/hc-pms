(ns com.ruoyi.bpm.core
  "Flowable 工作流引擎的高层封装.

  这一层是 BPM 能力的核心:把所有面向用户的 BPM 操作收敛为简洁的 Clojure 函数,
  Controller 只调用这里的函数,不直接触碰 Flowable 的 Java API.

  设计约定:
    · 所有函数接收 ProcessEngine 作为首参(解耦,可测试)
    · 返回 Clojure 数据结构(map/seq),方便序列化给前端
    · 审批约定:approve!/reject! 通过写入 :approved 布尔变量驱动,
      流程模型需用排他网关(exclusiveGateway)按该变量分流
    · 引擎状态全在 Flowable(H2),业务记录在 app 库,通过 business-key 关联
  "
  (:require
    [cheshire.core :as json]
    [clj-http.client :as http]
    [clojure.string :as str]
    [clojure.tools.logging :as log]
    [com.ruoyi.domain.business.json-field :as jf])
  (:import
    (java.util
      Date)
    (org.flowable.engine
      ProcessEngine
      TaskService)
    (org.flowable.engine.history
      HistoricActivityInstance)
    (org.flowable.engine.repository
      ProcessDefinition)
    (org.flowable.engine.runtime
      ProcessInstance)
    (org.flowable.task.api
      Task)
    (org.flowable.task.api.history
      HistoricTaskInstance)))


;; ── 业务错误码 ─────────────────────────────────────────────────────────
;; 控制器 wrap-err 读 ex-data 的 :status 作为业务码, 缺省 500. 把"调用方能用
;; 400/404/409 区分的情况"显式带上状态码, 避免把可自愈的用户输入错误都报成
;; 500(前端无法区分"我填错了"和"服务端挂了").
;;   400: 请求参数缺失/非法(缺 taskId, 目标节点或用户不存在, 流程 key 非法)
;;   404: 被引用的对象不存在(任务/实例/模型/定义)
;;   409: 与当前状态冲突(任务已被他人处理, 流程已结束)


(defn- status-error!
  "构造带 HTTP 状态的业务异常."
  [status msg data]
  (ex-info msg (assoc data :status status)))


(defn invalid!
  "参数或输入非法 -> 400."
  [msg data]
  (status-error! 400 msg data))


(defn not-found!
  "对象不存在 -> 404."
  [msg data]
  (status-error! 404 msg data))


(defn conflict!
  "与当前状态冲突 -> 409."
  [msg data]
  (status-error! 409 msg data))



;; ── 工具 ───────────────────────────────────────────────────────────────

(defn- vars-map
  "把 Clojure map 转成 java.util.HashMap(key 一律转字符串,供 Flowable 变量)."
  [m]
  (let [hm (java.util.HashMap.)]
    (doseq [[k v] m]
      (.put hm (name k) v))
    hm))


(defn- timestamp->str
  "Date 转 ISO 字符串."
  ^String [^Date d]
  (when d (str (.toInstant d))))


;; ── 流程定义 (Deployment / ProcessDefinition) ─────────────────────────

(defn deploy!
  "部署一个 BPMN 流程定义.返回 deployment-id.
   参数: engine, bpmn-xml, key, name"
  [^ProcessEngine engine bpmn-xml key name]
  (let [repo (.getRepositoryService engine)
        dep (-> (.createDeployment repo)
                (.name (str name))
                (.addString (str key ".bpmn20.xml") bpmn-xml))]
    (.getId (.deploy dep))))


(defn delete-deployment!
  "删除流程部署(级联清理实例)."
  [^ProcessEngine engine deployment-id]
  (.deleteDeployment (.getRepositoryService engine) deployment-id true))


(defn deployment-exists?
  "引擎中是否仍存在该 deployment.用于校验业务库记录的 deployment_id 是否有效."
  [^ProcessEngine engine deployment-id]
  (boolean
    (when (seq (str deployment-id))
      (some-> (.getRepositoryService engine)
              (.createDeploymentQuery)
              (.deploymentId (str deployment-id))
              .singleResult))))


(defn definitions
  "列出所有已部署的流程定义."
  [^ProcessEngine engine]
  (let [repo (.getRepositoryService engine)]
    (mapv (fn [^ProcessDefinition pd]
            {:id (.getId pd)
             :key (.getKey pd)
             :name (.getName pd)
             :version (.getVersion pd)
             :deployment-id (.getDeploymentId pd)
             :suspended? (.isSuspended pd)})
          (.list (.createProcessDefinitionQuery repo)))))


(defn definition-by-key
  "按 key 查流程定义."
  [^ProcessEngine engine key]
  (let [repo (.getRepositoryService engine)]
    (when-let [pd (.singleResult
                    (.processDefinitionKey (.createProcessDefinitionQuery repo) key))]
      {:id (.getId pd)
       :key (.getKey pd)
       :name (.getName pd)
       :version (.getVersion pd)})))


;; ── Phase 3 治理能力:流程定义版本 / 启停 / 清理 ───────────────────────

(defn latest-definition
  "某 key 最新版本的流程定义(含挂起状态)."
  [^ProcessEngine engine key]
  (let [repo (.getRepositoryService engine)
        q (-> (.createProcessDefinitionQuery repo)
              (.processDefinitionKey key)
              (.latestVersion))]
    (when-let [pd (.singleResult q)]
      {:id (.getId pd)
       :key (.getKey pd)
       :name (.getName pd)
       :version (.getVersion pd)
       :suspended? (.isSuspended pd)})))


(defn definition-page
  "流程定义分页(全部版本,按版本号倒序).返回 {:rows [...] :total n}.
   每行含 version / suspended? / deployment-id / deploy-time."
  [^ProcessEngine engine key offset size]
  (let [repo (.getRepositoryService engine)
        q0 (.createProcessDefinitionQuery repo)
        q1 (if (seq key) (.processDefinitionKey q0 key) q0)
        q (.desc (.orderByProcessDefinitionVersion q1))
        total (.count q)
        deploy-time (fn [^String dep-id]
                      (some-> (.createDeploymentQuery repo)
                              (.deploymentId dep-id)
                              .singleResult
                              (.getDeploymentTime)
                              (timestamp->str)))]
    {:total total
     :rows (mapv (fn [^ProcessDefinition pd]
                   {:id (.getId pd)
                    :key (.getKey pd)
                    :name (.getName pd)
                    :version (.getVersion pd)
                    :deployment-id (.getDeploymentId pd)
                    :suspended? (.isSuspended pd)
                    :deploy-time (deploy-time (.getDeploymentId pd))})
                 (.listPage q (int offset) (int size)))}))


(defn definition-key-of
  "按定义 id 查流程定义 key."
  [^ProcessEngine engine definition-id]
  (some-> (.getRepositoryService engine)
          (.createProcessDefinitionQuery)
          (.processDefinitionId definition-id)
          .singleResult
          (.getKey)))


(defn definition-xml
  "读取流程定义的 BPMN XML 文本."
  [^ProcessEngine engine definition-id]
  (with-open [is (.getProcessModel (.getRepositoryService engine) definition-id)]
    (when is (slurp is))))


(defn suspend-definition-by-key!
  "挂起某 key 的全部流程定义(挂起后不可发起新实例)."
  [^ProcessEngine engine key]
  (.suspendProcessDefinitionByKey (.getRepositoryService engine) key true nil)
  true)


(defn activate-definition-by-key!
  "激活某 key 的全部流程定义."
  [^ProcessEngine engine key]
  (.activateProcessDefinitionByKey (.getRepositoryService engine) key true nil)
  true)


(defn delete-deployments-by-key!
  "删除某 key 的全部部署(级联删除运行中/历史实例与定义).返回删除的部署数."
  [^ProcessEngine engine key]
  (let [repo (.getRepositoryService engine)
        deps (.list (-> (.createDeploymentQuery repo)
                        (.processDefinitionKey key)))]
    (doseq [^org.flowable.engine.repository.Deployment d deps]
      (.deleteDeployment repo (.getId d) true))
    (count deps)))


;; ── 流程实例 (ProcessInstance) ────────────────────────────────────────

(defn start!
  "发起流程实例.返回 process-instance-id.
   参数: engine, definition-key, business-key, [variables]"
  ([^ProcessEngine engine definition-key business-key]
   (start! engine definition-key business-key nil))
  ([^ProcessEngine engine definition-key business-key variables]
   (let [rt (.getRuntimeService engine)
         inst (if variables
                (.startProcessInstanceByKey rt definition-key business-key (vars-map variables))
                (.startProcessInstanceByKey rt definition-key business-key))]
     (when (nil? inst)
       (throw (not-found! "流程实例启动失败: 未找到流程定义" {:key definition-key})))
     {:process-instance-id (.getId ^ProcessInstance inst)
      :process-definition-id (.getProcessDefinitionId ^ProcessInstance inst)
      :business-key (.getBusinessKey ^ProcessInstance inst)})))


(defn running-instances
  "运行中的流程实例."
  [^ProcessEngine engine]
  (let [rt (.getRuntimeService engine)]
    (mapv (fn [^ProcessInstance pi]
            {:process-instance-id (.getId pi)
             :process-definition-id (.getProcessDefinitionId pi)
             :business-key (.getBusinessKey pi)
             :start-activity-id (.getStartActivityId pi)})
          (.list (.createProcessInstanceQuery rt)))))


(defn instance-count
  "运行中实例数."
  [^ProcessEngine engine]
  (.count (.createProcessInstanceQuery (.getRuntimeService engine))))


(defn suspend!
  "挂起流程实例."
  [^ProcessEngine engine process-instance-id]
  (.suspendProcessInstanceById (.getRuntimeService engine) process-instance-id)
  true)


(defn activate!
  "激活流程实例."
  [^ProcessEngine engine process-instance-id]
  (.activateProcessInstanceById (.getRuntimeService engine) process-instance-id)
  true)


(def ^:private managed-group-prefixes
  ["role:" "dept:" "dept-leader:" "post:"])


(defn- managed-group?
  "是否本系统同步出来的组(只对这些组做成员关系对账, 不碰引擎自带的组)."
  [gid]
  (boolean (some #(str/starts-with? (str gid) %) managed-group-prefixes)))


(defn- user-key
  "Flowable identity 里用户的主键: 用户名优先, 其次昵称, 最后 user_id."
  [u]
  (str (or (:user_name u) (:nick_name u) (:user_id u))))


(defn- desired-memberships
  "按系统当前数据算出应有的 [用户名 组id] 集合.
   只统计启用用户(status 为空或 0), 停用用户的角色/部门/岗位成员关系都应被移除."
  [data]
  (let [{:keys [users depts user-roles user-posts]} data
        str-id (fn [x] (str (or x "")))
        active (filter #(contains? #{nil "0"} (some-> (:status %) str)) users)
        by-id (into {} (map (juxt (comp str-id :user_id) identity)) active)]
    (set (concat
           (for [ur user-roles
                 :let [u (by-id (str-id (:user_id ur)))]
                 :when (and u (:role_id ur))]
             [(user-key u) (str "role:" (str-id (:role_id ur)))])
           (for [u active :when (:dept_id u)]
             [(user-key u) (str "dept:" (str-id (:dept_id u)))])
           (for [d depts
                 :let [u (by-id (str-id (or (:leader_id d) (:leader d))))]
                 :when u]
             [(user-key u) (str "dept-leader:" (str-id (:dept_id d)))])
           (for [up user-posts
                 :let [u (by-id (str-id (:user_id up)))]
                 :when (and u (:post_id up))]
             [(user-key u) (str "post:" (str-id (:post_id up)))])))))


(defn- ensure-group!
  "组不存在才创建, 已存在保持不动."
  [id-svc existing-group gid group-name]
  (when-not (existing-group gid)
    (let [g (.newGroup id-svc gid)]
      (.setName g (str group-name))
      (.saveGroup id-svc g))))


(defn- ensure-user!
  "用户不存在才创建, 昵称优先, 其次用户名与 id."
  [id-svc existing-user u]
  (let [uid (user-key u)]
    (when-not (existing-user uid)
      (let [user (.newUser id-svc uid)]
        (.setFirstName user (str (or (:nick_name u) (:user_name u) (:user_id u))))
        (.saveUser id-svc user)))))


(defn- reconcile-memberships!
  "删除失效成员关系, 补齐缺失的. 单条失败忽略: 并发或脏数据不应中断整个同步."
  [id-svc desired]
  (let [current (set (for [^org.flowable.idm.api.Group g (.list (.createGroupQuery id-svc))
                           :let [gid (.getId g)]
                           :when (managed-group? gid)
                           ^org.flowable.idm.api.User u
                           (.list (.memberOfGroup (.createUserQuery id-svc) gid))]
                       [(.getId u) gid]))]
    (doseq [[uid gid] (remove desired current)]
      (try (.deleteMembership id-svc uid gid) (catch Exception _ nil)))
    (doseq [[uid gid] (remove current desired)]
      (try (.createMembership id-svc uid gid) (catch Exception _ nil)))))


(defn sync-identity!
  "把系统用户/角色/部门/岗位同步到 Flowable identity 表,
   使 candidateGroups(role:id / dept:id / post:id / dept-leader:id) 运行时能被正确匹配.
   data-map 结构: {:users [...] :roles [...] :depts [...] :posts [...]
                   :user-roles [{:user_id :role_id}] :user-posts [{:user_id :post_id}]}"
  [^ProcessEngine engine data]
  (let [id-svc (.getIdentityService engine)
        {:keys [users roles depts posts]} data
        str-id (fn [x] (str (or x "")))
        existing-group (fn [id] (some-> (.createGroupQuery id-svc) (.groupId id) .singleResult))
        existing-user (fn [id] (some-> (.createUserQuery id-svc) (.userId id) .singleResult))]
    (doseq [r roles]
      (ensure-group! id-svc existing-group (str "role:" (str-id (:role_id r))) (:role_name r)))
    (doseq [d depts]
      (ensure-group! id-svc existing-group (str "dept:" (str-id (:dept_id d))) (:dept_name d))
      (ensure-group! id-svc existing-group (str "dept-leader:" (str-id (:dept_id d)))
                     (str (:dept_name d) "-负责人")))
    (doseq [p posts]
      (ensure-group! id-svc existing-group (str "post:" (str-id (:post_id p))) (:post_name p)))
    (doseq [u users]
      (ensure-user! id-svc existing-user u))
    ;; 成员关系按系统当前数据对账: 换部门/换岗/撤角色/停用/更换负责人都会在这里收敛
    (reconcile-memberships! id-svc (desired-memberships data))
    true))


(declare node-config-of)

(defonce ^:private engine-ref (atom nil))


(defn register-engine!
  [engine]
  (reset! engine-ref engine))


;; ── Phase 4:Webhook / 节点监听器 分发器 ────────────────────────────────
;;
;; 引擎封装层(TaskListener/complete* 等)不直接访问业务库,
;; 由 domain 层注册具体实现(关闭 query-fn),这里只做统一触发点的转发.
;; event ∈ #{"process_start" "process_end" "task_start" "task_end"},
;; info 为 {:task-id :process-instance-id :task-name}.

(defonce ^:private webhook-dispatcher (atom nil))


(defn set-webhook-dispatcher!
  "注册模型级 Webhook 触发器.f 签名: (fn [event info]).
   HTTP 失败只记日志不影响流程(domain 层保证)."
  [f]
  (reset! webhook-dispatcher f))


(defonce ^:private instance-end-handler (atom nil))


(defn set-instance-end-handler!
  "注册流程实例结束回写处理器.f 签名: (fn [info]),
   info = {:process-instance-id :task-id :task-name :result},
   result ∈ #{:approve :reject :cancel :terminate}.由 domain 层把结果状态回写业务库
   (如 biz_bpm_instance.status:通过/驳回/取消),失败只记日志不影响流程."
  [f]
  (reset! instance-end-handler f))


(defn- fire-instance-end!
  [info]
  (when-let [f @instance-end-handler]
    (try (f info)
         (catch Exception e
           (log/error "[bpm-instance-end] 实例结束回写失败:"
                      (:process-instance-id info) (.getMessage e))))))


(defonce ^:private node-listener-dispatcher (atom nil))


(defn set-node-listener-dispatcher!
  "注册节点监听器(nodeConfig.listeners)触发器.
   f 签名: (fn [event-name ^DelegateTask task]),event-name ∈ create/assign/complete."
  [f]
  (reset! node-listener-dispatcher f))


;; ── Phase 4:${字段} 占位符解析 ───────────────────────────────────────

(defn resolve-placeholders
  "把字符串中的 ${field} 占位符按 vars(字符串 key 的 map)替换;非字符串原样返回."
  [v vars]
  (if (string? v)
    (str/replace v #"\$\{([^}]+)\}"
                 (fn [[_ k]]
                   (str (get vars k (get vars (keyword k) (str "${" k "}"))))))
    v))


(defn- execution-vars
  "DelegateExecution 的流程变量 → 字符串 key 的 Clojure map."
  [^org.flowable.engine.delegate.DelegateExecution execution]
  (try
    (into {} (.getVariables execution))
    (catch Exception _ {})))


(defn process-running?
  "流程实例是否仍在运行(运行中的实例才存在于 ACT_RU_EXECUTION)."
  [^ProcessEngine engine process-instance-id]
  (pos? (.count (.processInstanceId (.createProcessInstanceQuery (.getRuntimeService engine))
                                    process-instance-id))))


(defn- fire!
  "把事件交给已注册的分发器, 未注册或抛异常都不影响主流程."
  [dispatcher label event x]
  (when-let [f @dispatcher]
    (try (f event x)
         (catch Exception e
           (log/error label "触发失败:" event (.getMessage e))))))


(defn- fire-webhook!
  "转发 Webhook 事件(忽略未注册与异常,绝不影响主流程)."
  [event info]
  (fire! webhook-dispatcher "[bpm-webhook]" event info))


(defn- fire-node-listener!
  "转发节点监听器事件(create/assign/complete)."
  [event-name ^org.flowable.task.service.delegate.DelegateTask task]
  (fire! node-listener-dispatcher "[bpm-node-listener]" event-name task))


(defonce ^:private node-create-handler (atom nil))


(defn set-node-create-handler!
  "注册节点 create 事件处理器.f 签名: (fn [task node-config] -> action)
   task 为 Flowable DelegateTask, 需要执行实体时自行按 getExecutionId 在
   命令上下文内取, 见 domain/bpm 的 expression-value.
  action 取值:
     [:candidates users]  添加候选人
     [:assign users]      指定办理人(清掉候选,第一人为 assignee)
     [:complete approved] 自动完成任务(approved 为 boolean 或 nil 表示不带变量)
   由 domain 层实现具体策略(候选解析 / 审批人为空策略 / 随机审批)."
  [f]
  (reset! node-create-handler f))


;; ── 抄送(COPY_TASK 节点自动抄送处理器注册)────────────────────────────

(defonce ^:private copy-handler (atom nil))


(defn set-copy-handler!
  "注册抄送节点处理器.f 签名: (fn [^DelegateTask task node-config]),
   由 domain 层实现:插入 biz_bpm_copy 记录并自动完成任务."
  [f]
  (reset! copy-handler f))


(defn- clear-candidates!
  "清空任务的候选人(用户按 userId 删, 组按 groupId 删)."
  [^org.flowable.task.service.delegate.DelegateTask task]
  (doseq [^org.flowable.identitylink.api.IdentityLink l (seq (.getCandidates task))]
    (if-let [u (.getUserId l)]
      (.deleteCandidateUser task u)
      (when-let [g (.getGroupId l)]
        (.deleteCandidateGroup task g)))))


(defn- complete-action!
  "自动完成节点: 带 approved 布尔变量(为 nil 时不写), 失败只记日志不中断创建."
  [^org.flowable.task.service.delegate.DelegateTask task approved]
  (when-let [^ProcessEngine engine @engine-ref]
    (let [vars (java.util.HashMap.)]
      (when (boolean? approved)
        (.put vars "approved" ^boolean approved))
      (try
        (.complete (.getTaskService engine) (.getId task) vars)
        (catch Exception e
          (log/error "[bpm-tasklistener] 自动完成节点失败:" (.getMessage e)))))))


(defn- apply-action
  "把 create 处理器算出的 action 落到任务上.
   [:candidates users] 添加候选人; [:assign users] 首人指派其余候选; [:complete approved] 自动完成."
  [^org.flowable.task.service.delegate.DelegateTask task action]
  (when (and action (vector? action))
    (case (first action)
      :candidates (.addCandidateUsers task
                                      (java.util.ArrayList. ^java.util.List (vec (second action))))
      :assign (let [users (mapv str (second action))]
                (clear-candidates! task)
                (when (seq users)
                  (.setAssignee task (first users))
                  (when (seq (rest users))
                    (.addCandidateUsers task
                                        (java.util.ArrayList. ^java.util.List (vec (rest users)))))))
      :complete (complete-action! task (second action))
      (log/warn "[bpm-tasklistener] 未知 action:" (pr-str action)))))


(defn- dispatch-task!
  "按节点类型分发 create 事件: 抄送节点交给抄送处理器, 其他交给节点 create 处理器并落地 action.
   处理器抛错只记日志, 不能让任务创建失败."
  [^org.flowable.task.service.delegate.DelegateTask task node-config]
  (try
    (let [copy? (= "COPY_TASK" (get-in node-config [:nodeType]))]
      (cond
        (and copy? @copy-handler) (@copy-handler task node-config)
        (and (not copy?) @node-create-handler)
        ;; 无 nodeConfig 的节点传 {}(静态候选由引擎烘焙,
        ;; 监听器只做 RANDOM/为空兜底/模型级自动去重)
        (when-let [action (@node-create-handler task (or node-config {}))]
          (apply-action task action))))
    (catch Exception e
      (log/error "[bpm-tasklistener] 解析任务监听器失败:" (.getMessage e)))))


(defn make-task-listener
  "构建一个 Flowable TaskListener:
   create 事件走抄送/节点 create 分发, 随后异步投递 task_start Webhook 并通知节点监听器;
   assignment/complete 事件只通知节点监听器."
  []
  (proxy [org.flowable.engine.delegate.TaskListener] []
    (notify
      [^org.flowable.task.service.delegate.DelegateTask task]
      ;; 同一个代理处理 create/assignment/complete 三个事件:
      ;; create → 候选解析 + Webhook task_start + 节点监听器 create
      ;; assignment → 节点监听器 assign
      ;; complete → 节点监听器 complete + Webhook task_end(见 complete*)
      (case (str (.getEventName task))
        "create"
        (do (dispatch-task! task (when-let [^ProcessEngine engine @engine-ref]
                                   (node-config-of engine task)))
            ;; task_start 在 Flowable 命令内触发,此时业务行尚未落库,
            ;; 同步投递必然查不到实例 → 守护线程异步投递(domain 层带重试)
            (when @webhook-dispatcher
              (let [info {:task-id (.getId task)
                          :process-instance-id (.getProcessInstanceId task)
                          :task-name (.getName task)}]
                (doto (Thread. ^Runnable (fn [] (fire-webhook! "task_start" info)))
                  (.setDaemon true)
                  (.start))))
            (fire-node-listener! "create" task))
        "assignment"
        (fire-node-listener! "assign" task)
        "complete"
        (fire-node-listener! "complete" task)
        nil))))


(defn- task->map
  "把 Flowable Task 对象转成 Clojure map."
  [^Task t]
  {:task-id (.getId t)
   :task-key (.getTaskDefinitionKey t)
   :name (.getName t)
   :description (.getDescription t)
   :assignee (.getAssignee t)
   :owner (.getOwner t)
   :process-instance-id (.getProcessInstanceId t)
   :process-definition-id (.getProcessDefinitionId t)
   :create-time (timestamp->str (.getCreateTime t))
   :due-date (timestamp->str (.getDueDate t))})


(defn task->map*
  "把 Flowable Task 对象转成 Clojure map(公开,供外部构造任务 map)."
  [^Task t]
  (task->map t))


(defn task-of
  "按任务 id 查单个任务(含实例 id/定义 id). 空 id 直接 400:
   把 nil 交给 Flowable 的 TaskQuery 会抛 (Task id is null) 这种内部异常."
  [^ProcessEngine engine task-id]
  (when (str/blank? (str task-id))
    (throw (invalid! "缺少任务编号 taskId" {:task-id task-id})))
  (some-> (.singleResult (.taskId (.createTaskQuery (.getTaskService engine)) task-id))
          task->map))


(defn historic-task-of
  "按任务 id 查历史任务(含已完成任务的实例 id/办理人/节点 key),撤回等已办场景使用."
  [^ProcessEngine engine task-id]
  (when-let [ht (some-> (.createHistoricTaskInstanceQuery (.getHistoryService engine))
                        (.taskId task-id)
                        .singleResult)]
    {:task-id (.getId ^HistoricTaskInstance ht)
     :name (.getName ^HistoricTaskInstance ht)
     :assignee (.getAssignee ^HistoricTaskInstance ht)
     :process-instance-id (.getProcessInstanceId ^HistoricTaskInstance ht)
     :task-definition-key (.getTaskDefinitionKey ^HistoricTaskInstance ht)}))


(defn todo-list
  "某人待办:候选人或已认领的任务."
  [^ProcessEngine engine user]
  (let [ts (.getTaskService engine)
        q (.taskCandidateOrAssigned (.createTaskQuery ts) user)]
    (mapv task->map (.list q))))


(defn todo-count
  "待办数."
  [^ProcessEngine engine user]
  (.count (.taskCandidateOrAssigned (.createTaskQuery (.getTaskService engine)) user)))


(defn active-tasks-of
  "某流程实例当前活动(运行中)任务 map 列表(按创建时间升序)."
  [^ProcessEngine engine process-instance-id]
  (mapv task->map
        (.list (.processInstanceId (.createTaskQuery (.getTaskService engine))
                                   process-instance-id))))


(defn- historic-done-query
  "某人已完成历史任务的查询 (按结束时间倒序)."
  ^org.flowable.task.api.history.HistoricTaskInstanceQuery
  [^ProcessEngine engine user]
  (let [hs (.getHistoryService engine)]
    (-> (.createHistoricTaskInstanceQuery hs)
        (.taskAssignee user)
        (.finished)
        (.orderByHistoricTaskInstanceEndTime)
        (.desc))))


(defn done-list
  "某人已办(历史已完成任务), 按结束时间倒序.
   不传分页参数时返回全部 (兼容旧调用); 传 limit 时最多返回 limit 行, 传 offset 时先跳过 offset 行."
  ([engine user] (done-list engine user {}))
  ([^ProcessEngine engine user {:keys [limit offset]}]
   (let [q (historic-done-query engine user)
         rows (if (and offset (pos? (long offset)))
                (.listPage q (int offset) (int (if (and limit (pos? (long limit)))
                                                 (long limit) 1000000)))
                (.list q))
         rows (if (and limit (pos? (long limit))) (take (int limit) rows) rows)]
     (mapv (fn [h]
             {:task-id (.getId h)
              :name (.getName h)
              :assignee (.getAssignee h)
              :process-instance-id (.getProcessInstanceId h)
              :start-time (timestamp->str (.getStartTime h))
              :end-time (timestamp->str (.getEndTime h))})
           rows))))


(defn done-count
  "某人已办(历史已完成任务)总数."
  [^ProcessEngine engine user]
  (.count (historic-done-query engine user)))


(defn claim!
  "认领任务."
  [^ProcessEngine engine task-id user]
  (.claim (.getTaskService engine) task-id user)
  true)


(defn unclaim!
  "释放认领."
  [^ProcessEngine engine task-id]
  (.unclaim (.getTaskService engine) task-id)
  true)


(defn transfer!
  "转办:直接改指派人.若指定 from-user,则校验任务当前归属."
  [^ProcessEngine engine task-id from-user to-user]
  (when (and from-user to-user (not= from-user to-user))
    (when-let [task (.singleResult (.taskId (.createTaskQuery (.getTaskService engine)) task-id))]
      (let [cur (.getAssignee task)]
        (when (and cur (not= cur from-user))
          (throw (invalid! "转办失败: 任务不属于该用户" {:task-id task-id :from from-user :cur cur}))))))
  (.setAssignee (.getTaskService engine) task-id to-user)
  true)


(defn delegate!
  "委派(保留 owner,受派人完成后回到 owner).Flowable 8 方法名为 delegateTask."
  [^ProcessEngine engine task-id to-user]
  (.delegateTask (.getTaskService engine) task-id to-user)
  true)


(defn resolve!
  "被委派人完成后回到 owner 待办."
  [^ProcessEngine engine task-id]
  (.resolveTask (.getTaskService engine) task-id)
  true)


(defn- task-entity
  "按任务 id 查运行中任务实体,不存在则抛错.
   先校验 id 非空: 直接把 nil 交给 Flowable 的 TaskQuery 会抛
   (Task id is null), 那是内部异常而不是可读的业务错误."
  [^ProcessEngine engine task-id]
  (when (str/blank? (str task-id))
    (throw (invalid! "缺少任务编号 taskId" {:task-id task-id})))
  (let [t (some-> (.taskId (.createTaskQuery (.getTaskService engine)) task-id)
                  .singleResult)]
    (when-not t
      (throw (not-found! "任务不存在或已完成" {:task-id task-id})))
    t))


(defn- child-sign-tasks
  "某任务的未完成(运行中)加签子任务.Flowable8 运行期 TaskQuery 无 taskParentTaskId,
   按 processInstanceId 查询后用 getParentTaskId 过滤."
  [^ProcessEngine engine task-id]
  (let [t (task-entity engine task-id)
        ts (.getTaskService engine)]
    (filter #(= task-id (.getParentTaskId ^Task %))
            (.list (.processInstanceId (.createTaskQuery ts) (.getProcessInstanceId t))))))


(defn- open-sign-count
  "某任务的未完成加签子任务数."
  [^ProcessEngine engine task-id]
  (count (child-sign-tasks engine task-id)))


(defn- assert-task-assignee!
  "任务已指派给他人时拒绝办理(交接场景除外: user 为空表示系统内部操作)."
  [^Task t task-id user]
  (let [cur (.getAssignee t)]
    (when (and cur (not= cur user))
      (throw (ex-info "无权办理该任务(非本人)" {:task-id task-id :assignee cur :user user})))
    cur))


(defn- record-approver!
  "记录已审人与最后审批人(模型级自动去重依据: APPROVE_ONCE / CONSECUTIVE)."
  [^ProcessEngine engine ^Task t user]
  (when (and user (.getProcessInstanceId t))
    (let [rt (.getRuntimeService engine)
          pid (.getProcessInstanceId t)
          cur-users (vec (or (.getVariable rt pid "bpmApprovedUsers") []))]
      (.setVariable rt pid "bpmApprovedUsers" (conj cur-users (str user)))
      (.setVariable rt pid "bpmLastApprover" (str user)))))


(defn- put-task-locals!
  "任务局部变量: 意见/审批结果/手写签名图(只属于本次任务, 不进流程变量)."
  [^org.flowable.engine.TaskService ts task-id variables]
  (when-let [c (:comment variables)]
    (.setVariableLocal ts task-id "comment" c))
  (when (contains? variables :approved)
    (.setVariableLocal ts task-id "approved" (boolean (:approved variables))))
  (when-let [s (or (:sign-pic-url variables) (:signPicUrl variables))]
    (.setVariableLocal ts task-id "signPicUrl" (str s))))


(defn- fire-task-end-events!
  "任务结束后的通知: task_end 必发; 实例随之结束时补发 process_end 并回写业务状态."
  [^ProcessEngine engine task-info variables]
  (when task-info
    (fire-webhook! "task_end" task-info)
    (when-not (process-running? engine (:process-instance-id task-info))
      (fire-webhook! "process_end" task-info)
      ;; 业务侧实例结束回写:approved=false 视为驳回终止,其余为通过结束
      (fire-instance-end! (assoc task-info
                                 :result (if (false? (:approved variables))
                                           :reject
                                           :approve))))))


(defn- complete-impl
  "完成任务并写入变量.若任务未认领且给定 user,则先认领给该用户(保证已办/历史可追踪).
  同时维护流程变量 bpmApprovedUsers/bpmLastApprover(模型级自动去重依据,同命令内可见)."
  [^ProcessEngine engine task-id user variables]
  (let [ts (.getTaskService engine)
        t (.singleResult (.taskId (.createTaskQuery ts) task-id))
        task-info (when t {:task-id (.getId ^Task t)
                           :process-instance-id (.getProcessInstanceId ^Task t)
                           :task-name (.getName ^Task t)})]
    (when t
      (when (and user (nil? (assert-task-assignee! t task-id user)))
        (.claim ts task-id user))
      (record-approver! engine t user))
    (put-task-locals! ts task-id variables)
    ;; approveUserSelected 要真的落到流程变量(下一节点策略读它), 不能只当任务局部变量
    (.complete ts task-id (vars-map (dissoc variables :comment :sign-pic-url :signPicUrl)))
    (fire-task-end-events! engine task-info variables))
  true)


(defn- complete*
  "完成任务入口:Flowable 乐观锁冲突(并发审批/操作同一任务)转成友好文案."
  [^ProcessEngine engine task-id user variables]
  (try
    (complete-impl engine task-id user variables)
    (catch org.flowable.common.engine.api.FlowableOptimisticLockingException _
      (throw (conflict! "任务已被他人处理，请刷新" {:task-id task-id}))))
  true)


(defn approve!
  "审批通过:完成任务,写入 approved=true.父任务通过前校验无未完成加签子任务.
   可选 sign-pic-url 作为任务局部变量存储手写签名图 URL.
   可选 next-user-ids: 本次审批指定的下一节点审批人(用户名),写在完成任务同一个命令里
   成为流程变量 approveUserSelected,供下一节点 APPROVE_USER_SELECT 策略解析."
  ([^ProcessEngine engine task-id user comment]
   (approve! engine task-id user comment nil))
  ([^ProcessEngine engine task-id user comment sign-pic-url]
   (approve! engine task-id user comment sign-pic-url nil))
  ([^ProcessEngine engine task-id user comment sign-pic-url next-user-ids]
   (when (pos? (open-sign-count engine task-id))
     (throw (conflict! "加签任务未完成" {:task-id task-id})))
   (complete* engine task-id user (cond-> {:approved true}
                                    comment (assoc :comment comment)
                                    sign-pic-url (assoc :sign-pic-url sign-pic-url)
                                    (seq next-user-ids)
                                    (assoc :approveUserSelected (mapv str next-user-ids))))
   true))


(defn complete!
  "通用完成任务(自定义变量)."
  [^ProcessEngine engine task-id user variables]
  (complete* engine task-id user variables)
  true)


(defn- element-config
  "从 BPMN 元素(FlowElement)的 extensionElements 解析 nodeConfig JSON, 无则 nil."
  [^org.flowable.bpmn.model.FlowElement el]
  (try
    (let [ext (.getExtensionElements el)
          nested (fn nested [parent]
                   (let [c (.getChildElements parent)]
                     (concat (or (.get c "property") []) (mapcat nested (or (.get c "properties") [])))))
          props-children (when ext (mapcat nested (or (.get ext "properties") (.get ext "flowable:properties"))))]
      (some (fn [^org.flowable.bpmn.model.ExtensionElement p]
              (when (= "nodeConfig" (.getAttributeValue p nil "name"))
                (when-let [v (.getAttributeValue p nil "value")]
                  (try (cheshire.core/parse-string v true) (catch Exception _ nil)))))
            props-children))
    (catch Exception _ nil)))


(defn- node-config-of-task
  "读取节点 nodeConfig 的共用实现, task 必须是 Flowable Task 对象."
  [engine ^org.flowable.task.api.Task task]
  (try
    (let [repo (.getRepositoryService engine)
          bpmn (.getBpmnModel repo (.getProcessDefinitionId task))]
      (element-config (.getFlowElement bpmn (.getTaskDefinitionKey task))))
    (catch Exception _ nil)))


(defn- user-task?
  [^org.flowable.bpmn.model.FlowElement e]
  (instance? org.flowable.bpmn.model.UserTask e))


(defn- next-user-task
  "沿出线找第一个用户任务节点(可穿越网关等非用户节点), 按 seen 防环."
  [^org.flowable.bpmn.model.FlowElement el seen]
  (when (and el (not (seen (.getId el))))
    (let [targets (keep #(.getTargetFlowElement ^org.flowable.bpmn.model.SequenceFlow %)
                        (.getOutgoingFlows ^org.flowable.bpmn.model.FlowNode el))]
      (or (some #(when (user-task? %) %) targets)
          (some #(next-user-task % (conj seen (.getId el))) targets)))))


(defn- resolve-task
  "Task 对象原样返回, 否则按 :task-id/:id 查运行中任务; 查不到返回 nil."
  [engine task]
  (if (instance? org.flowable.task.api.Task task)
    task
    (some-> (.taskId (.createTaskQuery (.getTaskService engine))
                     (str (or (:task-id task) (:id task))))
            .singleResult)))


(defn next-node-config-of
  "当前任务节点之后的下一个用户任务节点的 nodeConfig(沿出线穿越网关等非用户节点).
   供 APPROVE_USER_SELECT 场景: 当前审批人办理时指定下一节点审批人."
  [engine task]
  (try
    (let [^org.flowable.task.api.Task t (resolve-task engine task)
          bpmn (.getBpmnModel (.getRepositoryService engine) (.getProcessDefinitionId t))
          start (.getFlowElement bpmn (.getTaskDefinitionKey t))]
      (when-let [nt (next-user-task start #{})]
        (element-config nt)))
    (catch Exception _ nil)))


(defn node-config-of
  "从任务对应 BPMN 节点的 extensionElements 读取 nodeConfig JSON(config round-trip 数据).
   调用方可以传 Task 对象, 也可以传 task->map 的结果(只要带 :task-id).
   Flowable 解析 XML 时把 <flowable:properties> 存成不带前缀的键 properties/property,
   带前缀取不到(曾导致节点配置在任务详情/按钮/意见必填等读取点静默为空)."
  [engine task]
  (if (instance? org.flowable.task.api.Task task)
    (node-config-of-task engine task)
    (let [tid (or (:task-id task) (:id task))]
      (when tid
        (some-> (.taskId (.createTaskQuery (.getTaskService engine)) (str tid))
                .singleResult
                (->> (node-config-of-task engine)))))))


;; ── 操作按钮配置(nodeConfig.buttons)────────────────────────────────────

(def default-buttons
  "审批操作按钮默认配置:全部启用 + 默认名称."
  {"approve"    {"enable" true "displayName" "通过"}
   "reject"     {"enable" true "displayName" "驳回"}
   "transfer"   {"enable" true "displayName" "转办"}
   "delegate"   {"enable" true "displayName" "委派"}
   "add-sign"   {"enable" true "displayName" "加签"}
   "return"     {"enable" true "displayName" "退回"}})


(def default-transactor-buttons
  "办理人节点(nodeType=TRANSACTOR)默认按钮:只开\"办理\",其余操作隐藏."
  {"approve"    {"enable" true "displayName" "办理"}
   "reject"     {"enable" false "displayName" "驳回"}
   "transfer"   {"enable" false "displayName" "转办"}
   "delegate"   {"enable" false "displayName" "委派"}
   "add-sign"   {"enable" false "displayName" "加签"}
   "return"     {"enable" false "displayName" "退回"}})


(defn buttons-of
  "合并节点 buttons 配置与默认配置,返回 {btn-key {\"enable\" bool \"displayName\" str}}.
   nodeConfig JSON 解析后按钮 key/字段可能是 keyword 或字符串,两者都兼容;
   未配置时用 defaults(默认 default-buttons,办理人节点传 default-transactor-buttons)."
  ([node-config] (buttons-of node-config default-buttons))
  ([node-config defaults]
   (let [configured (or (:buttons node-config) {})
         get-btn (fn [k]
                   (let [b (or (get configured k) (get configured (keyword k)))]
                     (if (map? b) b {})))]
     (into {}
           (map (fn [[k default-v]]
                  (let [b (get-btn k)]
                    [k {"enable" (let [v (or (find b :enable) (find b "enable"))]
                                   (if v (boolean (val v)) (boolean (get default-v "enable"))))
                        "displayName" (or (:displayName b) (:display-name b)
                                          (get b "displayName") (get default-v "displayName"))}])))
           defaults))))


(defn- ext-children
  "扩展元素的子元素: 键名同时接受短名与 flowable: 前缀两种写法."
  [^org.flowable.bpmn.model.ExtensionElement el child-key]
  (when-let [children (.getChildElements el)]
    (or (.get children child-key) (.get children (str "flowable:" child-key)))))


(defn- property-entries
  "FlowElement 扩展里的 properties 子元素列表; 缺扩展或无 properties 时为空."
  [^org.flowable.bpmn.model.FlowElement el]
  (let [ext (.getExtensionElements el)
        props-list (when ext (or (.get ext "properties") (.get ext "flowable:properties")))
        props (when (and props-list (seq props-list)) (first props-list))]
    (or (ext-children props "property") [])))


(defn- node-config-of-prop
  "单个 property 元素: name=nodeConfig 时解析 value JSON, 其余返回 nil."
  [^org.flowable.bpmn.model.ExtensionElement p]
  (when (= "nodeConfig" (.getAttributeValue p nil "name"))
    (when-let [v (.getAttributeValue p nil "value")]
      (try (cheshire.core/parse-string v true) (catch Exception _ nil)))))


(defn- element-node-config
  "读取任意 FlowElement 的 nodeConfig 属性 JSON."
  [^org.flowable.bpmn.model.FlowElement el]
  (try
    (some node-config-of-prop (property-entries el))
    (catch Exception _ nil)))


;; ── 超时处理(boundary timer → TimeoutHandler)───────────────────────────

(defn- timeout-action
  "边界事件的超时动作: REMINDER(默认) / AUTO_PASS / AUTO_REJECT.
   兼容两种配置形状: {:timeout {:action ...}} 与节点配置里直接的 :timeout-handler."
  [cfg]
  (let [timeout (or (:timeout cfg) (:timeout-handler cfg) {})]
    (str (or (:action timeout) (:type timeout) "REMINDER"))))


(defn- attached-tasks
  "边界事件挂靠节点上的当前任务. 无挂靠节点时返回空."
  [^TaskService ts pid attached-id]
  (if attached-id
    (.list (-> (.createTaskQuery ts)
               (.processInstanceId pid)
               (.taskDefinitionKey attached-id)))
    '()))


(defn- complete-timeout-task!
  "按超时动作完成单个任务: 写任务局部变量(时间轴/流转记录展示)与流程变量 approved
   (驱动排他网关分流), 实例已结束则触发实例结束回调."
  [^ProcessEngine engine ^TaskService ts pid ^Task t approved? action-text]
  (try
    (.setVariableLocal ts (.getId t) "approved" approved?)
    (.setVariableLocal ts (.getId t) "comment" action-text)
    (.complete ts (.getId t) (doto (java.util.HashMap.) (.put "approved" approved?)))
    (when-not (process-running? engine pid)
      (fire-instance-end! {:process-instance-id pid
                           :task-name action-text
                           :result (if approved? :approve :reject)}))
    (catch Exception e
      (log/error "[bpm-timeout] 自动处理失败:" (.getMessage e)))))


(defn- boundary-of
  "执行所在元素是边界事件时返回它, 否则 nil."
  [^ProcessEngine engine ^org.flowable.engine.delegate.DelegateExecution execution]
  (let [bpmn (.getBpmnModel (.getRepositoryService engine) (.getProcessDefinitionId execution))
        el (some-> bpmn (.getFlowElement (.getCurrentActivityId execution)))]
    (when (instance? org.flowable.bpmn.model.BoundaryEvent el) el)))


(defn- boundary-target
  "边界事件挂靠的目标节点信息: 流程实例与挂靠活动 id."
  [^org.flowable.engine.delegate.DelegateExecution execution be]
  {:pid (.getProcessInstanceId execution)
   :attached-id (some-> be .getAttachedToRef .getId)})


(defn- auto-complete-on-timeout!
  "AUTO_PASS / AUTO_REJECT: 完成挂靠节点上的当前任务, 由网关按 approved 变量流转."
  [^ProcessEngine engine {:keys [pid attached-id]} action]
  (let [approved? (= action "AUTO_PASS")
        action-text (str "超时自动" (if approved? "通过" "驳回"))
        ts (.getTaskService engine)]
    (doseq [^Task t (attached-tasks ts pid attached-id)]
      (complete-timeout-task! engine ts pid t approved? action-text))
    (log/info "[bpm-timeout] 流程" pid "节点" attached-id action-text)))


(defn- handle-timeout!
  "按超时动作处理一次边界定时事件触发."
  [^ProcessEngine engine ^org.flowable.engine.delegate.DelegateExecution execution]
  (let [be (boundary-of engine execution)
        action (timeout-action (when be (element-node-config be)))
        target (boundary-target execution be)]
    (case action
      "REMINDER"
      (log/info "[bpm-timeout] 流程" (:pid target) "节点" (:attached-id target) "超时未处理, 提醒相关办理人")
      ("AUTO_PASS" "AUTO_REJECT") (auto-complete-on-timeout! engine target (str action))
      (log/warn "[bpm-timeout] 未知超时动作:" action))))


(defn make-timeout-handler
  "构建超时执行监听器:挂在 userTask 的非中断边界定时事件上,触发时按 nodeConfig 里的
   timeout 配置执行:REMINDER 记录提醒日志 / AUTO_PASS 自动通过 / AUTO_REJECT 自动驳回
   (完成当前节点任务并写 approved 变量,由网关按正常出线流转)."
  []
  (proxy [org.flowable.engine.delegate.ExecutionListener] []
    (notify
      [^org.flowable.engine.delegate.DelegateExecution execution]
      (try
        (when-let [^ProcessEngine engine @engine-ref]
          (handle-timeout! engine execution))
        (catch Exception e
          (log/error "[bpm-timeout] 超时处理失败:" (.getMessage e)))))))


;; ── Phase 4 触发器节点(serviceTask + bpmTriggerDelegate)────────────────

(defn- coerce-num
  [v]
  (cond
    (number? v) (double v)
    (nil? v) nil
    :else (try (Double/parseDouble (str v)) (catch Exception _ nil))))


(defn- cmp-values
  "条件比较:两端都能解析为数字则数值比较,否则字符串比较."
  [op lv rv]
  (let [ln (coerce-num lv) rn (coerce-num rv)]
    (if (and ln rn)
      (case (str op)
        ">"  (> ln rn)
        ">=" (>= ln rn)
        "<"  (< ln rn)
        "<=" (<= ln rn)
        "!=" (not= ln rn)
        (= ln rn))
      (if (= "!=" (str op))
        (not= (str lv) (str rv))
        (= (str lv) (str rv))))))


(defn- eval-trigger-conditions
  "UPDATE_FORM 触发器的条件规则(全部 AND,空规则视为 true).
   left-side 为流程变量名,right-side 支持 ${field} 占位与数字字面量."
  [rules vars]
  (every? (fn [{:keys [left-side op-code right-side]}]
            (let [lv (get vars (str left-side) (get vars (keyword (str left-side))))
                  rv (resolve-placeholders right-side vars)]
              (cmp-values (or op-code "==") lv rv)))
          (or rules [])))


(defn- header-pairs
  "触发器请求头: 丢弃空 key, 值里的 ${field} 按流程变量解析."
  [headers vars]
  (into {}
        (keep (fn [{:keys [key value]}]
                (when (seq (str key))
                  [(str key) (str (resolve-placeholders value vars))])))
        headers))


(defn- body-pairs
  "触发器表单参数: 丢弃空 key, 值里的 ${field} 按流程变量解析."
  [body-params vars]
  (into {}
        (keep (fn [{:keys [key value]}]
                (when (seq (str key))
                  [(keyword (str key)) (resolve-placeholders value vars)])))
        body-params))


(defn- trigger-request
  "按 method(默认 POST) 发请求, 非 2xx 与网络异常由调用方统一处理."
  [url method headers body]
  (let [req (cond-> {:headers headers
                     :socket-timeout 10000
                     :conn-timeout 5000
                     :throw-exceptions false}
              (seq body) (assoc :form-params body :content-type :json))]
    (if (= "get" method)
      (http/get (str url) req)
      (http/post (str url) req))))


(defn- writeback-mappings!
  "把响应的 JSON 字段按 response-mappings 写成流程变量; 双方任一为空则跳过该条."
  [^org.flowable.engine.delegate.DelegateExecution execution mappings parsed]
  (doseq [{:keys [source target]} mappings]
    (when (and (seq (str source)) (seq (str target)))
      (.setVariable execution (str target) (jf/get-path parsed (str source)))))
  (count (filter #(and (seq (str (:source %))) (seq (str (:target %)))) mappings)))


(defn- trigger-http!
  "HTTP_REQUEST 触发器:发请求(失败只记日志),2xx 时按 response-mappings
   把响应 JSON 的字段回写为流程变量(供后续条件/表单使用)."
  [^org.flowable.engine.delegate.DelegateExecution execution cfg]
  (let [url (:url cfg)]
    (if (str/blank? (str url))
      (log/warn "[bpm-trigger] HTTP_REQUEST 缺少 url，跳过")
      (let [vars (execution-vars execution)
            method (str/lower-case (str (or (:method cfg) "POST")))
            req-headers (header-pairs (:headers cfg) vars)
            req-body (body-pairs (:body-params cfg) vars)
            resp (trigger-request url method req-headers req-body)
            status (long (or (:status resp) 0))]
        (if (<= 200 status 299)
          (let [parsed (try (json/parse-string (str (:body resp)) true)
                            (catch Exception _ nil))
                n (writeback-mappings! execution (:response-mappings cfg) parsed)]
            (log/info "[bpm-trigger] HTTP_REQUEST" url "->" status "回写" n "个变量"))
          (log/error "[bpm-trigger] HTTP_REQUEST" url "返回非 2xx:" status))))))


(defn- parse-form-value
  "表单字段值:${} 占位解析后,数字字面量转数值,其余保留字符串."
  [v vars]
  (let [r (resolve-placeholders v vars)]
    (if (string? r)
      (if-let [n (and (re-matches #"-?\d+(\.\d+)?" r) (coerce-num r))]
        (if (re-matches #"-?\d+" r) (long n) n)
        r)
      r)))


(defn- trigger-update-form!
  "UPDATE_FORM 触发器:条件满足时把多组 字段=值 写入流程变量(值支持 ${field})."
  [^org.flowable.engine.delegate.DelegateExecution execution cfg]
  (let [vars (execution-vars execution)]
    (when (eval-trigger-conditions (:conditions cfg) vars)
      (doseq [{:keys [field value]} (:fields cfg)]
        (when (seq (str field))
          (.setVariable execution (str field) (parse-form-value value vars))))
      (log/info "[bpm-trigger] UPDATE_FORM 已更新" (count (:fields cfg)) "个字段"))))


(defn- trigger-delete-form!
  "DELETE_FORM 触发器:清除指定字段的流程变量."
  [^org.flowable.engine.delegate.DelegateExecution execution cfg]
  (doseq [f (:fields cfg)]
    (when (seq (str f))
      (.setVariable execution (str f) nil)
      (log/info "[bpm-trigger] DELETE_FORM 清除字段" f))))


(defn make-trigger-delegate
  "触发器节点统一 JavaDelegate(nodeConfig.trigger-type 分发):
    HTTP_REQUEST   发 HTTP 请求,响应按 response-mappings 回写流程变量/表单字段
    HTTP_CALLBACK  本期降级:等待外部回调 → 仅记日志后直接通过
    UPDATE_FORM    条件+多组 字段=值 更新表单数据(流程变量)
    DELETE_FORM    清除多选字段
   任何失败只记日志,不阻断流程."
  []
  (proxy [org.flowable.engine.delegate.JavaDelegate] []
    (execute
      [^org.flowable.engine.delegate.DelegateExecution execution]
      (try
        (when-let [^ProcessEngine engine @engine-ref]
          (let [repo (.getRepositoryService engine)
                bpmn (.getBpmnModel repo (.getProcessDefinitionId execution))
                el (.getFlowElement bpmn (.getCurrentActivityId execution))
                cfg (element-node-config el)
                ttype (str (or (:trigger-type cfg) (:type cfg) "HTTP_REQUEST"))]
            (case ttype
              "HTTP_REQUEST" (trigger-http! execution cfg)
              "HTTP_CALLBACK" (log/info "[bpm-trigger] HTTP 回调节点（降级）："
                                        "不等待外部回调，流程继续。实例="
                                        (.getProcessInstanceId execution))
              "UPDATE_FORM" (trigger-update-form! execution cfg)
              "DELETE_FORM" (trigger-delete-form! execution cfg)
              (log/warn "[bpm-trigger] 未知触发器类型:" ttype))))
        (catch Exception e
          (log/error "[bpm-trigger] 触发器执行失败:" (.getMessage e)))))))


(def reject-to-start-marker
  "驳回到起始节点的专用标记值(return-list 首节点为空时提供\"发起人(退回起始)\"选项,
   reject 收到该值时把流程迁回 startEvent)."
  "__START__")


(defn- start-event-activity-id
  "流程实例的 startEvent 活动 id(历史记录查询)."
  [^ProcessEngine engine process-instance-id]
  (some-> (.createHistoricActivityInstanceQuery (.getHistoryService engine))
          (.processInstanceId process-instance-id)
          (.activityType "startEvent")
          (.orderByHistoricActivityInstanceStartTime)
          (.asc)
          .list first (.getActivityId)))


(defn- running-definition-id
  [^ProcessEngine engine process-instance-id]
  (some-> (.createProcessInstanceQuery (.getRuntimeService engine))
          (.processInstanceId process-instance-id)
          .singleResult
          (.getProcessDefinitionId)))


(defn- historic-definition-id
  [^ProcessEngine engine process-instance-id]
  (some-> (.createHistoricProcessInstanceQuery (.getHistoryService engine))
          (.processInstanceId process-instance-id)
          .singleResult
          (.getProcessDefinitionId)))


(defn- instance-definition-id
  "实例的流程定义 id: 优先运行中实例, 实例已结束时退回历史实例. 都没有返回 nil."
  [^ProcessEngine engine process-instance-id]
  (or (running-definition-id engine process-instance-id)
      (historic-definition-id engine process-instance-id)))


(defn- find-activity
  "在实例对应的 BPMN 模型里找目标节点, 定义或节点缺失返回 nil."
  [^ProcessEngine engine process-instance-id to-activity-id]
  (when-let [def-id (instance-definition-id engine process-instance-id)]
    (when-let [model (.getBpmnModel (.getRepositoryService engine) def-id)]
      (.getFlowElement ^org.flowable.bpmn.model.BpmnModel model (str to-activity-id)))))


(defn- move-to-activity!
  "把流程实例从当前活动迁移到目标活动(驳回/撤回).
   目标活动不存在时 Flowable 直接抛 NullPointerException, 这里先换成可读的业务错误."
  [^ProcessEngine engine process-instance-id from-activity-id to-activity-id]
  (when-not (find-activity engine process-instance-id to-activity-id)
    (throw (ex-info (str "目标节点不存在: " to-activity-id)
                    {:process-instance-id process-instance-id
                     :activity-id to-activity-id :status 400})))
  (-> (.createChangeActivityStateBuilder (.getRuntimeService engine))
      (.processInstanceId process-instance-id)
      (.moveActivityIdTo from-activity-id to-activity-id)
      .changeState)
  true)


(defn- reject-return-node
  "驳回目标节点: 显式传入优先, 其次节点配置的驳回到指定节点(驼峰/中划线两套键)."
  [return-node-id node-config]
  (let [handler (or (:reject-handler node-config) (:rejectHandler node-config))]
    (or return-node-id
        (:return-node-id handler)
        (:return-node handler)
        (:reject-return-node node-config)
        (:rejectReturnNode node-config))))


(defn- set-comment!
  "驳回前把审批意见写入流程变量 comment (无意见则不写)."
  [engine pid comment]
  (when comment
    (.setVariable (.getRuntimeService engine) pid "comment" comment)))


(defn- reject-to-start!
  "驳回到起始节点(首节点审批人无前序节点时 return-list 提供该选项)."
  [engine t comment]
  (let [pid (.getProcessInstanceId t)
        start-act (start-event-activity-id engine pid)]
    (when-not start-act
      (throw (not-found! "找不到流程起始节点" {:process-instance-id pid})))
    (set-comment! engine pid comment)
    (move-to-activity! engine pid (.getTaskDefinitionKey t) start-act)))


(defn- reject-to-node!
  "驳回到指定节点: 不 complete, 直接迁移流程实例(changeState 自动处理当前任务;
   驳回到自身时同节点迁移 = 重新激活当前审批)."
  [engine t comment return-node]
  (set-comment! engine (.getProcessInstanceId t) comment)
  (move-to-activity! engine (.getProcessInstanceId t) (.getTaskDefinitionKey t) return-node))


(defn- reject-by-gateway!
  "无条件驳回到网关: 完成任务并写入 approved=false, 由网关条件分流."
  [^ProcessEngine engine task-id user comment sign-pic-url]
  (complete* engine task-id user (cond-> {:approved false}
                                   comment (assoc :comment comment)
                                   sign-pic-url (assoc :sign-pic-url sign-pic-url))))


(defn reject!
  "审批驳回:完成任务,写入 approved=false.
   若显式传入 return-node-id(前端从 return-list 选择)或任务节点配置了
   “驳回到指定节点”(reject-handler.type=RETURN_USER_TASK),
   则把流程实例迁移回目标节点重新审批;否则走网关条件分流(approved=false)."
  ([^ProcessEngine engine task-id user comment]
   (reject! engine task-id user comment nil))
  ([^ProcessEngine engine task-id user comment return-node-id]
   (reject! engine task-id user comment return-node-id nil))
  ([^ProcessEngine engine task-id user comment return-node-id sign-pic-url]
   (let [t (some-> (.taskId (.createTaskQuery (.getTaskService engine)) task-id) .singleResult)
         return-node (when t
                       (reject-return-node return-node-id (node-config-of engine t)))]
     (cond
       (and t (= reject-to-start-marker return-node)) (reject-to-start! engine t comment)
       (and t return-node) (reject-to-node! engine t comment return-node)
       ;; 终止流程(FINISH_PROCESS)或无条件: complete + approved=false 走网关
       :else (reject-by-gateway! engine task-id user comment sign-pic-url))
     true)))


;; ── 历史 (History) ─────────────────────────────────────────────────────

(defn history-of
  "某流程实例的活动轨迹(按时间排序)."
  [^ProcessEngine engine process-instance-id]
  (let [hs (.getHistoryService engine)
        q (-> (.createHistoricActivityInstanceQuery hs)
              (.processInstanceId process-instance-id)
              (.orderByHistoricActivityInstanceStartTime)
              (.asc))]
    (mapv (fn [^HistoricActivityInstance h]
            {:activity-id (.getActivityId h)
             :activity-type (.getActivityType h)
             :activity-name (.getActivityName h)
             :assignee (.getAssignee h)
             :start-time (timestamp->str (.getStartTime h))
             :end-time (timestamp->str (.getEndTime h))
             :duration (when (and (.getStartTime h) (.getEndTime h))
                         (str (.getDurationInMillis h)))})
          (.list q))))


(defn task-history-of
  "某流程实例的任务级审批历史(含任务局部变量 comment/approved,按结束时间倒序)."
  [^ProcessEngine engine process-instance-id]
  (let [hs (.getHistoryService engine)
        q (-> (.createHistoricTaskInstanceQuery hs)
              (.processInstanceId process-instance-id)
              (.includeTaskLocalVariables)
              (.orderByHistoricTaskInstanceEndTime)
              (.desc))]
    (mapv (fn [^HistoricTaskInstance t]
            (let [locals (try (.getTaskLocalVariables t) (catch Exception _ nil))]
              {:task-id (.getId t)
               :name (.getName t)
               :assignee (.getAssignee t)
               :start-time (timestamp->str (.getStartTime t))
               :end-time (timestamp->str (.getEndTime t))
               :comment (get locals "comment")
               :approved (get locals "approved")
               :sign-pic-url (get locals "signPicUrl")}))
          (.list q))))


;; ── 流程图示 (diagram) ─────────────────────────────────────────────────

(defn active-activity-ids
  "流程实例当前正在执行的活动节点 id.流程已结束时返回空."
  [^ProcessEngine engine process-instance-id]
  (try
    (vec (.getActiveActivityIds (.getRuntimeService engine) process-instance-id))
    (catch Exception _ [])))


(defn completed-activity-ids
  "流程实例已结束的活动节点 id(按历史去重)."
  [^ProcessEngine engine process-instance-id]
  (->> (history-of engine process-instance-id)
       (filter :end-time)
       (map :activity-id)
       (remove nil?)
       distinct
       vec))


(defn all-tasks
  "全部运行中任务(管理员视图)."
  [^ProcessEngine engine]
  (mapv task->map (.list (.createTaskQuery (.getTaskService engine)))))


(defn terminate!
  "终止流程实例(运维操作)."
  [^ProcessEngine engine process-instance-id reason]
  (.deleteProcessInstance (.getRuntimeService engine) process-instance-id (or reason "运维终止"))
  (fire-webhook! "process_end" {:process-instance-id process-instance-id
                                :task-name "运维终止"})
  (fire-instance-end! {:process-instance-id process-instance-id
                       :task-name (or reason "运维终止")
                       :result :terminate})
  true)


;; ── 加签 / 减签 ────────────────────────────────────────────────────────



(defn create-sign!
  "加签:为当前任务创建子任务(parentTaskId=当前任务),每个加签人一条.
   type 为 before/after(仅前端展示语义,子任务都须先完成);reason 存子任务局部变量."
  [^ProcessEngine engine task-id user-names sign-type reason]
  (let [t (task-entity engine task-id)
        ts (.getTaskService engine)]
    (when (empty? (seq user-names))
      (throw (invalid! "加签人不能为空" {:task-id task-id})))
    (doseq [u user-names]
      (let [child (.newTask ts)]
        (.setName child (str (.getName t)))
        (.setParentTaskId child task-id)
        (.setAssignee child (str u))
        (.setProcessInstanceId child (.getProcessInstanceId t))
        (.setTaskDefinitionKey child (.getTaskDefinitionKey t))
        (.saveTask ts child)
        (when sign-type
          (.setVariableLocal ts (.getId child) "signType" (str sign-type)))
        (when reason
          (.setVariableLocal ts (.getId child) "signReason" (str reason)))))
    true))


(defn delete-sign!
  "减签:删除指定加签人的未完成子任务,reason 记录到父任务评论."
  [^ProcessEngine engine task-id user-names reason]
  (let [t (task-entity engine task-id)
        ts (.getTaskService engine)
        user-set (set (map str user-names))
        children (filter #(contains? user-set (str (.getAssignee ^Task %)))
                         (child-sign-tasks engine task-id))]
    (when (empty? children)
      (throw (not-found! "没有可减签的加签任务" {:task-id task-id :users user-names})))
    (doseq [^Task c children]
      (.deleteTask ts (.getId c) true))
    (when reason
      (.addComment ts task-id (.getProcessInstanceId t) (str "减签: " reason)))
    true))


(defn sign-list
  "某任务的加签子任务列表(含 assignee/status/reason,按创建时间升序)."
  [^ProcessEngine engine task-id]
  (let [hs (.getHistoryService engine)
        q (-> (.createHistoricTaskInstanceQuery hs)
              (.taskParentTaskId task-id)
              (.includeTaskLocalVariables)
              (.orderByHistoricTaskInstanceStartTime)
              (.asc))]
    (mapv (fn [^HistoricTaskInstance h]
            (let [locals (try (.getTaskLocalVariables h) (catch Exception _ nil))]
              {:task-id (.getId h)
               :name (.getName h)
               :assignee (.getAssignee h)
               :status (if (.getEndTime h) "FINISHED" "RUNNING")
               :sign-type (get locals "signType")
               :reason (get locals "signReason")
               :create-time (timestamp->str (.getStartTime h))
               :end-time (timestamp->str (.getEndTime h))}))
          (.list q))))


;; ── 取消 / 撤回 ────────────────────────────────────────────────────────

(defn cancel-instance!
  "取消流程实例(发起人/管理员)."
  [^ProcessEngine engine process-instance-id reason]
  (.deleteProcessInstance (.getRuntimeService engine)
                          process-instance-id (or reason "取消申请"))
  (fire-webhook! "process_end" {:process-instance-id process-instance-id
                                :task-name "取消申请"})
  (fire-instance-end! {:process-instance-id process-instance-id
                       :task-name (or reason "取消申请")
                       :result :cancel})
  true)


(defn- active-activity-ids-safe
  [^ProcessEngine engine process-instance-id]
  (try
    (vec (.getActiveActivityIds (.getRuntimeService engine) process-instance-id))
    (catch Exception _ [])))


(defn withdraw!
  "撤回:审批人把自己刚审完的任务撤回(要求下一节点任务未完成).
   把流程实例从下一活动迁移回本任务节点,并把新任务指派人还原为原审批人."
  [^ProcessEngine engine task-id user]
  (let [hs (.getHistoryService engine)
        ht (some-> (.createHistoricTaskInstanceQuery hs)
                   (.taskId task-id) .singleResult)]
    (when-not ht
      (throw (not-found! "任务不存在" {:task-id task-id})))
    (when-not (= (str user) (str (.getAssignee ht)))
      (throw (invalid! "只能撤回本人审批的任务" {:task-id task-id :user user})))
    (let [pid (.getProcessInstanceId ht)
          act (.getTaskDefinitionKey ht)
          active (active-activity-ids-safe engine pid)]
      (when (empty? active)
        (throw (conflict! "流程已结束，无法撤回" {:process-instance-id pid})))
      (let [next-acts (remove #(= act %) active)]
        (when (empty? next-acts)
          (throw (not-found! "没有可撤回的后续节点" {:process-instance-id pid})))
        (move-to-activity! engine pid (first next-acts) act)
        ;; 迁移后重新生成的本节点任务指派人还原为原审批人
        (let [ts (.getTaskService engine)
              new-tasks (filter #(and (= pid (.getProcessInstanceId ^Task %))
                                      (= act (.getTaskDefinitionKey ^Task %)))
                                (.list (.createTaskQuery ts)))]
          (doseq [^Task nt new-tasks]
            (.setAssignee ts (.getId nt) (str user))))
        true))))


(defn- start-activity-id
  "历史中最早一次 startEvent 的活动 id, 无则 nil."
  [^ProcessEngine engine process-instance-id]
  (some-> (.createHistoricActivityInstanceQuery (.getHistoryService engine))
          (.processInstanceId process-instance-id)
          (.activityType "startEvent")
          (.orderByHistoricActivityInstanceStartTime)
          (.asc)
          .list first (.getActivityId)))


(defn- move-all-to-activity!
  "把若干活动节点一次性迁移到目标活动."
  [^ProcessEngine engine process-instance-id activity-ids target-id]
  (let [builder (.createChangeActivityStateBuilder (.getRuntimeService engine))]
    (.processInstanceId builder process-instance-id)
    (doseq [act activity-ids]
      (.moveActivityIdTo builder act target-id))
    (.changeState builder)))


(defn- check-withdraw-to-start!
  "撤回到起始节点的入口校验: 流程未结束且能找到起始节点."
  [process-instance-id active start-act]
  (when (empty? active)
    (throw (conflict! "流程已结束，无法撤回" {:process-instance-id process-instance-id})))
  (when-not start-act
    (throw (not-found! "找不到流程起始节点" {:process-instance-id process-instance-id})))
  start-act)


(defn withdraw-to-start!
  "发起人撤回到起始节点:把所有活动迁移回 startEvent,流程重新走线."
  [^ProcessEngine engine process-instance-id]
  (let [active (active-activity-ids-safe engine process-instance-id)
        start-act (check-withdraw-to-start!
                    process-instance-id active
                    (start-activity-id engine process-instance-id))]
    (move-all-to-activity! engine process-instance-id active start-act)
    true))


;; ── 可退回节点列表 ─────────────────────────────────────────────────────

(defn return-list
  "当前任务之前(按 BPMN 文档顺序)已至少完成过一次的同名用户任务节点列表,
   排除当前及之后节点,排除网关/开始.基于流程定义顺序而非时间戳,
   避免撤回/驳回造成的历史活动实例干扰."
  [^ProcessEngine engine task-id]
  (let [t (task-entity engine task-id)
        pid (.getProcessInstanceId t)
        cur-key (.getTaskDefinitionKey t)
        repo (.getRepositoryService engine)
        bpmn (.getBpmnModel repo (.getProcessDefinitionId t))
        proc (.getMainProcess bpmn)
        order (mapv (fn [^org.flowable.bpmn.model.UserTask ut]
                      [(.getId ut) (or (.getName ut) (.getId ut))])
                    (filter #(instance? org.flowable.bpmn.model.UserTask %)
                            (.getFlowElements ^org.flowable.bpmn.model.Process proc)))
        idx (or (first (keep-indexed (fn [i [id _]] (when (= id cur-key) i)) order))
                0)
        hs (.getHistoryService engine)
completed (set (map (fn [^HistoricActivityInstance h] (.getActivityId h))
                            (filter #(.getEndTime ^HistoricActivityInstance %)
                                    (.list (.processInstanceId
                                             (.createHistoricActivityInstanceQuery hs)
                                             pid)))))
        nodes (->> (take idx order)
                   (filter (fn [[id _]] (contains? completed id)))
                   (mapv (fn [[id name]] {:activity-id id :activity-name name})))]
    (if (seq nodes)
      nodes
      ;; 首节点(无前序已完成 userTask): 提供"发起人(退回起始)"选项
      [{:activity-id reject-to-start-marker
        :activity-name "发起人（退回起始）"}])))
