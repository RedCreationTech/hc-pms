(ns com.ruoyi.domain.pms.planning
  "计划工作台对外应用服务及其他PMS模块的集成入口."
  (:require
    [clojure.string :as str]
    [com.ruoyi.domain.pms.governance.quality :as quality]
    [com.ruoyi.domain.pms.governance.store :as governance]
    [com.ruoyi.domain.pms.kernel :as kernel]
    [com.ruoyi.ai.plan-generator :as ai-plan]
    [com.ruoyi.domain.pms.planning.baseline :as baseline]
    [com.ruoyi.domain.pms.planning.builder :as builder]
    [com.ruoyi.domain.pms.planning.capacity :as capacity]
    [com.ruoyi.domain.pms.planning.earned-value :as ev]
    [com.ruoyi.domain.pms.planning.network :as network]
    [com.ruoyi.domain.pms.planning.progress :as progress]
    [com.ruoyi.domain.pms.planning.resources :as resources]
    [com.ruoyi.domain.pms.planning.schedule :as schedule]
    [com.ruoyi.domain.pms.planning.store :as store]
    [com.ruoyi.domain.pms.planning.tasks :as tasks]
    [com.ruoyi.domain.pms.rules :as rules]
    [com.ruoyi.domain.pms.scan :as scan]
    [com.ruoyi.domain.pms.scope :as scope]))


