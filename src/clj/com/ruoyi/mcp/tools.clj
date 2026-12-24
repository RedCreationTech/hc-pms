(ns com.ruoyi.mcp.tools
  "HC-PMS 声明式 MCP 工具注册表与按权限动态裁剪执行引擎.

  安全原则:
  1. 工具清单 (tools/list) 按用户实时 RBAC 权限与令牌范围 (read_only / read_write) 裁剪,
     无权工具对 AI 客户端不可见;
  2. 工具调用 (tools/call) 再次执行 fail-closed 权限校验, 并复用 domain 层 rules/access!,
     自动继承项目成员隔离, 机密文档 403, 独立审批人分离与乐观锁校验."
  (:require
    [clojure.string :as str]
    [com.ruoyi.domain.business.bpm :as bpm]
    [com.ruoyi.domain.pms.closure :as pms-closure]
    [com.ruoyi.domain.pms.delivery :as pms-delivery]
    [com.ruoyi.domain.pms.external-catalog :as pms-ext]
    [com.ruoyi.domain.pms.finance :as pms-finance]
    [com.ruoyi.domain.pms.finance-time :as pms-time]
    [com.ruoyi.domain.pms.governance :as pms-governance]
    [com.ruoyi.domain.pms.planning :as pms-planning]
    [com.ruoyi.domain.pms.portfolio :as pms-portfolio]
    [com.ruoyi.domain.pms.service :as pms]
    [com.ruoyi.web.middleware.authz :as authz]
    [malli.core :as m]
    [malli.error :as me]
    [malli.json-schema :as json-schema]))


