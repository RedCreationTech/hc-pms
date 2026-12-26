(ns com.ruoyi.frontend.pages.pms.plan-forms
  "计划工作台的任务,资源与审批业务表单定义."
  (:require
    [clojure.string :as str]
    [com.ruoyi.frontend.pages.pms.widgets :as w]))


(defn next-child-code
  "根据父级编码与已有任务列表, 自动建议不冲突的下一子项 WBS 编码 (如 S2 -> S2.01, A1.D -> A1.D.01)."
  [parent-code tasks]
  (let [used (set (keep :wbs_code tasks))
        prefix (if (str/blank? (or parent-code "")) "P" (str parent-code "."))]
    (loop [n 1]
      (let [candidate (str prefix (when (< n 10) "0") n)]
        (if (contains? used candidate)
          (recur (inc n))
          candidate)))))


(defn- parent-options
  "生成带缩进层级的汇总父项下拉选项."
  [tasks]
  (let [summaries (filter #(= "summary" (:task_type %)) tasks)
        by-id (into {} (map (juxt :task_id identity) summaries))
        depth-of (fn [t]
                   (loop [cur t d 0 seen #{}]
                     (let [pid (:parent_id cur)]
                       (if (or (nil? pid) (seen pid) (not (contains? by-id pid)) (> d 20))
                         d
                         (recur (get by-id pid) (inc d) (conj seen (:task_id cur)))))))
        label-of (fn [t]
                   (let [d (depth-of t)
                         pad (apply str (repeat d "　"))
                         arrow (when (pos? d) "└ ")
                         lvl (get {0 "一级计划" 1 "二级计划" 2 "三级计划" 3 "四级计划" 4 "五级计划"} d (str (inc d) "级计划"))]
                     (str pad arrow (:wbs_code t) " · " (:name t) "（" lvl "）")))]
    (mapv (fn [t] {:value (:task_id t) :label (label-of t)}) (sort-by :wbs_code summaries))))


(def data-source-options
  [{:value "manual_report" :label "手工报工（子计划/工程师）"}
   {:value "plm_release" :label "PLM 发布回写（设计定型）"}
   {:value "erp_kitting" :label "ERP 齐套单向拉取（只读禁报工）"}
   {:value "erp_wo_receipt" :label "ERP 生产工单入库（免车间报工）"}])


(defn- scoped-parent-options
  "主计划编辑人可选全部汇总项; 子计划负责人仅可选自己负责的子计划树."
  [model]
  (let [tasks (:tasks model)
        main? (not= false (:is_main_plan_editor model))]
    (if main?
      (parent-options tasks)
      (let [by-id (into {} (map (juxt :task_id identity) tasks))
            my-sp-ids (set (map :task_id (filter :can_manage (:subplans model))))
            in-my-sp? (fn [t]
                        (loop [cur t depth 0]
                          (cond (nil? cur) false
                                (> depth 40) false
                                (contains? my-sp-ids (:task_id cur)) true
                                :else (recur (get by-id (:parent_id cur)) (inc depth)))))]
        (parent-options (filter in-my-sp? tasks))))))


(defn task-fields
  "选择汇总父项,责任人,数据驱动模式与子计划授权边界."
  [model options]
  (let [main? (not= false (:is_main_plan_editor model))]
    (vec (concat
           [{:key :wbs_code :label "WBS编号" :required? true}
            {:key :name :label "任务名称" :required? true}
            {:key :task_type :label "任务类型" :type :select :required? true :options (w/choices ["summary" "task" "milestone"])}
            {:key :parent_id :label "汇总父项" :type :select
             :options (scoped-parent-options model)}
            {:key :owner_id :label "责任人" :type :select :options (w/user-options (:users options))}
            {:key :data_source_mode :label "数据驱动模式" :type :select :options data-source-options
             :hint "ERP齐套节点自动禁用手工报工，统一通过过渡导入/接口拉取。"}
            {:key :external_work_order :label "关联外部工单 / 任务号" :hint "如 ERP 生产工单号 WO-ERP-20260301 或 PLM 任务号"}]
           (when main?
             [{:key :subplan_flag :label "独立子计划容器 (仅汇总任务)" :type :select
               :options [{:value 0 :label "否（普通汇总层级）"} {:value 1 :label "是（可分权委派与一键下钻）"}]}
              {:key :subplan_owner_id :label "子计划责任 PM" :type :select :options (w/user-options (:users options))
               :hint "委派后该 PM 可在自己所辖子计划内自由拆解任务，无权改动主计划边界。"}
              {:key :window_end_date :label "主计划框定截止红线" :type :date
               :hint "子计划下任一任务排程超出该日期时，系统自动标红冲突告警。"}])
           [{:key :node_id :label "结构节点 (主/子/单机计划)" :type :select
             :options (mapv #(hash-map :value (:node_id %) :label (str (:node_code %) " · " (:name %))) (:nodes model))
             :hint "留空表示主计划层; 子项目/单机任务映射到对应节点后参与分层汇总."}
            {:key :stage_code :label "所属阶段" :type :select
             :options (mapv #(hash-map :value (:code %) :label (str (:code %) " · " (:name %) " (" (:weight %) "%)")) (:stages model))
             :hint "阶段权重来自已实例化的项目模板, 用于进度汇总."}
            {:key :duration_days :label "工期(工作日)" :type :number :min 0 :required? true
             :hint "普通任务至少1天,汇总任务和里程碑填0."}
            {:key :start_date :label "最早开始日期" :type :date}
            {:key :description :label "交付内容" :type :textarea}
            {:key :required_skills :label "所需技能" :hint "逗号分隔, 可留空; 与承担该任务的人力资源已声明技能在读取时逐条比对, 不构成门控"}]))))


(defn task-dialog
  "构造任务新增或编辑配置 (可选第 5 参数 preset 用于从树节点预设父项与编码)."
  ([base model options task]
   (task-dialog base model options task nil))
  ([base model options task preset]
   {:title (if task "编辑WBS任务" "新建WBS任务")
    :path (str base "/tasks" (when task (str "/" (:task_id task))))
    :method (if task :put :post) :fields (task-fields model options)
    :transform (fn [data]
                 (cond-> data
                   (contains? data :subplan_flag) (update :subplan_flag #(if (or (= 1 %) (= "1" %) (true? %)) 1 0))))
    :initial (if task
               (-> (select-keys task [:wbs_code :name :task_type :parent_id :owner_id :duration_days :start_date :description :node_id :stage_code :required_skills
                                      :subplan_flag :subplan_owner_id :data_source_mode :external_work_order :window_end_date])
                   (update :subplan_flag #(or % 0))
                   (update :data_source_mode #(or (not-empty %) "manual_report")))
               (merge {:task_type "task" :duration_days 1 :subplan_flag 0 :data_source_mode "manual_report"} preset))}))


(defn dependency-dialog
  "关联前置与后续任务并声明依赖方式."
  [base model]
  (let [tasks (w/options (remove #(= "summary" (:task_type %)) (:tasks model)) :task_id :name)]
    {:title "添加任务依赖" :path (str base "/dependencies") :initial {:dependency_type "FS" :lag_days 0}
     :fields [{:key :predecessor_id :label "前置任务" :type :select :options tasks :required? true}
              {:key :successor_id :label "后续任务" :type :select :options tasks :required? true}
              {:key :dependency_type :label "依赖关系" :type :select :required? true
               :options [{:value "FS" :label "完成后开始(FS)"} {:value "SS" :label "同时开始(SS)"}
                         {:value "FF" :label "同时完成(FF)"} {:value "SF" :label "开始后完成(SF)"}]}
              {:key :lag_days :label "间隔工作日" :type :number :min -365 :required? true}]}))


(defn resource-dialog
  "定义真实人员或设备资源的每日容量."
  [base options resource]
  {:title (if resource "编辑项目资源" "新增项目资源")
   :path (str base "/resources" (when resource (str "/" (:resource_id resource))))
   :method (if resource :put :post)
   :initial (if resource (select-keys resource [:name :resource_type :user_id :daily_capacity :skills])
                {:resource_type "person" :daily_capacity 8})
   :fields [{:key :name :label "资源名称" :required? true}
            {:key :resource_type :label "资源类型" :type :select :options (w/choices ["person" "equipment"]) :required? true}
            {:key :user_id :label "关联用户" :type :select :options (w/user-options (:users options))}
            {:key :daily_capacity :label "每日可用工时" :type :number :min 0 :max 24 :required? true}
            {:key :skills :label "已掌握技能" :hint "逗号分隔, 可留空; 用于任务所需技能的读取时比对, 不构成门控"}]})


(defn allocation-dialog
  "把任务与资源关联并声明计划负荷."
  [base model]
  {:title "分配任务资源" :path (str base "/allocations") :initial {:hours_per_day 8}
   :fields [{:key :task_id :label "WBS任务" :type :select :required? true
             :options (w/options (filter #(= "task" (:task_type %)) (:tasks model)) :task_id :name)}
            {:key :resource_id :label "资源" :type :select :required? true
             :options (w/options (:resources model) :resource_id :name)}
            {:key :hours_per_day :label "每日计划工时" :type :number :min 0.01 :max 24 :required? true}]})


(defn capacity-dialog
  "为真实资源设置特定日期容量例外."
  [base resource]
  {:title "设置资源日历例外" :path (str base "/resources/" (:resource_id resource) "/capacity") :method :put
   :description (:name resource) :initial {:capacity_hours (:daily_capacity resource)}
   :fields [{:key :date :label "日期" :type :date :required? true}
            {:key :capacity_hours :label "当日可用工时" :type :number :min 0 :max 24 :required? true}]})


(defn calendar-dialog
  "以周历和日期清单维护工作日历."
  [base calendar]
  {:title "编辑项目工作日历" :path (str base "/calendar") :method :put
   :initial (-> (select-keys calendar [:working_days :hours_per_day])
                (assoc :holidays (str/join "\n" (:holidays calendar))
                       :extra_workdays (str/join "\n" (:extra_workdays calendar))))
   :transform #(-> % (update :holidays (fn [s] (vec (remove str/blank? (str/split (or s "") #"[\s,]+")))))
                   (update :extra_workdays (fn [s] (vec (remove str/blank? (str/split (or s "") #"[\s,]+"))))))
   :fields [{:key :working_days :label "每周工作日" :type :multi :required? true
             :options (mapv (fn [n label] {:value n :label label}) (range 1 8) ["周一" "周二" "周三" "周四" "周五" "周六" "周日"])}
            {:key :hours_per_day :label "标准日工时" :type :number :min 1 :max 24 :required? true}
            {:key :holidays :label "休息日" :type :textarea :hint "每行一个 YYYY-MM-DD 日期."}
            {:key :extra_workdays :label "调休工作日" :type :textarea :hint "每行一个 YYYY-MM-DD 日期."}]})


(defn feedback-dialog
  "执行阶段回填任务进度和剩余工期."
  [base task]
  {:title "反馈任务进度" :path (str base "/tasks/" (:task_id task) "/feedback")
   :initial {:status "in_progress" :percent_complete (:percent_complete task 0) :remaining_days (or (:remaining_days task) (:duration_days task))}
   :transform (fn [data] (reduce (fn [m k] (if (or (nil? (get m k)) (= "" (get m k))) (dissoc m k) m)) data [:actual_start :actual_end]))
   :fields [{:key :status :label "执行状态" :type :select :options (w/choices ["in_progress" "blocked" "done"]) :required? true}
            {:key :percent_complete :label "完成比例(%)" :type :number :min 0 :max 100 :required? true}
            {:key :remaining_days :label "剩余工作日" :type :number :min 0 :required? true}
            {:key :actual_start :label "实际开始日期" :type :date :hint "首次反馈未填时记为今天, 不能晚于今天"}
            {:key :actual_end :label "实际完成日期" :type :date :hint "仅完成状态可填, 未填时记为今天"}
            {:key :comment :label "进度说明" :type :textarea :required? true}]})


(defn derive-dialog
  "从模板阶段派生主/子/单机计划 (幂等)."
  [base]
  {:title "派生主/子/单机计划" :path (str base "/planning/derive")
   :description "按已实例化模板的阶段层级 (main/sub/machine) 在阶段容器与节点容器下生成任务并按阶段顺序 FS 串联; 已有同 WBS 编号的任务跳过, 不改动已有任务与实际进度."
   :fields [{:key :reason :label "说明" :type :textarea}]})


(defn reschedule-dialog
  "重排子项目/单机节点下的未开始任务."
  [base node]
  {:title (str "重排节点计划 " (:node_code node)) :path (str base "/planning/nodes/" (:node_id node) "/reschedule")
   :description "把该节点 (含后代单机) 下全部未开始叶子任务的最早开始日移到新日期, 其余任务保持相同的工作日偏移; 已批准基线不变, 执行期须再次提交基线并绑定已批准变更."
   :fields [{:key :start_date :label "新开始日期" :type :date :required? true}
            {:key :reason :label "重排原因" :type :textarea :required? true}]})


(defn stage-weights-dialog
  "项目级阶段权重覆盖: 每个阶段一个整数权重, 合计 100."
  [base stages]
  {:title "覆盖阶段权重" :path (str base "/planning/stage-weights")
   :description "工程默认为模板权重; 覆盖后进度汇总按新权重计算, 模板快照不变, 每次覆盖生成新版本. 待业务口径批准前只是本地规则."
   :initial (into {} (map (fn [s] [(keyword (str "w_" (:code s))) (:weight s)]) stages))
   :transform (fn [data]
                {:stages (mapv (fn [s] {:code (:code s) :weight (js/parseInt (get data (keyword (str "w_" (:code s)))))}) stages)
                 :reason (:reason data)})
   :fields (conj (mapv (fn [s] {:key (keyword (str "w_" (:code s))) :label (str (:code s) " " (:name s) " 权重%") :type :number :min 0 :max 100 :required? true}) stages)
                 {:key :reason :label "覆盖说明" :type :textarea})})


(defn snapshot-dialog
  "手动生成当日进度快照与逾期提醒."
  [base]
  {:title "生成进度快照" :path (str base "/planning/snapshot")
   :description "与每日 06:00 定时扫描同一实现: 记录当日 PV/EV/AC/SPI/CPI 与完工预测进入趋势, 登记逾期对象的本地提醒 (只写我的待办, 不投递外部消息)."
   :fields [{:key :date :label "快照日期" :type :date :hint "留空为今天"}]
   :transform (fn [data] (if (or (nil? (:date data)) (= "" (:date data))) (dissoc data :date) data))})


(defn variance-action-dialog
  "为一条挣值绩效偏差登记纠正措施 (H06, 复用会议行动类型): 记录来源偏差种类与状态日期, 负责人与到期日必填, 之后在治理行动台账走完成与独立核验闭环."
  [base options variance]
  {:title (str "登记" (get {"schedule" "进度" "cost" "工时"} (:variance_kind variance) "") "偏差纠正措施")
   :path (str base "/governance/actions/from-variance")
   :description "把该绩效偏差转为有负责人和到期日的可追踪纠正措施; 登记后复用会议行动闭环 (提交完成结果与证据并经独立核验) 才算落实, 只新增措施不改变挣值指标本身."
   :transform (fn [data] (assoc data :variance_kind (:variance_kind variance) :variance_status_date (:status_date variance)))
   :fields [{:key :title :label "措施标题" :required? true}
            {:key :owner_id :label "责任人" :type :select :required? true :options (w/user-options (:users options))}
            {:key :due_date :label "到期日期" :type :date :required? true}]})


(defn approval-dialog
  "审批冻结的计划版本并保留独立决策意见."
  [base baseline decision]
  {:title (if (= decision "approved") "批准计划基线" "驳回计划基线")
   :path (str base "/planning/baselines/" (:baseline_id baseline) "/review")
   :description (str "审批计划修订 " (:plan_revision baseline) ",提交人 " (:submitted_name baseline))
   :transform #(assoc % :decision decision)
   :fields [{:key :comment :label "审批意见" :type :textarea :required? (= decision "rejected")}]})
