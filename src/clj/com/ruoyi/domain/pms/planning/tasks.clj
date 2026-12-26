(ns com.ruoyi.domain.pms.planning.tasks
  "WBS任务,依赖图与实际进度反馈的项目内操作."
  (:require
    [clojure.string :as str]
    [com.ruoyi.domain.pms.delivery.store :as delivery]
    [com.ruoyi.domain.pms.governance.quality :as quality]
    [com.ruoyi.domain.pms.governance.store :as governance]
    [com.ruoyi.domain.pms.kernel :as kernel]
    [com.ruoyi.domain.pms.planning.progress :as progress]
    [com.ruoyi.domain.pms.planning.schedule :as schedule]
    [com.ruoyi.domain.pms.planning.store :as store]
    [com.ruoyi.domain.pms.read-model :as rm]
    [com.ruoyi.domain.pms.rules :as rules]))


(def fields
  "客户端允许维护的任务设计字段."
  [:version :parent_id :wbs_code :name :task_type :duration_days :owner_id :start_date :description :node_id :stage_code :required_skills
   :subplan_flag :subplan_owner_id :data_source_mode :external_work_order :window_end_date])

(def data-source-modes
  "任务数据驱动模式受控枚举."
  #{"manual_report" "plm_release" "erp_kitting" "erp_wo_receipt"})

(defn- subplan-flag?
  "判定任务是否为独立子计划容器."
  [task]
  (= 1 (or (:subplan_flag task) 0)))

(defn enclosing-subplan
  "沿 parent_id 向上查找最近的子计划容器; include-self? 为真时若自身是子计划容器则返回自身."
  [by-id task include-self?]
  (loop [cur (if include-self? task (get by-id (:parent_id task)))
         depth 0]
    (cond (nil? cur) nil
          (> depth 40) nil
          (subplan-flag? cur) cur
          :else (recur (get by-id (:parent_id cur)) (inc depth)))))

(defn- has-perm?
  [actor perm]
  (or (:admin? actor)
      (contains? (:permissions actor) "*:*:*")
      (contains? (:permissions actor) perm)))

(defn main-plan-editor?
  "判断当前操作者是否具备全项目主计划编辑权限."
  [q actor project]
  (let [uid (:user_id actor)
        member (rules/active-member q actor project)]
    (and (has-perm? actor "pms:project:edit")
         (or (:admin? actor)
             (= uid (:manager_id project))
             (contains? #{"manager" "editor"} (:role member))))))

(defn- normalize-subplan-flag!
  [type raw]
  (let [flag (cond (or (nil? raw) (false? raw) (= 0 raw) (= "0" raw)) 0
                   (or (true? raw) (= 1 raw) (= "1" raw)) 1
                   :else (rules/fail! 400 "subplan_flag 必须是 0/1 或布尔值"))]
    (when (and (= 1 flag) (not= "summary" type))
      (rules/fail! 400 "只有汇总任务 (summary) 可以标记为独立子计划容器"))
    flag))

(defn- normalize-data-source!
  [raw]
  (let [mode (or (not-empty raw) "manual_report")]
    (when-not (contains? data-source-modes mode)
      (rules/fail! 400 "data_source_mode 必须为 manual_report/plm_release/erp_kitting/erp_wo_receipt"))
    mode))


(defn- node!
  "任务可映射到同项目的结构节点 (主/子/单机计划), 留空表示主计划层."
  [q project node-id]
  (when (and (some? node-id) (not= "" node-id))
    (when-not (and (string? node-id) (q :pms/node {:project_id (:project_id project) :node_id node-id}))
      (rules/fail! 400 "结构节点不存在或不属于当前项目"))
    node-id))


(defn- parent!
  "要求WBS父级是同项目汇总任务,检查循环和层级上限."
  [q project task-id parent-id]
  (loop [id parent-id depth 0]
    (when id
      (when (= id task-id) (rules/fail! 409 "WBS父子关系不能形成循环"))
      (when (> depth 30) (rules/fail! 400 "WBS层级不能超过 30 层"))
      (let [parent (store/task! q project id)]
        (when-not (= "summary" (:task_type parent))
          (rules/fail! 400 "父任务必须是汇总任务"))
        (recur (:parent_id parent) (inc depth))))))


(defn- task-duration-gate!
  "工期按类型取值域校验: task 1..3650, summary/milestone 0..0."
  [type duration]
  (store/integer! duration "计划工期" (if (= type "task") 1 0) (if (= type "task") 3650 0)))


(defn- required-skills!
  "任务可选声明所需技能 (数组或逗号/空白分隔文本), 归一为去空白去重小写并以逗号拼接存列; 未声明返回 nil."
  [body]
  (when (contains? body :required_skills)
    (let [raw (:required_skills body)
          items (cond (nil? raw) []
                      (string? raw) (str/split raw #"[,;\s]+")
                      (sequential? raw) raw
                      :else [(str raw)])
          skills (->> items
                      (keep (fn [item] (when (string? item) (str/trim item))))
                      (remove str/blank?)
                      (map str/lower-case)
                      distinct
                      vec)]
      (when (> (count skills) 20) (rules/fail! 400 "所需技能不得超过20项"))
      (when (some #(> (count %) 50) skills) (rules/fail! 400 "单个技能不得超过50字"))
      (not-empty (str/join "," skills)))))


(defn- task-row
  "组装任务设计行: 必填名称/说明/阶段编码与可选负责人/结构节点/子计划与数据源属性."
  [q project task-id body code start type duration]
  (let [subplan-flag (normalize-subplan-flag! type (:subplan_flag body))
        subplan-owner (when (:subplan_owner_id body)
                        (kernel/user! q project (:subplan_owner_id body) "子计划负责人"))
        window-end (when (and (some? (:window_end_date body)) (not= "" (:window_end_date body)))
                     (rules/date! (:window_end_date body) "子计划截止红线日期"))]
    {:task_id task-id :project_id (:project_id project) :parent_id (:parent_id body)
     :wbs_code code :name (rules/text! (:name body) "任务名称" 200 true)
     :task_type type :duration_days duration :start_date start
     :owner_id (when (:owner_id body) (kernel/user! q project (:owner_id body) "任务负责人"))
     :description (rules/text! (:description body) "任务说明" 2000 false)
     :node_id (node! q project (:node_id body))
     :stage_code (not-empty (rules/text! (:stage_code body) "阶段编码" 50 false))
     :required_skills (required-skills! body)
     :subplan_flag subplan-flag
     :subplan_owner_id subplan-owner
     :data_source_mode (normalize-data-source! (:data_source_mode body))
     :external_work_order (rules/text! (:external_work_order body) "外部工单号" 100 false)
     :window_end_date window-end
     :source_type (:source_type body) :source_id (:source_id body)}))


(defn- task-duration
  "工期缺省: 可执行任务默认 1 天, 汇总与里程碑默认 0 天."
  [type body]
  (or (:duration_days body) (if (= type "task") 1 0)))


(defn- check-task-shape!
  "任务类型/工期/开始日期与 WBS 编号唯一性校验."
  [existing task-id type duration start]
  (when-not (contains? #{"summary" "task" "milestone"} type) (rules/fail! 400 "无效任务类型"))
  (task-duration-gate! type duration)
  (when-not start (rules/fail! 400 "请填写任务或项目开始日期"))
  (when (and existing (not= task-id (:task_id existing))) (rules/fail! 409 "WBS编号已存在")))


(defn- task-input!
  "校验任务设计,必填开始日期,成员负责人和工期."
  [q project task-id body]
  (let [type (or (:task_type body) "task")
        duration (task-duration type body)
        code (rules/text! (:wbs_code body) "WBS编号" 64 true)
        existing (q :planning/task-code {:project_id (:project_id project) :wbs_code code})
        start (rules/date! (or (:start_date body) (:start_date project)) "任务开始日期")]
    (check-task-shape! existing task-id type duration start)
    (parent! q project task-id (:parent_id body))
    (task-row q project task-id body code start type duration)))


(defn create-record!
  "在调用方事务内创建真实任务并递增设计修订,供会议行动项复用."
  [q project actor fields]
  (store/editable! q project)
  (when (>= (count (store/rows q project :planning/tasks)) 1000)
    (rules/fail! 400 "当前项目任务数量已达到 1000 个上限"))
  (let [id (kernel/id)
        body (merge {:wbs_code (str "ACT-" (subs id 0 8)) :task_type "task" :duration_days 1} fields)
        task (task-input! q project id body)]
    (q :planning/create-task! task)
    (store/changed! q project)
    (store/task! q project id)))


(defn- assert-subplan-fields-unchanged!
  "子计划负责人无权修改子计划容器自身或委派/时间窗红线字段."
  [body old]
  (when (or (and (contains? body :subplan_flag)
                 (not= (normalize-subplan-flag! (or (:task_type old) (:task_type body) "task") (:subplan_flag body))
                       (or (:subplan_flag old) 0)))
            (and (contains? body :subplan_owner_id)
                 (not= (:subplan_owner_id body) (:subplan_owner_id old)))
            (and (contains? body :window_end_date)
                 (not= (not-empty (str (:window_end_date body))) (not-empty (str (:window_end_date old))))))
    (rules/fail! 403 "仅主项目经理可设置独立子计划容器、负责人或时间窗红线")))

(defn- subplan-mutate!
  "支持主计划编辑者或所辖子计划负责人执行写操作, 非授权子计划一律 403."
  ([svc actor id body event-type f]
   (subplan-mutate! svc actor id body event-type true f))
  ([svc actor id body event-type bump? f]
   (kernel/mutate! svc actor id ["pms:project:edit" "pms:project:query"] body event-type {:write? false}
                   (fn [q project]
                     (rules/editable! project)
                     (store/editable! q project)
                     (let [result (f q project (main-plan-editor? q actor project))]
                       (when bump? (store/changed! q project))
                       result)))))

(defn create!
  "创建项目WBS任务及事务审计 (主计划编辑者全项目可建; 子计划负责人仅可在所辖子计划内拆解)."
  [svc actor id body]
  (rules/object! body fields)
  (subplan-mutate! svc actor id body "plan.task.created" false
                   (fn [q project main?]
                     (when-not main?
                       (let [by-id (into {} (map (juxt :task_id identity) (store/rows q project :planning/tasks)))
                             parent (get by-id (:parent_id body))
                             sp (when parent (enclosing-subplan by-id parent true))]
                         (when-not (and sp (= (:user_id actor) (:subplan_owner_id sp)))
                           (rules/fail! 403 "仅主项目经理可维护主计划，子计划负责人仅可在所辖子计划内拆解任务"))
                         (assert-subplan-fields-unchanged! body {:subplan_flag 0 :subplan_owner_id nil :window_end_date nil})))
                     (create-record! q project actor (dissoc body :version)))))


(defn- type-change!
  "已有关联的任务不能被改为不兼容的汇总类型."
  [q project old task]
  (when (not= (:task_type old) (:task_type task))
    (let [id (:task_id task) tasks (store/rows q project :planning/tasks)
          dependencies (store/rows q project :planning/dependencies)
          allocations (store/rows q project :planning/allocations)]
      (when (or (some #(= id (:parent_id %)) tasks)
                (some #(or (= id (:predecessor_id %)) (= id (:successor_id %))) dependencies)
                (some #(= id (:task_id %)) allocations)
                (not= "todo" (:status old)))
        (rules/fail! 409 "任务已存在子任务,依赖,分配或实际进度,不能更改类型")))))


(defn update!
  "更新任务设计而不覆盖已上报的实际进度 (主计划编辑者全项目可改; 子计划负责人仅可改所辖子计划严格后代)."
  [svc actor id task-id body]
  (rules/object! body fields)
  (subplan-mutate! svc actor id body "plan.task.updated"
                   (fn [q project main?]
                     (let [old (store/task! q project task-id)
                           by-id (into {} (map (juxt :task_id identity) (store/rows q project :planning/tasks)))]
                       (when-not main?
                         (let [sp (enclosing-subplan by-id old false)
                               new-pid (if (contains? body :parent_id) (:parent_id body) (:parent_id old))
                               new-parent (get by-id new-pid)
                               new-sp (when new-parent (enclosing-subplan by-id new-parent true))]
                           (when-not (and sp (= (:user_id actor) (:subplan_owner_id sp))
                                          new-sp (= (:task_id sp) (:task_id new-sp)))
                             (rules/fail! 403 "仅主项目经理可修改主计划或子计划边界，子计划负责人仅可在所辖子计划内调整任务"))
                           (assert-subplan-fields-unchanged! body old)))
                       (let [task (task-input! q project task-id (merge old (dissoc body :version)))]
                         (type-change! q project old task)
                         (q :planning/update-task! task)
                         (store/task! q project task-id))))))


(defn delete!
  "只允许删除没有子任务,依赖,资源分配和反馈的未开始任务 (子计划负责人仅可删所辖子计划严格后代)."
  [svc actor id task-id body]
  (rules/object! body [:version])
  (subplan-mutate! svc actor id body "plan.task.deleted"
                   (fn [q project main?]
                     (let [task (store/task! q project task-id)
                           all-tasks (store/rows q project :planning/tasks)
                           by-id (into {} (map (juxt :task_id identity) all-tasks))
                           dependencies (store/rows q project :planning/dependencies)]
                       (when-not main?
                         (let [sp (enclosing-subplan by-id task false)]
                           (when-not (and sp (= (:user_id actor) (:subplan_owner_id sp)))
                             (rules/fail! 403 "仅主项目经理或该子计划负责人可删除此任务"))))
                       (when (or (= "meeting_action" (:source_type task))
                                 (governance/task-referenced? q project task-id)
                                 (delivery/task-referenced? q project task-id)
                                 (pos? (:total (q :planning/task-finance-references {:project_id id :task_id task-id})))
                                 (some #(= task-id (:parent_id %)) all-tasks)
                                 (some #(or (= task-id (:predecessor_id %)) (= task-id (:successor_id %))) dependencies)
                                 (some #(= task-id (:task_id %)) (store/rows q project :planning/allocations))
                                 (some #(= task-id (:task_id %)) (store/rows q project :planning/feedback))
                                 (not= "todo" (:status task)))
                         (rules/fail! 409 "请先处理任务子级和关联,已形成业务追踪或实际反馈的任务不得删除"))
                       (q :planning/delete-task! {:project_id id :task_id task-id})
                       {:task_id task-id :deleted true}))))


(defn dependency!
  "新增四类前置依赖,拒绝自依赖,跨项目,重复和依赖环."
  [svc actor id body]
  (rules/object! body [:version :predecessor_id :successor_id :dependency_type :lag_days])
  (store/mutation! svc actor id body "plan.dependency.created"
                   (fn [q project]
                     (let [pre (store/task! q project (:predecessor_id body))
                           suc (store/task! q project (:successor_id body))
                           dependency (assoc (dissoc body :version) :dependency_id (kernel/id) :project_id id
                                             :lag_days (store/integer! (or (:lag_days body) 0) "提前或滞后工作日" -3650 3650))
                           current (store/rows q project :planning/dependencies)]
                       (when (or (= (:task_id pre) (:task_id suc))
                                 (some #(= "summary" (:task_type %)) [pre suc]))
                         (rules/fail! 400 "依赖必须连接两个不同的非汇总任务"))
                       (when-not (contains? #{"FS" "SS" "FF" "SF"} (:dependency_type body))
                         (rules/fail! 400 "依赖类型必须为 FS,SS,FF 或 SF"))
                       (when (some #(= (select-keys % [:predecessor_id :successor_id])
                                       (select-keys body [:predecessor_id :successor_id])) current)
                         (rules/fail! 409 "这两个任务之间已存在依赖"))
                       (schedule/topological-order (filterv #(not= "summary" (:task_type %))
                                                            (store/rows q project :planning/tasks))
                                                   (conj current dependency))
                       (q :planning/create-dependency! dependency)
                       dependency))))


(defn delete-dependency!
  "移除当前项目的一条依赖边."
  [svc actor id dependency-id body]
  (rules/object! body [:version])
  (store/mutation! svc actor id body "plan.dependency.deleted"
                   (fn [q project]
                     (when-not (some #(= dependency-id (:dependency_id %)) (store/rows q project :planning/dependencies))
                       (rules/fail! 404 "任务依赖不存在或不属于当前项目"))
                     (q :planning/delete-dependency! {:project_id id :dependency_id dependency-id})
                     {:dependency_id dependency-id :deleted true})))


(defn- check-feedback-dates!
  "日期不变量: 不得晚于今天, 完成日期仅完成状态可填且不得早于开始 (按原顺序逐条判定)."
  [today status actual-start actual-end]
  (when (and actual-start (pos? (compare actual-start today))) (rules/fail! 400 "实际开始日期不能晚于今天"))
  (when (and actual-end (pos? (compare actual-end today))) (rules/fail! 400 "实际完成日期不能晚于今天"))
  (when (and actual-end (not= "done" status)) (rules/fail! 400 "只有完成状态可以填写实际完成日期"))
  (when (and actual-start actual-end (neg? (compare actual-end actual-start)))
    (rules/fail! 400 "实际完成日期不能早于实际开始日期")))


(defn- feedback-dates!
  "解析并校验实际开始/完成日期: 开始日缺省回退已有值或执行态当天; 通过日期不变量后, 完成状态的完成日缺省补已有值或当天. 返回 [actual-start actual-end]."
  [body task status today]
  (let [actual-start (or (some-> (:actual_start body) (rules/date! "实际开始日期"))
                         (:actual_start task)
                         (when (contains? #{"in_progress" "blocked" "done"} status) today))
        actual-end (some-> (:actual_end body) (rules/date! "实际完成日期"))]
    (check-feedback-dates! today status actual-start actual-end)
    [actual-start (if (= "done" status) (or actual-end (:actual_end task) today) (:actual_end task))]))


(defn- progress-regressed?
  "实际进度低于已确认进度, 或已确认完成的任务被改为非完成."
  [task status percent]
  (or (< percent (:percent_complete task))
      (and (= "done" (:status task)) (not= status "done"))))


(defn- completion-problem?
  "完成状态与百分比/剩余工期不一致: 完成态却非 100% 且 0, 或非完成态已达 100%."
  [status percent remaining]
  (or (and (= status "done") (not (and (= 100 percent) (zero? remaining))))
      (and (not= status "done") (= 100 percent))))


(defn- feedback-progress-guard!
  "进度反馈一致性门: 仅执行状态可反馈, 实际进度不可回退, 完成状态必须 100% 且剩余工期为 0."
  [task status percent remaining]
  (when-not (contains? #{"in_progress" "blocked" "done"} status) (rules/fail! 400 "无效任务状态"))
  (when (progress-regressed? task status percent) (rules/fail! 409 "已确认的实际进度不可回退"))
  (when (completion-problem? status percent remaining) (rules/fail! 400 "完成状态必须为 100% 且剩余工期为 0")))


(defn feedback!
  "执行期间记录实际进度,完成任务不可回退,不修改计划设计修订.
   支持主计划编辑者、所辖子计划负责人或子计划内责任人报工; ERP齐套节点禁止手工报工."
  [svc actor id task-id body]
  (rules/object! body [:version :status :percent_complete :remaining_days :comment :actual_start :actual_end])
  (kernel/mutate! svc actor id ["pms:project:edit" "pms:project:query"] body "plan.task.feedback" {:write? false}
                  (fn [q project]
                    (when-not (= "execution" (:status project)) (rules/fail! 409 "仅执行阶段可以反馈任务进度"))
                    (let [task (store/task! q project task-id)
                          all-tasks (store/rows q project :planning/tasks)
                          by-id (into {} (map (juxt :task_id identity) all-tasks))
                          sp (enclosing-subplan by-id task false)
                          main? (main-plan-editor? q actor project)
                          subplan-allowed? (and sp (or (= (:user_id actor) (:subplan_owner_id sp))
                                                       (= (:user_id actor) (:owner_id task))))]
                      (when-not (or main? subplan-allowed?)
                        (rules/fail! 403 "没有该任务的进度反馈权限"))
                      (when (= "erp_kitting" (:data_source_mode task))
                        (rules/fail! 409 "物料齐套节点采用 ERP 单向拉取模式，不支持手工报工，请使用 ERP 齐套过渡导入更新"))
                      (let [status (:status body)
                            percent (store/integer! (:percent_complete body) "完成百分比" 0 100)
                            remaining (store/integer! (:remaining_days body) "剩余工期" 0 3650)
                            today (str (java.time.LocalDate/now))
                            [actual-start actual-end] (feedback-dates! body task status today)
                            record {:feedback_id (kernel/id) :project_id id :task_id task-id :user_id (:user_id actor)
                                    :status status :percent_complete percent :remaining_days remaining
                                    :actual_start actual-start :actual_end actual-end
                                    :project_version (inc (:version project))
                                    :comment (rules/text! (:comment body) "进度说明" 2000 false)}]
                        (when (= "summary" (:task_type task)) (rules/fail! 400 "汇总任务不能直接反馈进度"))
                        (let [node (progress/task-node all-tasks task)]
                          (when (and node (contains? (quality/paused-node-ids q project) node))
                            (rules/fail! 409 "所属子项目/单机已局部暂停,恢复后才能反馈进度")))
                        (feedback-progress-guard! task status percent remaining)
                        (q :planning/create-feedback! record)
                        (q :planning/task-progress! record)
                        record)))))


(defn- leaf-task?
  "非汇总任务视为 WBS 叶节点 (task 与 milestone 均参与范围覆盖统计)."
  [task]
  (not= "summary" (:task_type task)))


(defn scope-read-model
  "按需求追踪链只读派生单个任务的覆盖情况: 统计被 satisfies/verifies 关联指向的次数并给出是否被需求覆盖,
   汇总任务只标注 :scope_leaf false 不参与覆盖口径; 只读派生, 不落库不门控, 键名不带尾随问号."
  [traces-by-task task]
  (if-not (leaf-task? task)
    (assoc task :scope_leaf false)
    (let [links (get traces-by-task (:task_id task) [])
          satisfies (count (filterv #(= "satisfies" (:relation %)) links))
          verifies (count (filterv #(= "verifies" (:relation %)) links))]
      (assoc task
             :scope_leaf true
             :scope_satisfies_count satisfies
             :scope_verifies_count verifies
             :scope_trace_count (count links)
             :scope_covered (pos? satisfies)))))


(defn scope-coverage
  "按需求追踪链 (satisfies 关联到 WBS 任务) 只读派生范围覆盖性审查汇总: 叶节点总数, 被需求覆盖数 (至少一条
   satisfies 指向), 未覆盖数与覆盖率, 以及未覆盖叶节点 WBS 编号清单; 只读派生, 不落库不投递, 不构成门控. 键名不带尾随问号."
  [tasks traces]
  (let [traces-by-task (group-by :target_id (filterv #(= "task" (:target_kind %)) traces))
        leaves (filterv leaf-task? tasks)
        enriched (mapv #(scope-read-model traces-by-task %) leaves)
        total (count leaves)
        covered (count (filterv :scope_covered enriched))]
    {:total-leaves total
     :covered-leaves covered
     :uncovered-leaves (- total covered)
     :coverage-pct (rm/pct total covered)
     :uncovered-codes (mapv :wbs_code (remove :scope_covered enriched))}))