(defn scope-allows?
  "检查令牌权限范围是否允许当前工具模式."
  [scope-mode tool-mode]
  (case (or scope-mode "read_only")
    "read_write" (contains? #{:read :write} tool-mode)
    "read_only"  (= :read tool-mode)
    false))


(defn perm-allows?
  "检查实时身份是否满足工具所需 RBAC 权限."
  [actor perms]
  (cond
    (= :login perms) (boolean actor)
    (nil? perms) false
    :else (authz/permitted? actor perms)))


(defn tool-allowed?
  "工具是否对当前用户与令牌可见/可用."
  [actor scope-mode {:keys [perms mode]}]
  (and (perm-allows? actor perms)
       (scope-allows? scope-mode mode)))


(defn- pms-actor
  [pms-svc actor]
  (pms/actor pms-svc {:user-id (:user_id actor)
                      :user-name (:user_name actor)}))


(defn- current-version
  [pms-svc pa project-id]
  (:version (pms/project pms-svc pa project-id)))


(defn- compact-plan
  "裁剪计划读模型体积, 保留关键路径, 任务, 依赖, 资源冲突, EVM 与基线摘要."
  [plan]
  (-> (select-keys plan [:project_id :tasks :dependencies :resources :overallocations
                         :schedule :evm :baseline_variance :stage_progress :baselines])
      (update :tasks #(vec (take 100 %)))))


(defn- compact-governance
  "裁剪治理工作台体积, 保留章程, 预算对账, 追踪摘要, 干系人, 风险, 问题, 变更, Gate/DQ 与文档目录."
  [ws]
  (select-keys ws [:charters :charter_budget_baseline :requirements :trace_summary
                   :scope_coverage :stakeholders :raci_conflicts :risks :issues
                   :changes :gates :gate_progress :dqs :documents :meetings]))


(defn- compact-delivery
  "裁剪工程交付读模型, 保留请购, 冻结 BOM/齐套下钻, 采购分类, 订单匹配, 装配步骤, 试验, 发运, 出口与解冻."
  [ws]
  (select-keys ws [:material_requests :boms :kitting_summary :kitting_rollup
                   :procurements :procurement_summary :order_matches :order_match_summary
                   :export_requests :export_request_summary :unfreezes :unfreeze_summary
                   :handover_g7 :assemblies :tests :shipments :surveys :handovers
                   :site_tasks :service_cases]))


(def ^:private registry
  [{:name        "whoami" :title "查看当前身份" :module "identity" :risk :read
    :description "查看当前 MCP 令牌绑定的用户身份、角色、有效权限集合以及令牌授权范围 (read_only / read_write)。"
    :perms       :login
    :mode        :read
    :input       [:map]
    :handler     (fn [{:keys [scope-mode token-id auth-type]} actor _]
                   {:user_id     (:user_id actor)
                    :user_name   (:user_name actor)
                    :nick_name   (:nick_name actor)
                    :admin       (boolean (:admin? actor))
                    :roles       (mapv #(select-keys % [:role_id :role_key :role_name]) (:roles actor))
                    :permissions (vec (sort (:permissions actor)))
                    :auth_type   (name (or auth-type :pat))
                    :scope_mode  scope-mode
                    :token_id    token-id})}

   {:name        "pms_dashboard" :title "项目驾驶舱概览" :module "pms" :risk :read
    :description "获取当前用户授权范围内的 PMS 项目驾驶舱汇总指标（项目总数、进行中、已逾期、待立项草稿）。"
    :perms       "pms:project:list"
    :mode        :read
    :input       [:map]
    :handler     (fn [{:keys [pms-service]} actor _]
                   (pms/dashboard pms-service (pms-actor pms-service actor)))}

   {:name        "pms_list_projects" :title "分页查询项目台账" :module "pms" :risk :read
    :description "分页查询当前用户有权访问的项目台账，支持按关键字、状态或项目类型筛选。"
    :perms       "pms:project:list"
    :mode        :read
    :input       [:map
                  [:keyword {:optional true :description "按项目编号、名称、客户或合同号模糊搜索"} :string]
                  [:status {:optional true :description "项目状态筛选"}
                   [:enum "draft" "initiated" "planning" "execution" "paused" "closing" "closed" "cancelled"]]
                  [:project_type {:optional true :description "项目类型，如 equipment / line / service / rd"} :string]
                  [:page {:optional true :description "页码，默认 1"} [:int {:min 1}]]
                  [:size {:optional true :description "每页条数，1-50，默认 20"} [:int {:min 1 :max 50}]]]
    :handler     (fn [{:keys [pms-service]} actor args]
                   (let [pa (pms-actor pms-service actor)
                         q (cond-> {:page (or (:page args) 1) :size (or (:size args) 20)}
                             (seq (:keyword args)) (assoc :keyword (:keyword args))
                             (seq (:status args)) (assoc :status (:status args))
                             (seq (:project_type args)) (assoc :project_type (:project_type args)))]
                     (pms/projects pms-service pa q)))}

   {:name        "pms_get_project" :title "查询项目详情" :module "pms" :risk :read
    :description "获取指定项目的完整概况、结构节点（子项目/单机）以及项目团队成员列表。"
    :perms       "pms:project:query"
    :mode        :read
    :input       [:map [:project_id {:description "项目 UUID"} [:string {:min 1}]]]
    :handler     (fn [{:keys [pms-service]} actor {:keys [project_id]}]
                   (let [pa (pms-actor pms-service actor)]
                     {:project (pms/project pms-service pa project_id)
                      :nodes   (pms/nodes pms-service pa project_id)
                      :members (pms/members pms-service pa project_id)}))}

   {:name        "pms_executive_brief" :title "管理层经营全景简报" :module "pms" :risk :read
    :description "聚合项目驾驶舱、项目组合分布、进度与齐套对比及授权季度经营目标，面向管理层生成多维图表简报。"
    :perms       "pms:project:list"
    :mode        :read
    :input       [:map]
    :handler     (fn [{:keys [pms-service]} actor _]
                   (let [pa (pms-actor pms-service actor)
                         can-target? (or (:admin? actor)
                                         (contains? (:permissions actor) "pms:finance:query")
                                         (contains? (:permissions actor) "pms:dashboard:query"))
                         can-fin? (or (:admin? actor)
                                      (contains? (:permissions actor) "pms:finance:query"))]
                     {:dashboard (pms/dashboard pms-service pa)
                      :portfolio (pms-portfolio/portfolio pms-service pa)
                      :targets (when can-target? (pms-portfolio/targets pms-service pa))
                      :finance_visible (boolean can-fin?)
                      :generated_at (str (java.time.Instant/now))}))}

   {:name        "pms_portfolio" :title "项目组合看板" :module "pms" :risk :read
    :description "获取项目组合看板：查看授权范围内全部项目的进度、齐套率、试验结论、风险问题、关口与四算摘要。"
    :perms       "pms:project:list"
    :mode        :read
    :input       [:map]
    :handler     (fn [{:keys [pms-service]} actor _]
                   (pms-portfolio/portfolio pms-service (pms-actor pms-service actor)))}

   {:name        "pms_my_todo" :title "我的 PMS 待办" :module "pms" :risk :read
    :description "获取当前用户的 PMS 个人待办：待我审批事项、待升级确认、我负责的到期/逾期任务与问题以及交底/现场时限。"
    :perms       ["pms:project:list" "pms:project:query"]
    :mode        :read
    :input       [:map]
    :handler     (fn [{:keys [pms-service]} actor _]
                   (pms-portfolio/todo pms-service (pms-actor pms-service actor)))}

   {:name        "pms_global_search" :title "跨项目全局检索" :module "pms" :risk :read
    :description "跨项目按权限与密级全局检索项目、WBS 任务、URS 需求、风险、问题、交付对象与复盘经验。"
    :perms       ["pms:project:list" "pms:project:query"]
    :mode        :read
    :input       [:map
                  [:keyword {:description "搜索关键词"} [:string {:min 1 :max 100}]]
                  [:limit {:optional true :description "最多返回条数，1-50，默认 20"} [:int {:min 1 :max 50}]]]
    :handler     (fn [{:keys [pms-service]} actor {:keys [keyword limit]}]
                   (let [res (pms-portfolio/search pms-service (pms-actor pms-service actor) {:q keyword})]
                     (if (and limit (sequential? (:rows res)))
                       (update res :rows #(vec (take limit %)))
                       res)))}

   {:name        "pms_get_plan" :title "查询项目计划排程" :module "pms" :risk :read
    :description "获取指定项目的 WBS 任务拆解、前后置依赖、CPM 关键路径、资源超载预警、基线偏差与 EVM 挣值分析。"
    :perms       "pms:project:query"
    :mode        :read
    :input       [:map [:project_id {:description "项目 UUID"} [:string {:min 1}]]]
    :handler     (fn [{:keys [pms-service]} actor {:keys [project_id]}]
                   (compact-plan (pms-planning/read-plan pms-service (pms-actor pms-service actor) project_id)))}

   {:name        "pms_get_governance" :title "查询项目治理工作台" :module "pms" :risk :read
    :description "获取指定项目的治理工作台：章程与财务预算对账、URS 需求追踪覆盖率、干系人/RACI、风险、问题、变更、Gate 评审与文档目录。"
    :perms       "pms:project:query"
    :mode        :read
    :input       [:map [:project_id {:description "项目 UUID"} [:string {:min 1}]]]
    :handler     (fn [{:keys [pms-service]} actor {:keys [project_id]}]
                   (compact-governance (pms-governance/workspace pms-service (pms-actor pms-service actor) project_id)))}

   {:name        "pms_get_document_content" :title "读取受控文档正文" :module "pms" :risk :read
    :description "读取指定项目中某条受控文档的文本正文；机密文档需要 pms:doc:confidential 权限否则拒绝。"
    :perms       "pms:project:query"
    :mode        :read
    :input       [:map
                  [:project_id {:description "项目 UUID"} [:string {:min 1}]]
                  [:document_id {:description "文档记录 ID"} [:string {:min 1}]]]
    :handler     (fn [{:keys [pms-service]} actor {:keys [project_id document_id]}]
                   (pms-governance/document-content pms-service (pms-actor pms-service actor) project_id document_id))}

   {:name        "pms_get_delivery" :title "查询工程交付状态" :module "pms" :risk :read
    :description "获取指定项目的离散装备工程交付状态：物料请购、冻结 BOM 与齐套率/缺件、装配岛六步、SIT/FAT/SAT 试验、发运与工勘现场任务。"
    :perms       "pms:project:query"
    :mode        :read
    :input       [:map [:project_id {:description "项目 UUID"} [:string {:min 1}]]]
    :handler     (fn [{:keys [pms-service]} actor {:keys [project_id]}]
                   (compact-delivery (pms-delivery/workspace pms-service (pms-actor pms-service actor) project_id)))}

   {:name        "pms_get_finance" :title "查询项目财务四算" :module "pms" :risk :read
    :description "获取指定项目的成本四算（概算/预算/核算/决算）对比、毛利预测、承诺成本与变更损失；需 pms:finance:query 权限。"
    :perms       "pms:finance:query"
    :mode        :read
    :input       [:map [:project_id {:description "项目 UUID"} [:string {:min 1}]]]
    :handler     (fn [{:keys [pms-service]} actor {:keys [project_id]}]
                   (pms-finance/overview pms-service (pms-actor pms-service actor) project_id))}

   {:name        "pms_get_timesheets" :title "查询项目工时记录" :module "pms" :risk :read
    :description "获取指定项目的工时记录列表（普通成员仅返回本人及待本人审核工时）。"
    :perms       "pms:project:query"
    :mode        :read
    :input       [:map [:project_id {:description "项目 UUID"} [:string {:min 1}]]]
    :handler     (fn [{:keys [pms-service]} actor {:keys [project_id]}]
                   (pms-finance/times pms-service (pms-actor pms-service actor) project_id))}

   {:name        "pms_get_closure" :title "查询项目收尾检查" :module "pms" :risk :read
    :description "获取指定项目的收尾就绪检查、结项阻断条件、移交清单与复盘经验教训。"
    :perms       "pms:project:query"
    :mode        :read
    :input       [:map [:project_id {:description "项目 UUID"} [:string {:min 1}]]]
    :handler     (fn [{:keys [pms-service]} actor {:keys [project_id]}]
                   (pms-closure/overview pms-service (pms-actor pms-service actor) project_id))}

   {:name        "pms_quarterly_targets" :title "季度经营目标看板" :module "pms" :risk :read
    :description "获取公司季度经营目标达成看板（收入、毛利、结项数、准时率及目标达标统计）。"
    :perms       ["pms:finance:query" "pms:dashboard:query"]
    :mode        :read
    :input       [:map]
    :handler     (fn [{:keys [pms-service]} actor _]
                   (pms-portfolio/targets pms-service (pms-actor pms-service actor)))}

   {:name        "pms_external_interfaces" :title "外部系统接口清单" :module "pms" :risk :read
    :description "获取 ERP、PLM、MES、SRM、CRM、OA 等外部企业系统接口就绪清单与依赖状态分布。"
    :perms       "pms:project:list"
    :mode        :read
    :input       [:map]
    :handler     (fn [{:keys [pms-service]} actor _]
                   (pms-ext/catalog pms-service (pms-actor pms-service actor)))}

   {:name        "bpm_my_todo" :title "我的 BPM 审批待办" :module "bpm" :risk :read
    :description "获取当前用户在 Flowable 办公流程引擎中的待办审批任务列表。"
    :perms       :login
    :mode        :read
    :input       [:map
                  [:page {:optional true :description "页码，默认 1"} [:int {:min 1}]]
                  [:size {:optional true :description "每页条数，1-50，默认 20"} [:int {:min 1 :max 50}]]]
    :handler     (fn [{:keys [bpm-service]} actor args]
                   (if bpm-service
                     (bpm/todo-list-with-buttons bpm-service
                                                 {:user-id (:user_id actor) :user-name (:user_name actor)}
                                                 {:page (or (:page args) 1) :size (or (:size args) 20)})
                     {:rows [] :total 0}))}

   {:name        "pms_create_risk" :title "登记项目风险" :module "pms" :risk :write
    :description "为指定项目登记一条新风险（需 read_write 令牌、pms:project:edit 权限及项目可写成员资格）。"
    :perms       "pms:project:edit"
    :mode        :write
    :input       [:map
                  [:project_id {:description "项目 UUID"} [:string {:min 1}]]
                  [:title {:description "风险标题"} [:string {:min 1 :max 200}]]
                  [:probability {:description "发生概率 (1-5 整数)"} [:int {:min 1 :max 5}]]
                  [:impact {:description "影响程度 (1-5 整数)"} [:int {:min 1 :max 5}]]
                  [:mitigation {:description "缓解措施"} [:string {:min 1 :max 1000}]]
                  [:due_date {:description "目标应对日期 YYYY-MM-DD"} [:string {:min 10 :max 10}]]
                  [:owner_id {:optional true :description "责任人用户 ID，缺省为当前用户"} :int]]
    :handler     (fn [{:keys [pms-service]} actor {:keys [project_id title probability impact mitigation due_date owner_id]}]
                   (let [pa (pms-actor pms-service actor)
                         ver (current-version pms-service pa project_id)
                         body (cond-> {:version ver
                                       :title title
                                       :probability probability
                                       :impact impact
                                       :owner_id (or owner_id (:user_id actor))}
                                (seq mitigation) (assoc :mitigation mitigation)
                                (seq due_date) (assoc :due_date due_date))]
                     (pms-governance/command! pms-service pa project_id :risks :create nil body)))}

   {:name        "pms_create_issue" :title "登记项目问题" :module "pms" :risk :write
    :description "为指定项目登记一条新问题（需 read_write 令牌、pms:project:edit 权限及项目可写成员资格）。"
    :perms       "pms:project:edit"
    :mode        :write
    :input       [:map
                  [:project_id {:description "项目 UUID"} [:string {:min 1}]]
                  [:title {:description "问题标题"} [:string {:min 1 :max 200}]]
                  [:severity {:optional true :description "严重等级：blocker / major / minor，默认 major"}
                   [:enum "blocker" "major" "minor"]]
                  [:due_date {:optional true :description "计划解决日期 YYYY-MM-DD"} :string]
                  [:owner_id {:optional true :description "责任人用户 ID，缺省为当前用户"} :int]]
    :handler     (fn [{:keys [pms-service]} actor {:keys [project_id title severity due_date owner_id]}]
                   (let [pa (pms-actor pms-service actor)
                         ver (current-version pms-service pa project_id)
                         body (cond-> {:version ver
                                       :title title
                                       :severity (or severity "major")
                                       :owner_id (or owner_id (:user_id actor))}
                                (seq due_date) (assoc :due_date due_date))]
                     (pms-governance/command! pms-service pa project_id :issues :create nil body)))}

   {:name        "pms_log_timesheet" :title "填报实际工时" :module "pms" :risk :write
    :description "为指定项目的 WBS 任务填报实际工时并提交独立审核（需 read_write 令牌与 pms:project:edit 权限，受封期与每日 24 小时上限校验）。"
    :perms       "pms:project:edit"
    :mode        :write
    :input       [:map
                  [:project_id {:description "项目 UUID"} [:string {:min 1}]]
                  [:task_id {:description "WBS 任务 UUID"} [:string {:min 1}]]
                  [:work_date {:description "工作日期 YYYY-MM-DD"} [:string {:min 10 :max 10}]]
                  [:hours {:description "工时小时数 (0.5 - 24)"} [:or :int :double]]
                  [:reviewer_id {:description "独立审核人用户 ID（不可与填报人相同）"} :int]
                  [:note {:optional true :description "工作内容说明"} :string]]
    :handler     (fn [{:keys [pms-service]} actor {:keys [project_id task_id work_date hours reviewer_id note]}]
                   (let [pa (pms-actor pms-service actor)
                         ver (current-version pms-service pa project_id)
                         body (cond-> {:version ver
                                       :task_id task_id
                                       :work_date work_date
                                       :hours hours
                                       :reviewer_id reviewer_id}
                                (seq note) (assoc :note note))]
                     (pms-time/submit! pms-service pa project_id body)))}

   {:name        "pms_batch_create_plan" :title "批量生成多级项目计划" :module "pms" :risk :write
    :description "为指定项目批量创建 1-5 级 WBS 树状计划（含汇总计划、任务、里程碑）及无环前置依赖，支持按目标完工日自动倒排（需 read_write 令牌、pms:project:edit 权限及工作台二次确认）。"
    :perms       "pms:project:edit"
    :mode        :write
    :input       [:map
                  [:project_id {:description "项目 UUID"} [:string {:min 1}]]
                  [:tasks {:description "任务列表（先父后子或带 parent_code），task_type 为 summary/task/milestone"}
                   [:vector {:min 1 :max 200}
                    [:map
                     [:wbs_code [:string {:min 1 :max 64}]]
                     [:name [:string {:min 1 :max 200}]]
                     [:task_type [:enum "summary" "task" "milestone"]]
                     [:parent_code {:optional true} [:maybe :string]]
                     [:duration_days {:optional true} :int]
                     [:start_date {:optional true} [:maybe :string]]
                     [:stage_code {:optional true} [:maybe :string]]
                     [:description {:optional true} [:maybe :string]]]]]
                  [:dependencies {:optional true :description "前置依赖列表（仅连接非汇总节点）"}
                   [:vector
                    [:map
                     [:predecessor_code :string]
                     [:successor_code :string]
                     [:dependency_type {:optional true} [:enum "FS" "SS" "FF" "SF"]]
                     [:lag_days {:optional true} :int]]]]
                  [:target_end_date {:optional true :description "可选目标完工日期 YYYY-MM-DD（自动倒排）"} [:maybe :string]]
                  [:reason {:optional true :description "生成说明"} [:maybe :string]]]
    :handler     (fn [{:keys [pms-service]} actor {:keys [project_id tasks dependencies target_end_date reason]}]
                   (let [pa (pms-actor pms-service actor)
                         ver (current-version pms-service pa project_id)
                         body (cond-> {:version ver
                                       :tasks (vec tasks)
                                       :dependencies (vec (or dependencies []))
                                       :source_type "ai_draft"}
                                (seq target_end_date) (assoc :target_end_date target_end_date)
                                (seq reason) (assoc :reason reason))]
                     (pms-planning/batch-create-plan! pms-service pa project_id body)))}])


(def ^:private registry-by-name
  (into {} (map (juxt :name identity) registry)))


(defn- mcp-tool-descriptor
  [{:keys [name description input mode]}]
  {:name        name
   :description description
   :inputSchema (json-schema/transform input)
   :annotations {:readOnlyHint (= :read mode)
                 :destructiveHint false}})


(defn find-tool
  "按工具标识查找注册表定义."
  [tool-name]
  (get registry-by-name (str tool-name)))


(defn write-tool?
  "判断工具是否属于写操作 (用于工作台二次确认)."
  [tool]
  (= :write (:mode tool)))


(defn- ui-tool-descriptor
  [{:keys [name title module risk perms mode description input]}]
  {:name name
   :title (or title name)
   :module (or module "pms")
   :risk (clojure.core/name (or risk (if (= :write mode) :write :read)))
   :perms (if (= :login perms) nil perms)
   :mode (clojure.core/name mode)
   :description description
   :inputSchema (json-schema/transform input)})


(defn- openai-tool-descriptor
  [{:keys [name description input]}]
  {:type "function"
   :function {:name name
              :description description
              :parameters (json-schema/transform input)}})


(defn visible-tools
  "返回对当前用户与令牌范围可见的 MCP 工具描述符列表."
  [actor scope-mode]
  (->> registry
       (filter #(tool-allowed? actor scope-mode %))
       (mapv mcp-tool-descriptor)))


(defn ui-visible-tools
  "返回供前端能力目录与工作台抽屉展示的工具清单."
  [actor scope-mode]
  (->> registry
       (filter #(tool-allowed? actor scope-mode %))
       (mapv ui-tool-descriptor)))


(defn openai-visible-tools
  "返回供 OpenAI 兼容 function calling 使用的工具定义."
  [actor scope-mode]
  (->> registry
       (filter #(tool-allowed? actor scope-mode %))
       (mapv openai-tool-descriptor)))


(defn- keywordize-args
  [args]
  (if (map? args)
    (into {} (map (fn [[k v]] [(if (keyword? k) k (keyword (str k))) v]) args))
    {}))


(defn invoke-tool
  "执行 MCP 工具调用 (fail-closed): 校验存在性, 权限, 令牌范围与 Malli 入参, 并捕获业务异常."
  [ctx actor scope-mode tool-name raw-args]
  (let [tool (get registry-by-name (str tool-name))
        args (keywordize-args raw-args)]
    (cond
      (nil? tool)
      {:ok? false :code :not-found :message (str "未知的 MCP 工具: " tool-name)}

      (not (perm-allows? actor (:perms tool)))
      {:ok? false :code :forbidden :message (str "无权调用工具 " tool-name "（缺少对应功能权限）")}

      (not (scope-allows? scope-mode (:mode tool)))
      {:ok? false :code :forbidden :message (str "当前令牌范围为 " scope-mode "，不允许执行写入类工具 " tool-name)}

      (not (m/validate (:input tool) args))
      {:ok? false :code :invalid-params
       :message (str "参数校验失败: " (pr-str (me/humanize (m/explain (:input tool) args))))}

      :else
      (try
        {:ok? true
         :data ((:handler tool) (assoc ctx :scope-mode scope-mode) actor args)}
        (catch clojure.lang.ExceptionInfo e
          (if (or (:pms-error (ex-data e)) (:token-error (ex-data e)))
            {:ok? false
             :code (if (= 403 (:status (ex-data e))) :forbidden :domain-error)
             :status (:status (ex-data e))
             :message (.getMessage e)}
            (throw e)))))))