(defn read-plan
  "读取项目计划,排程,容量冲突,实际反馈及基线列表."
  [svc actor id]
  (kernel/read! svc actor id "pms:project:query"
                (fn [q project]
                  (let [plan (store/plan q project) snapshot (store/snapshot q project)
                        baselines (store/rows q project :planning/baselines)
                        current (first (filter #(= (:revision plan) (:plan_revision %)) baselines))
                        bvar (baseline/variance q project baselines snapshot)
                        raw-tasks (store/rows q project :planning/tasks)
                        paused (quality/paused-node-ids q project)
                        traces (governance/records q project "trace")
                        charter (->> (governance/records q project "charter")
                                     (filter #(= "approved" (:status %)))
                                     (sort-by :revision)
                                     last)
                        requirements (->> (governance/records q project "requirement")
                                          governance/latest
                                          (filterv #(not= "discarded" (:status %))))
                        traces-by-task (group-by :target_id (filterv #(= "task" (:target_kind %)) traces))
                        sched-by-id (into {} (map (juxt :task_id identity) (get-in snapshot [:schedule :tasks])))
                        raw-by-id (into {} (map (juxt :task_id identity) raw-tasks))
                        deps-by-succ (group-by :successor_id (:dependencies snapshot))
                        tree-meta (progress/tree-rollup raw-tasks)
                        main-editor? (tasks/main-plan-editor? q actor project)
                        nodes (vec (q :pms/nodes {:project_id (:project_id project)}))
                        plan-conflicts (network/conflicts raw-tasks (:schedule snapshot) nodes)
                        conflicts-by-subplan (frequencies (keep :subplan_id plan-conflicts))
                        tasks (mapv (fn [t]
                                      (let [tid (:task_id t)
                                            sched (get sched-by-id tid)
                                            meta (get tree-meta tid)
                                            level (or (:wbs_level meta) 1)
                                            sp (tasks/enclosing-subplan raw-by-id t false)
                                            sp-self (when (= 1 (or (:subplan_flag t) 0)) t)
                                            sp-owned? (boolean (and sp (= (:user_id actor) (:subplan_owner_id sp))))
                                            can-edit? (boolean (or main-editor? sp-owned?))
                                            can-add-child? (boolean (and (= "summary" (:task_type t))
                                                                         (or main-editor?
                                                                             sp-owned?
                                                                             (and sp-self (= (:user_id actor) (:subplan_owner_id sp-self))))))
                                            mode (or (not-empty (:data_source_mode t)) "manual_report")
                                            can-feedback? (boolean (and (not= "summary" (:task_type t))
                                                                        (not= "erp_kitting" mode)
                                                                        (or main-editor?
                                                                            sp-owned?
                                                                            (and sp (= (:user_id actor) (:owner_id t))))))
                                            preds (mapv (fn [d]
                                                          (let [pt (get raw-by-id (:predecessor_id d))]
                                                            {:dependency_id (:dependency_id d)
                                                             :predecessor_id (:predecessor_id d)
                                                             :wbs_code (:wbs_code pt)
                                                             :name (:name pt)
                                                             :dependency_type (:dependency_type d)
                                                             :lag_days (:lag_days d)}))
                                                        (get deps-by-succ tid))
                                            scoped (tasks/scope-read-model traces-by-task
                                                                           (assoc t :node_paused (boolean (some->> (progress/task-node raw-tasks t) (contains? paused)))))]
                                        (merge scoped
                                               (get (:by-task bvar) tid {})
                                               {:planned_start (or (:start_date sched) (:start_date t))
                                                :planned_end (or (:end_date sched) (:start_date t))
                                                :total_float (:total_float sched)
                                                :critical (boolean (:critical sched))
                                                :wbs_level level
                                                :child_count (or (:child_count meta) 0)
                                                :rollup_percent (or (:rollup_percent meta) (or (:percent_complete t) 0))
                                                :rollup_status (or (:rollup_status meta) (or (:status t) "todo"))
                                                :plan_level_label (progress/plan-level-label (:task_type t) level)
                                                :data_source_mode mode
                                                :enclosing_subplan_id (:task_id sp)
                                                :enclosing_subplan_name (:name sp)
                                                :enclosing_subplan_owner_id (:subplan_owner_id sp)
                                                :can_edit can-edit?
                                                :can_add_child can-add-child?
                                                :can_feedback can-feedback?
                                                :predecessors preds})))
                                    raw-tasks)
                        subplans (->> tasks
                                      (filter #(= 1 (or (:subplan_flag %) 0)))
                                      (mapv (fn [sp]
                                              {:task_id (:task_id sp)
                                               :wbs_code (:wbs_code sp)
                                               :name (:name sp)
                                               :subplan_owner_id (:subplan_owner_id sp)
                                               :subplan_owner_name (:subplan_owner_name sp)
                                               :window_end_date (:window_end_date sp)
                                               :data_source_mode (:data_source_mode sp)
                                               :planned_start (:planned_start sp)
                                               :planned_end (:planned_end sp)
                                               :rollup_percent (:rollup_percent sp)
                                               :rollup_status (:rollup_status sp)
                                               :child_count (:child_count sp)
                                               :conflict_count (or (get conflicts-by-subplan (:task_id sp)) 0)
                                               :can_manage (boolean (or main-editor? (= (:user_id actor) (:subplan_owner_id sp))))})))
                        stages (network/effective-stages q project)
                        rollup (assoc (progress/rollup tasks nodes stages) :source (network/stage-weight-source q project))
                        gate-count (count (governance/records q project "gate-template"))
                        unpublished-count (if-not (get-in bvar [:summary :available])
                                            (count raw-tasks)
                                            (count (filter #(contains? #{"added" "behind" "ahead"} (:baseline_state %)) tasks)))
                        plan-summary {:plan_count (count (filter #(= "summary" (:task_type %)) raw-tasks))
                                      :task_count (count (filter #(= "task" (:task_type %)) raw-tasks))
                                      :milestone_count (count (filter #(= "milestone" (:task_type %)) raw-tasks))
                                      :gate_count gate-count
                                      :unpublished_count unpublished-count
                                      :total_count (count raw-tasks)
                                      :overall_percent (:overall_percent rollup)}
                        today (str (java.time.LocalDate/now))
                        entries (q :finance/times {:project_id (:project_id project)})
                        evm (ev/earned-value raw-tasks (:schedule snapshot) (:calendar snapshot) entries nodes today)
                        gov-actions (governance/records q project "action")
                        variances (-> (ev/performance-variances evm)
                                      (ev/variance-coverage gov-actions))
                        overloads (capacity/overloads q project snapshot)]
                    (merge snapshot
                           {:tasks tasks :nodes nodes :stages (or stages []) :plan_summary plan-summary
                            :subplans subplans :is_main_plan_editor (boolean main-editor?)
                            :stage_weight_source (network/stage-weight-source q project)
                            :stage_weights (first (governance/records q project "stage-weights"))
                            :node_pauses (governance/records q project "node-pause")
                            :paused_node_ids (vec paused)
                            :scope_coverage (tasks/scope-coverage raw-tasks traces)
                            :scope_statement_review
                            (scope/review raw-tasks requirements traces-by-task
                                          (scope/statements (:scope_exclusions charter))
                                          (scope/statements (:acceptance_criteria charter)))
                            :baseline_variance (:summary bvar)
                            :progress_rollup rollup
                            :plan_conflicts plan-conflicts
                            :earned_value evm :performance_variances variances
                            :variance_closure (ev/variance-closure-summary variances gov-actions)
                            :progress_history (->> (governance/records q project "progress-snapshot") (sort-by :snapshot_date) vec)
                            :reschedules (governance/records q project "reschedule")
                            :reminders (filterv #(= "open" (:status %)) (governance/records q project "reminder"))
                            :project_version (:version project) :plan_revision (:revision plan)
                            :plan_status (or (:status current) "draft") :baselines baselines
                            :feedback (store/rows q project :planning/feedback)
                            :approved_changes (->> (governance/records q project "change") governance/latest
                                                   (filter #(= "approved" (:status %)))
                                                   (mapv #(select-keys % [:id :title])))
                            :current_user_id (:user_id actor) :overallocations overloads
                            :overload_summary (capacity/overload-summary overloads)
                            :allocation_coverage (capacity/allocation-coverage raw-tasks (:allocations snapshot))
                            :skill_match
                            (capacity/skill-match
                              (mapv #(assoc % :required_skills
                                            (->> (str/split (str (or (:required_skills %) "")) #",")
                                                 (map str/trim) (remove str/blank?) vec))
                                    raw-tasks)
                              (:resources snapshot) (:allocations snapshot))
                            :critical_path_staffing (capacity/critical-path-staffing raw-tasks (:allocations snapshot)
                                                                                     (get-in snapshot [:schedule :critical_path]))
                            :resource_load_leveling (capacity/resource-load-leveling (get-in snapshot [:schedule :tasks])
                                                                                     (:allocations snapshot))
                            :capacity_utilization (capacity/capacity-utilization (get-in snapshot [:schedule :tasks])
                                                                                 (:resources snapshot) (:capacities snapshot) (:allocations snapshot))
                            :resource_type_mix (capacity/resource-type-mix (get-in snapshot [:schedule :tasks])
                                                                           (:resources snapshot) (:allocations snapshot))
                            :schedule_sensitivity (schedule/float-sensitivity (:schedule snapshot) raw-tasks)
                            :schedule_tightness (schedule/float-tightness (:schedule snapshot))
                            :schedule_connectivity (schedule/network-connectivity raw-tasks (:dependencies snapshot))
                            :dependency_type_mix (schedule/dependency-type-mix (:dependencies snapshot))
                            :duration_granularity (schedule/duration-granularity raw-tasks)
                            :wbs_hierarchy (schedule/wbs-hierarchy raw-tasks)})))))


(defn read-baseline
  "读取不可变的已提交计划快照."
  [svc actor id baseline-id]
  (kernel/read! svc actor id "pms:project:query" #(baseline/record! %1 %2 baseline-id)))


(defn baseline-diff
  "返回指定基线与当前计划设计的差异."
  [svc actor id baseline-id]
  (kernel/read! svc actor id "pms:project:query" #(baseline/differences %1 %2 baseline-id)))


(defn project-dates-changing!
  "项目日期更改时锁定待审批设计并创建新计划修订,供项目服务事务调用."
  [q project]
  (when (q :planning/plan {:project_id (:project_id project)})
    (store/editable! q project)
    (store/changed! q project)))


(def create-task-record!
  "调用方事务内建立任务并递增计划修订."
  tasks/create-record!)


(def execution-ready!
  "检查当前设计存在内容一致的已批准基线."
  baseline/execution-ready!)


(def create-task!
  "创建WBS任务."
  tasks/create!)


(def update-task!
  "更新任务设计."
  tasks/update!)


(def delete-task!
  "删除未使用任务."
  tasks/delete!)


(def create-dependency!
  "添加并验证任务依赖."
  tasks/dependency!)


(def delete-dependency!
  "移除任务依赖."
  tasks/delete-dependency!)


(def task-feedback!
  "反馈任务实际进度."
  tasks/feedback!)


(def update-calendar!
  "修改项目工作日历."
  resources/calendar!)


(def create-resource!
  "创建项目资源档案."
  resources/create!)


(def update-resource!
  "修改资源日容量."
  resources/update!)


(def delete-resource!
  "删除未使用资源."
  resources/delete!)


(def set-capacity!
  "维护资源单日容量."
  resources/capacity!)


(def create-allocation!
  "添加任务资源分配."
  resources/allocate!)


(def delete-allocation!
  "移除任务资源分配."
  resources/delete-allocation!)


(def submit-plan!
  "提交并冻结待审计划快照."
  baseline/submit!)


(def review-plan!
  "独立审批计划基线."
  baseline/review!)


(def derive-network!
  "从模板阶段派生子项目/单机计划 (B03)."
  network/derive!)


(def reschedule-node!
  "重排节点下未开始任务, 保留原基线 (H04)."
  network/reschedule!)


(def set-stage-weights!
  "项目级阶段权重覆盖 (B02)."
  network/set-stage-weights!)


(def batch-create-plan!
  "批量构建多级 WBS 计划树与依赖 (AI 草案落库/外部调用)."
  builder/batch-create-plan!)


(def clone-plan!
  "从标杆项目复制多级计划树并按日期平移/倒排."
  builder/clone-plan!)


(def batch-action-tasks!
  "对选定任务执行批量暂停/取消/重启/改负责人."
  builder/batch-action-tasks!)


(defn ai-plan-draft!
  "生成只读 AI 多级计划草案 (供渐进式预览与人工确认写入)."
  [svc actor id body]
  (ai-plan/generate-plan-draft! svc actor id body))


(defn snapshot-now!
  "手动生成当日进度快照与逾期提醒 (与定时扫描同一实现), 须具备项目编辑权限与项目读取范围."
  [svc actor id body]
  (rules/object! body [:version :date])
  (kernel/read! svc actor id "pms:project:edit" (fn [_ _] nil))
  (scan/scan-project! svc actor id (or (some-> (:date body) (rules/date! "快照日期")) (str (java.time.LocalDate/now)))))
