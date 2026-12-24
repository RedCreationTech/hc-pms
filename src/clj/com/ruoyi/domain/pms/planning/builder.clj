(ns com.ruoyi.domain.pms.planning.builder
  "批量计划树构建, 标杆项目计划复制, 目标交期倒排与模板蓝图落库 (原子事务 + 防环 + 幂等)."
  (:require
    [clojure.string :as str]
    [com.ruoyi.domain.pms.config :as config]
    [com.ruoyi.domain.pms.governance.store :as gov-store]
    [com.ruoyi.domain.pms.kernel :as kernel]
    [com.ruoyi.domain.pms.planning.schedule :as schedule]
    [com.ruoyi.domain.pms.planning.store :as store]
    [com.ruoyi.domain.pms.planning.tasks :as tasks]
    [com.ruoyi.domain.pms.rules :as rules])
  (:import
    (java.time
      LocalDate)))


(defn- normalize-type
  [raw]
  (let [t (str/lower-case (str/trim (str (or raw "task"))))]
    (when-not (contains? #{"summary" "task" "milestone"} t)
      (rules/fail! 400 (str "无效任务类型: " raw)))
    t))


(defn- normalize-duration
  [task-type raw]
  (if (= "task" task-type)
    (let [n (cond
              (integer? raw) raw
              (number? raw) (int (Math/round (double raw)))
              (string? raw) (try (Integer/parseInt (str/trim raw)) (catch Exception _ 5))
              :else 5)]
      (max 1 (min 3650 n)))
    0))


(defn- normalize-batch-task
  [default-start default-owner raw]
  (let [tt (normalize-type (:task_type raw))
        code (rules/text! (:wbs_code raw) "WBS编号" 64 true)
        name-str (rules/text! (:name raw) "任务名称" 200 true)
        parent-code (some-> (:parent_code raw) str str/trim not-empty)
        start-raw (some-> (:start_date raw) str str/trim not-empty)
        start (or (when start-raw (rules/date! start-raw "任务开始日期")) default-start)
        stage-code (some-> (:stage_code raw) str str/trim not-empty)
        desc (some-> (:description raw) str str/trim)]
    {:wbs_code code
     :name name-str
     :task_type tt
     :duration_days (normalize-duration tt (:duration_days raw))
     :start_date start
     :parent_code parent-code
     :parent_id (some-> (:parent_id raw) str str/trim not-empty)
     :node_id (some-> (:node_id raw) str str/trim not-empty)
     :stage_code (when stage-code (subs stage-code 0 (min 50 (count stage-code))))
     :owner_id (or (:owner_id raw) default-owner)
     :description (when (seq desc) (subs desc 0 (min 2000 (count desc))))
     :source_type (or (not-empty (str (or (:source_type raw) ""))) "batch")}))


(defn topo-sort-batch
  "按 parent_code 拓扑排序, 确保父汇总节点先于子项创建; 拒绝环与重复编码."
  [items existing-codes]
  (let [codes (mapv :wbs_code items)]
    (when-not (= (count codes) (count (set codes)))
      (rules/fail! 400 "批量计划中存在重复的 WBS 编号"))
    (let [in-batch (set codes)
          valid-parents (into in-batch existing-codes)]
      (doseq [item items
              :let [pc (:parent_code item)]
              :when pc]
        (when (= pc (:wbs_code item))
          (rules/fail! 409 (str "WBS 任务不能将自己设为父项: " pc)))
        (when-not (contains? valid-parents pc)
          (rules/fail! 400 (str "找不到父级 WBS 编号: " pc))))
      (loop [remaining items
             placed (set existing-codes)
             ordered []]
        (if (empty? remaining)
          ordered
          (let [ready (filterv (fn [item]
                                 (let [pc (:parent_code item)]
                                   (or (nil? pc) (contains? placed pc))))
                               remaining)]
            (when (empty? ready)
              (rules/fail! 409 "批量计划中存在循环父子关系"))
            (let [ready-codes (set (map :wbs_code ready))
                  next-rem (filterv #(not (contains? ready-codes (:wbs_code %))) remaining)]
              (recur next-rem (into placed ready-codes) (into ordered ready)))))))))


(defn backward-align-tasks
  "纯函数: 按 target_end_date 计算当前排程完工日并按工作日历整体倒排 start_date."
  [project tasks deps calendar target-end]
  (if (or (str/blank? (str (or target-end ""))) (empty? (remove #(= "summary" (:task_type %)) tasks)))
    tasks
    (let [by-code (into {} (map-indexed (fn [i t] [(:wbs_code t) (or (:task_id t) (str "tmp-" i))]) tasks))
          s-tasks (mapv (fn [t] (assoc t :task_id (or (:task_id t) (get by-code (:wbs_code t)))
                                         :parent_id (or (:parent_id t) (when-let [pc (:parent_code t)] (get by-code pc))))) tasks)
          s-deps (vec (keep (fn [d]
                              (let [pid (or (:predecessor_id d) (get by-code (:predecessor_code d)))
                                    sid (or (:successor_id d) (get by-code (:successor_code d)))]
                                (when (and pid sid)
                                  {:predecessor_id pid :successor_id sid
                                   :dependency_type (or (:dependency_type d) "FS")
                                   :lag_days (or (:lag_days d) 0)})))
                            deps))
          sched (schedule/schedule project s-tasks s-deps calendar)
          cur-end (:end_date sched)]
      (if (or (nil? cur-end) (= cur-end target-end))
        tasks
        (let [delta (schedule/working-days-between calendar cur-end target-end)]
          (if (zero? delta)
            tasks
            (mapv (fn [t]
                    (let [s (or (:start_date t) (:start_date project) target-end)]
                      (assoc t :start_date (schedule/shift-working-days calendar s delta))))
                  tasks)))))))


(defn- safe-dep-type
  [raw]
  (let [t (str/upper-case (str/trim (str (or raw "FS"))))]
    (if (contains? #{"FS" "SS" "FF" "SF"} t) t "FS")))


(defn- safe-lag
  [raw]
  (let [n (cond
            (integer? raw) raw
            (number? raw) (int (Math/round (double raw)))
            :else 0)]
    (max -365 (min 365 n))))


(defn apply-batch!
  "在调用方事务内幂等批量写入任务与依赖, 可选按 target_end_date 倒排新任务."
  [q project actor raw-tasks raw-deps {:keys [target-end default-source default-start]}]
  (when (empty? raw-tasks)
    (rules/fail! 400 "请至少提供一条计划任务"))
  (when (> (count raw-tasks) 200)
    (rules/fail! 400 "单次批量创建最多支持 200 条任务"))
  (let [existing-rows (store/rows q project :planning/tasks)
        existing-by-code (into {} (map (juxt :wbs_code identity) existing-rows))
        existing-codes (set (keys existing-by-code))
        base-start (or default-start (:start_date project) (str (LocalDate/now)))
        default-owner (or (:manager_id project) (:user_id actor))
        normalized (mapv #(normalize-batch-task base-start default-owner
                                                (cond-> %
                                                  (and default-source (not (:source_type %)))
                                                  (assoc :source_type default-source)))
                         raw-tasks)
        sorted (topo-sort-batch normalized existing-codes)
        created-atom (atom [])
        skipped-atom (atom 0)
        code->task (atom existing-by-code)]
    (doseq [item sorted]
      (if (contains? @code->task (:wbs_code item))
        (swap! skipped-atom inc)
        (let [parent-id (or (:parent_id item)
                            (when-let [pc (:parent_code item)]
                              (:task_id (get @code->task pc))))
              row (tasks/create-record! q project actor
                                        (-> item
                                            (dissoc :parent_code)
                                            (assoc :parent_id parent-id)))]
          (swap! code->task assoc (:wbs_code row) row)
          (swap! created-atom conj row))))
    ;; 建立依赖并严格检查整图 DAG 无环
    (let [existing-deps (store/rows q project :planning/dependencies)
          existing-pairs (atom (set (map (juxt :predecessor_id :successor_id) existing-deps)))
          added-deps (atom [])
          all-leaves (filterv #(not= "summary" (:task_type %)) (store/rows q project :planning/tasks))]
      (doseq [d (or raw-deps [])
              :let [pc (some-> (:predecessor_code d) str str/trim)
                    sc (some-> (:successor_code d) str str/trim)
                    pre (or (when pc (get @code->task pc))
                            (when-let [pid (:predecessor_id d)]
                              (first (filter #(= pid (:task_id %)) (vals @code->task)))))
                    suc (or (when sc (get @code->task sc))
                            (when-let [sid (:successor_id d)]
                              (first (filter #(= sid (:task_id %)) (vals @code->task)))))]]
        (when (and pre suc
                   (not= (:task_id pre) (:task_id suc))
                   (not= "summary" (:task_type pre))
                   (not= "summary" (:task_type suc))
                   (not (contains? @existing-pairs [(:task_id pre) (:task_id suc)])))
          (let [dep {:dependency_id (kernel/id)
                     :project_id (:project_id project)
                     :predecessor_id (:task_id pre)
                     :successor_id (:task_id suc)
                     :dependency_type (safe-dep-type (:dependency_type d))
                     :lag_days (safe-lag (:lag_days d))}]
            ;; 校验添加该边后整图无环, 否则抛出 409 回滚事务
            (schedule/topological-order all-leaves (conj (into existing-deps @added-deps) dep))
            (q :planning/create-dependency! dep)
            (swap! existing-pairs conj [(:task_id pre) (:task_id suc)])
            (swap! added-deps conj dep))))
      ;; 可选: 按目标完工日倒排本批新建任务
      (when (and (some? target-end) (not (str/blank? (str target-end))) (seq @created-atom))
        (let [t-end (rules/date! (str target-end) "目标完工日期")
              calendar (:calendar (store/plan q project))
              all-tasks (store/rows q project :planning/tasks)
              all-deps (store/rows q project :planning/dependencies)
              sched (schedule/schedule project all-tasks all-deps calendar)
              cur-end (:end_date sched)]
          (when (and cur-end (not= cur-end t-end))
            (let [delta (schedule/working-days-between calendar cur-end t-end)
                  created-ids (set (map :task_id @created-atom))]
              (when-not (zero? delta)
                (doseq [t all-tasks
                        :when (contains? created-ids (:task_id t))]
                  (q :planning/update-task!
                     (assoc t :start_date (schedule/shift-working-days calendar (:start_date t) delta)))))))))
      {:created_count (count @created-atom)
       :skipped_count @skipped-atom
       :dependency_count (count @added-deps)
       :target_end_date (when-not (str/blank? (str (or target-end ""))) (str target-end))
       :tasks (mapv #(select-keys % [:task_id :wbs_code :name :task_type :parent_id :duration_days :start_date])
                    @created-atom)})))


(defn batch-create-plan!
  "受控批量写入多级 WBS 计划树与依赖 (支持 AI 草案落库与外部工具调用)."
  [svc actor id body]
  (rules/object! body [:version :reason :tasks :dependencies :target_end_date :source_type])
  (let [raw-tasks (:tasks body)
        raw-deps (or (:dependencies body) [])
        target-end (:target_end_date body)]
    (when-not (vector? raw-tasks)
      (rules/fail! 400 "tasks 必须是数组"))
    (when-not (vector? raw-deps)
      (rules/fail! 400 "dependencies 必须是数组"))
    (store/mutation! svc actor id body "plan.batch.created"
                     (fn [q project]
                       (let [res (apply-batch! q project actor raw-tasks raw-deps
                                               {:target-end target-end
                                                :default-source (or (:source_type body) "ai_draft")})]
                         (assoc res :reason (rules/text! (:reason body) "生成说明" 500 false)))))))


(defn- remap-code
  [code src-prefix dst-prefix]
  (if (and (seq src-prefix) (seq dst-prefix) (str/starts-with? (str code) src-prefix))
    (str dst-prefix (subs (str code) (count src-prefix)))
    (str code)))


(defn clone-plan!
  "从有权限读取的标杆项目完整复制多级计划树与依赖, 支持按开工日平移或目标交期倒排."
  [svc actor id body]
  (rules/object! body [:version :source_project_id :start_date :target_end_date :reason])
  (let [src-id (rules/text! (:source_project_id body) "标杆项目ID" 80 true)
        _ (when (= src-id id) (rules/fail! 400 "不能复制当前项目自身"))
        src-data (kernel/read! svc actor src-id "pms:project:query"
                               (fn [q src-project]
                                 {:project src-project
                                  :tasks (store/rows q src-project :planning/tasks)
                                  :deps (store/rows q src-project :planning/dependencies)
                                  :calendar (:calendar (store/plan q src-project))}))]
    (when (empty? (:tasks src-data))
      (rules/fail! 409 "所选标杆项目暂无可复制的计划任务"))
    (store/mutation! svc actor id body "plan.cloned"
                     (fn [q project]
                       (let [src-no (:project_no (:project src-data))
                             dst-no (:project_no project)
                             src-tasks (:tasks src-data)
                             by-id (into {} (map (juxt :task_id identity) src-tasks))
                             old-start (or (first (sort (keep :start_date src-tasks)))
                                           (:start_date (:project src-data))
                                           (str (LocalDate/now)))
                             new-start (or (some-> (:start_date body) (rules/date! "新计划开始日期"))
                                           (:start_date project)
                                           old-start)
                             cal (:calendar (store/plan q project))
                             delta (schedule/working-days-between cal old-start new-start)
                             cloned-tasks (mapv (fn [t]
                                                  (let [parent (when (:parent_id t) (get by-id (:parent_id t)))
                                                        shifted (if (and (:start_date t) (not (zero? delta)))
                                                                  (schedule/shift-working-days cal (:start_date t) delta)
                                                                  (or (:start_date t) new-start))]
                                                    {:wbs_code (remap-code (:wbs_code t) src-no dst-no)
                                                     :name (:name t)
                                                     :task_type (:task_type t)
                                                     :duration_days (:duration_days t)
                                                     :start_date shifted
                                                     :parent_code (when parent (remap-code (:wbs_code parent) src-no dst-no))
                                                     :stage_code (:stage_code t)
                                                     :description (:description t)
                                                     :source_type "cloned"}))
                                                src-tasks)
                             cloned-deps (mapv (fn [d]
                                                 (let [pre (get by-id (:predecessor_id d))
                                                       suc (get by-id (:successor_id d))]
                                                   {:predecessor_code (when pre (remap-code (:wbs_code pre) src-no dst-no))
                                                    :successor_code (when suc (remap-code (:wbs_code suc) src-no dst-no))
                                                    :dependency_type (:dependency_type d)
                                                    :lag_days (:lag_days d)}))
                                               (:deps src-data))
                             res (apply-batch! q project actor cloned-tasks cloned-deps
                                               {:target-end (:target_end_date body)
                                                :default-source "cloned"
                                                :default-start new-start})]
                         (assoc res :source_project_no src-no :source_project_name (:name (:project src-data))))))))


(def ^:private batch-status-map
  {"pause" "paused"
   "cancel" "cancelled"
   "resume" "todo"})


(defn batch-action-tasks!
  "对项目内选定 WBS 任务执行批量暂停 / 取消 / 重启 / 改负责人 (PPT P52)."
  [svc actor id body]
  (rules/object! body [:version :action :task_ids :reason :owner_id])
  (let [action (some-> (:action body) str str/trim str/lower-case)
        task-ids (vec (distinct (remove str/blank? (map str (or (:task_ids body) [])))))
        reason (rules/text! (:reason body) "操作原因" 500 false)]
    (when-not (contains? #{"pause" "cancel" "resume" "reassign"} action)
      (rules/fail! 400 "无效批量操作类型，仅支持 pause/cancel/resume/reassign"))
    (when (empty? task-ids)
      (rules/fail! 400 "请至少选择一条任务"))
    (when (> (count task-ids) 200)
      (rules/fail! 400 "单次批量操作最多支持 200 条任务"))
    (store/mutation! svc actor id body (str "planning.tasks.batch_" action)
                     (fn [q project]
                       (let [pid (:project_id project)
                             tasks-by-id (into {} (map (juxt :task_id identity) (store/rows q project :planning/tasks)))
                             missing (filterv #(not (contains? tasks-by-id %)) task-ids)]
                         (when (seq missing)
                           (rules/fail! 404 "存在不属于当前项目的任务"))
                         (if (= action "reassign")
                           (let [owner-id (kernel/user! q project (:owner_id body) "目标负责人")]
                             (doseq [tid task-ids]
                               (q :planning/update-task-owner! {:project_id pid :task_id tid :owner_id owner-id}))
                             {:action action :count (count task-ids) :task_ids task-ids :owner_id owner-id :reason reason})
                           (let [new-status (get batch-status-map action)]
                             (doseq [tid task-ids]
                               (q :planning/update-task-status! {:project_id pid :task_id tid :status new-status}))
                             {:action action :status new-status :count (count task-ids) :task_ids task-ids :reason reason})))))))


(def ^:private default-template-stages
  [{:code "S1" :name "设计准备" :weight 10 :levels ["main"] :default_days 10}
   {:code "S2" :name "研发设计" :weight 20 :levels ["main" "sub"] :default_days 20}
   {:code "S3" :name "齐套备料" :weight 10 :levels ["sub" "machine"] :default_days 15}
   {:code "S4" :name "装配调试" :weight 20 :levels ["machine"] :default_days 15}
   {:code "S5" :name "测试验证" :weight 15 :levels ["sub" "machine"] :default_days 10}
   {:code "S6" :name "发货交付" :weight 10 :levels ["main"] :default_days 5}
   {:code "S7" :name "现场SAT" :weight 10 :levels ["main" "machine"] :default_days 10}
   {:code "S8" :name "收尾归档" :weight 5 :levels ["main"] :default_days 5}])


(defn- safe-suffix
  [raw fallback idx seen]
  (let [base (-> (str (or raw fallback))
                 (str/replace #"[^A-Za-z0-9_-]" "")
                 (as-> s (if (str/blank? s) (str fallback idx) s)))
        trimmed (subs base 0 (min 16 (count base)))
        cand (if (contains? @seen trimmed) (subs (str trimmed idx) 0 (min 20 (count (str trimmed idx)))) trimmed)]
    (swap! seen conj cand)
    cand))


(defn save-as-template!
  "将现有项目沉淀为平台级可复用项目模板 (PPT P52: 另存为模板)."
  [svc actor id body]
  (rules/permit! actor "pms:config:edit")
  (rules/object! body [:code :title :description :publish])
  (let [code (rules/text! (:code body) "模板编码" 100 true)
        title (rules/text! (:title body) "模板名称" 200 true)
        desc (rules/text! (:description body) "模板说明" 2000 false)
        publish? (boolean (:publish body))
        snap (kernel/read! svc actor id "pms:project:query"
                           (fn [q project]
                             {:project project
                              :nodes (vec (q :pms/nodes {:project_id (:project_id project)}))
                              :tasks (store/rows q project :planning/tasks)
                              :deps (store/rows q project :planning/dependencies)
                              :instance (first (gov-store/records q project "template-instance"))}))
        project (:project snap)
        inst (:instance snap)
        seen-suf (atom #{})
        nodes (:nodes snap)
        subs (filterv #(= "sub" (:node_type %)) nodes)
        structure (mapv (fn [idx sub-node]
                          (let [machines (->> nodes
                                              (filter #(and (= "machine" (:node_type %)) (= (:node_id sub-node) (:parent_id %))))
                                              (map-indexed (fn [mi mn]
                                                             {:suffix (safe-suffix (:node_code mn) "M" (inc mi) seen-suf)
                                                              :name (subs (str (:name mn)) 0 (min 200 (count (str (:name mn)))))}))
                                              vec)]
                            {:node_type "sub"
                             :suffix (safe-suffix (:node_code sub-node) "U" (inc idx) seen-suf)
                             :name (subs (str (:name sub-node)) 0 (min 200 (count (str (:name sub-node)))))
                             :machines machines}))
                        (range (count subs)) subs)
        src-tasks (:tasks snap)
        by-id (into {} (map (juxt :task_id identity) src-tasks))
        code-of (fn [tid] (when-let [t (get by-id tid)] (:wbs_code t)))
        blueprint (vec (take 200
                             (map (fn [t]
                                    {:wbs_code (:wbs_code t)
                                     :name (:name t)
                                     :task_type (:task_type t)
                                     :parent_code (code-of (:parent_id t))
                                     :duration_days (if (= "task" (:task_type t)) (max 1 (or (:duration_days t) 1)) 0)
                                     :stage_code (:stage_code t)
                                     :description (:description t)})
                                  src-tasks)))
        bp-codes (set (map :wbs_code blueprint))
        default-deps (vec (take 300
                                (keep (fn [d]
                                        (let [pc (code-of (:predecessor_id d))
                                              sc (code-of (:successor_id d))]
                                          (when (and pc sc (contains? bp-codes pc) (contains? bp-codes sc))
                                            {:predecessor_code pc
                                             :successor_code sc
                                             :dependency_type (or (:dependency_type d) "FS")
                                             :lag_days (or (:lag_days d) 0)})))
                                      (:deps snap))))
        stages (let [s (:stages inst)]
                 (if (and (vector? s) (seq s))
                   (mapv #(select-keys % [:code :name :weight :levels :default_days]) s)
                   default-template-stages))
        payload {:code code
                 :title title
                 :description (if (seq desc) desc (str "源自项目 " (:project_no project) " · " (:name project)))
                 :project_types [(:project_type project)]
                 :stages stages
                 :structure structure
                 :gate_templates []
                 :team_roles (vec (or (seq (:team_roles inst)) ["项目经理" "研发负责人" "质量工程师" "交付经理"]))
                 :document_categories (vec (or (seq (:document_categories inst)) ["立项" "设计" "制造" "验证" "现场"]))
                 :delivery {:required_stages ["materials" "assembly" "quality" "shipment"]
                            :required_test_types ["SIT" "FAT" "SAT"]}
                 :closure_items [{:kind "check" :title "交付物归档确认" :required true}
                                 {:kind "check" :title "四算决算已批准" :required true}]
                 :wbs_blueprint blueprint
                 :default_dependencies default-deps}
        created (config/create! svc actor "project-template" payload)]
    (if publish?
      (config/publish! svc actor "project-template" (:id created) {:reason (str "由项目 " (:project_no project) " 另存并发布")})
      created)))
