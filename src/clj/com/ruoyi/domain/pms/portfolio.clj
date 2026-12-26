(ns com.ruoyi.domain.pms.portfolio
  "跨项目只读派生: 我的待办 (C07/C09 本地提醒, 不投递外部消息), 全局检索 (G16, 按项目权限与密级过滤),
   项目组合看板 (G02, 主/子/单机进度/齐套/试验/问题/成本下钻) 与经营目标达成 (F09).
   全部读取时计算, 不落库, 仅覆盖当前用户可访问的项目."
  (:require
    [clojure.string :as str]
    [com.ruoyi.domain.pms.approval-chain :as chain]
    [com.ruoyi.domain.pms.config :as config]
    [com.ruoyi.domain.pms.delivery.materials :as materials]
    [com.ruoyi.domain.pms.delivery.store :as d]
    [com.ruoyi.domain.pms.finance-cost :as cost]
    [com.ruoyi.domain.pms.finance-money :as money]
    [com.ruoyi.domain.pms.governance.gates :as gates]
    [com.ruoyi.domain.pms.governance.store :as g]
    [com.ruoyi.domain.pms.knowledge :as knowledge]
    [com.ruoyi.domain.pms.planning.progress :as progress]
    [com.ruoyi.domain.pms.read-model :as rm]
    [com.ruoyi.domain.pms.rules :as r])
  (:import
    (java.time
      LocalDate)
    (java.time.temporal
      ChronoUnit)))


(defn authorized-projects
  "当前用户可见的全部项目 (管理员/经理/成员范围), 不分页."
  [q actor]
  (vec (q :pms/authorized-projects (r/access-params actor))))


(defn- days-until
  [today date]
  (when (seq date) (.between ChronoUnit/DAYS today (LocalDate/parse date))))


(defn- project-ref
  [project]
  (select-keys project [:project_id :project_no :name :status]))


(defn- by-project
  "按授权项目集合一次性批量读取并按 project_id 分组, 避免逐项目逐类型的 N+1 查询; 空集合不发查询.
   xf 对每行做解码 (治理/交付记录需解开受控 payload)."
  ([q query projects] (by-project q query projects {} identity))
  ([q query projects extra xf]
   (if (seq projects)
     (group-by :project_id (map xf (q query (merge {:project_ids (mapv :project_id projects)} extra))))
     {})))


(defn- of-kind
  [rows kind]
  (filterv #(= kind (:kind %)) rows))


;; ── 我的待办 ────────────────────────────────────────────────────

(def review-kinds
  "各类待独立审批对象及其所在工作台页签."
  {"charter" ["章程" "需求与治理"] "change" ["变更" "需求与治理"] "document" ["文档发布" "需求与治理"]
   "gate" ["Gate评审" "需求与治理"] "risk" ["风险复评" "需求与治理"] "issue" ["问题验证" "需求与治理"]
   "action" ["行动核验" "需求与治理"] "dq" ["DQ签认" "需求与治理"]
   "material" ["备料审批" "工程交付"] "bom" ["BOM冻结" "工程交付"] "assembly" ["装配交检" "工程交付"]
   "test" ["试验评审" "工程交付"] "shipment" ["发运放行/签收" "工程交付"] "service" ["售后验证" "工程交付"]
   "survey" ["工勘确认" "工程交付"] "direct-ship" ["直发申请" "工程交付"]
   "export-request" ["出口申请" "工程交付"] "unfreeze" ["交期解冻" "工程交付"]})


(defn- item
  [project today kind label tab record due]
  (let [days (days-until today due)]
    {:project_id (:project_id project) :project_no (:project_no project) :project_name (:name project)
     :kind kind :label label :tab tab :id (:id record) :code (:code record)
     :title (or (:title record) (:text record) (:code record)) :status (:status record)
     :due_date due :days days :overdue (boolean (and (some? days) (neg? days)))
     :due_soon (boolean (and (some? days) (<= 0 days 3)))}))


(defn- review-gov-items
  "待我独立审核的治理/交付记录: 状态待审, 指定给我且非提交人; 未发布审批策略的链式章程不重复出现."
  [project today uid gov del chained-charters]
  (for [rec (concat gov del)
        :when (and (= "in_review" (:status rec)) (= uid (:reviewer_id rec)) (not= uid (:submitted_by rec))
                   (not (and (= "charter" (:kind rec)) (contains? chained-charters (:id rec)))))
        :let [[label tab] (get review-kinds (:kind rec) ["审批" "需求与治理"])]]
    (assoc (item project today "review" label tab rec (:due_date rec)) :group "reviews")))


(defn- receipt-items
  "发运签收验证: 已发运/条件接收/拒收退回且指定给我的发运单."
  [project today uid del]
  (for [rec del :when (and (contains? #{"shipped" "conditional" "returned"} (:status rec))
                           (= "shipment" (:kind rec)) (= uid (:reviewer_id rec)))]
    (assoc (item project today "review" "签收验证" "工程交付" rec nil) :group "reviews")))


(defn- time-review-items
  "待我审核的工时: 已提交且指定给我的工时单."
  [project today uid times]
  (for [t times :when (and (= "submitted" (:status t)) (= uid (:reviewer_id t)))]
    (assoc (item project today "time" "工时审核" "实际工时"
                 {:id (:entry_id t) :code (:work_date t)
                  :title (str (:user_name t) " " (money/hours (:minutes t)) "h") :status (:status t)} nil)
           :group "reviews")))


(defn- review-items
  "待我独立审核的治理/交付记录 (含发运签收验证与工时审核), 归入 reviews 分组; 未发布审批策略的链式章程与提交人自审不重复出现."
  [project today uid gov del times chained-charters]
  (concat (review-gov-items project today uid gov del chained-charters)
          (receipt-items project today uid del)
          (time-review-items project today uid times)))


(defn- escalation-items
  "待我确认升级的治理事项: 有审批权限, 未关闭且非登记人本人."
  [project today uid approver? gov]
  (for [rec gov :when (and approver? (:escalated rec) (= "pending" (:escalation_state rec))
                           (not= uid (:created_by rec)) (not= "closed" (:status rec)))]
    (assoc (item project today "escalation" (if (= "risk" (:kind rec)) "风险升级确认" "问题升级确认")
                 "需求与治理" rec (:due_date rec)) :group "escalations")))


(defn- owned-gov-items
  "我负责的治理事项: 问题/行动/风险且未闭环."
  [project today uid gov]
  (for [rec gov :when (and (= uid (:owner_id rec)) (contains? #{"issue" "action" "risk"} (:kind rec))
                           (not (contains? #{"closed" "converted" "discarded"} (:status rec))))]
    (assoc (item project today (:kind rec)
                 (get {"issue" "我负责的问题" "action" "我负责的行动" "risk" "我负责的风险"} (:kind rec))
                 "需求与治理" rec (or (:review_due_date rec) (:due_date rec)))
           :group "owned")))


(defn- handover-items
  "我负责且未完成的交底 (截止倒计时)."
  [project today uid del]
  (for [rec del :when (and (= uid (:owner_id rec)) (= "handover" (:kind rec)) (= "open" (:status rec)))]
    (assoc (item project today "handover" "交底截止" "工程交付" rec (:deadline rec)) :group "owned")))


(defn- site-task-items
  "我负责且未开始的现场任务 (计划开始倒计时)."
  [project today uid del]
  (for [rec del :when (and (= uid (:owner_id rec)) (= "site-task" (:kind rec)) (= "draft" (:status rec)))]
    (assoc (item project today "site-task" "现场任务计划开始" "工程交付" rec (:planned_start rec)) :group "owned")))


(defn- owned-items
  "我负责的治理事项与交付时限: 问题/行动/风险, 交底截止与现场任务计划开始."
  [project today uid gov del]
  (concat (owned-gov-items project today uid gov)
          (handover-items project today uid del)
          (site-task-items project today uid del)))


(defn- reminder-items
  "系统提醒: 责任人或项目经理可见的逾期提醒, 归入 reminders 分组."
  [project today uid gov]
  (for [rec gov :when (and (= "reminder" (:kind rec)) (= "open" (:status rec))
                           (or (= uid (:owner_id rec)) (= uid (:manager_id project))))]
    (assoc (item project today "reminder"
                 (str "系统提醒: " (get {"task" "任务逾期" "issue" "问题逾期" "action" "行动逾期"
                                     "handover" "交底逾期" "site-task" "现场任务未开始"}
                                    (:target_kind rec) "逾期"))
                 (:tab rec) rec (:due_date rec))
           :group "reminders" :target_kind (:target_kind rec) :target_id (:target_id rec) :raised_on (:raised_on rec))))


(defn- legacy-items
  "原单人审核 (未发布审批策略的类型: 费用版本, 关闭, 重开)与计划基线审批, 直接由审批表投影."
  [q actor uid active]
  (concat
    (for [v (q :approval/legacy-costs {:user_id uid})]
      {:group "reviews" :kind "cost-version" :label "费用版本审批" :tab "成本与四算" :project_id (:project_id v)
       :project_no (:project_no v) :project_name (:project_name v) :id (:version_id v) :title (:name v) :status "submitted"})
    (for [a (q :approval/legacy-closures {:user_id uid})]
      {:group "reviews" :kind "closure" :label "项目关闭审批" :tab "收尾与关闭" :project_id (:project_id a)
       :project_no (:project_no a) :project_name (:project_name a) :id (:approval_id a) :title "关闭申请" :status "submitted"})
    (for [rr (q :approval/legacy-reopens {:user_id uid})]
      {:group "reviews" :kind "reopen" :label "重开申请审批" :tab "收尾与关闭" :project_id (:project_id rr)
       :project_no (:project_no rr) :project_name (:project_name rr) :id (:request_id rr) :title "重开申请" :status "submitted"})
    (when (and (seq active) (or (:admin? actor) (contains? (:permissions actor) "pms:plan:approve")))
      (for [b (q :approval/legacy-baselines {:user_id uid :project_ids (mapv :project_id active)})]
        {:group "reviews" :kind "plan-baseline" :label "计划基线审批" :tab "计划与进度" :project_id (:project_id b)
         :project_no (:project_no b) :project_name (:project_name b) :id (:baseline_id b)
         :title (str "计划修订 " (:plan_revision b)) :status "submitted"}))))


(defn- group-todos
  "把扁平待办向量按 group 折叠为五组并给出汇总: owned 逾期在前再按剩余天数升序, reminders 按剩余天数升序."
  [all]
  {:approvals (filterv #(= "approvals" (:group %)) all)
   :reviews (filterv #(= "reviews" (:group %)) all)
   :escalations (filterv #(= "escalations" (:group %)) all)
   :owned (sort-by (fn [i] [(if (:overdue i) 0 1) (or (:days i) 9999)]) (filterv #(= "owned" (:group %)) all))
   :reminders (sort-by (fn [i] (or (:days i) 0)) (filterv #(= "reminders" (:group %)) all))
   :summary {:approvals (count (filter #(= "approvals" (:group %)) all))
             :reviews (count (filter #(= "reviews" (:group %)) all))
             :escalations (count (filter #(= "escalations" (:group %)) all))
             :owned (count (filter #(= "owned" (:group %)) all))
             :reminders (count (filter #(= "reminders" (:group %)) all))
             :overdue (count (filter :overdue all))
             :due_soon (count (filter :due_soon all))}})


(defn todo-rows
  "按给定查询与日期派生当前用户全部待办条目 (按 group 折叠), 供待办接口与本地通知投递共用.
   只读, 不落库; 返回前已按项目授权过滤."
  [q actor today]
  (r/permit! actor ["pms:project:list" "pms:project:query"])
  (let [uid (:user_id actor)
        approver? (or (:admin? actor) (contains? (:permissions actor) "pms:quality:approve"))
        active (filterv #(not (contains? #{"closed" "cancelled"} (:status %))) (authorized-projects q actor))
        gov-by (by-project q :pms/gov-in-projects active {:kinds ["charter" "change" "document" "gate" "risk" "issue" "action" "dq" "reminder"]} g/decode)
        del-by (by-project q :pms/delivery-in-projects active {:kinds ["material" "bom" "assembly" "test" "shipment" "service" "survey" "handover" "site-task"]} g/decode)
        times-by (by-project q :pms/times-in-projects active)
        ;; 章程按审批策略逐级审批时由 "审批" 分组承载, 不在原单人审核分组重复出现
        chained-charters (set (map :biz_id (q :approval/pending-biz-ids {:biz_type "charter"})))
        items (for [project active
                    :let [gov (get gov-by (:project_id project) [])
                          del (get del-by (:project_id project) [])
                          times (get times-by (:project_id project) [])]]
                (concat (review-items project today uid gov del times chained-charters)
                        (escalation-items project today uid approver? gov)
                        (owned-items project today uid gov del)
                        (reminder-items project today uid gov)))
        approvals (mapv #(assoc % :group "approvals" :label (str (:type_label %) " - " (:level_name %)))
                        (chain/my-pending q actor))
        all (vec (concat (apply concat items) (legacy-items q actor uid active) approvals))]
    (assoc (group-todos all) :delivery_status "local_only" :generated_at (str today))))


(defn todo
  "汇总待我审批, 待我确认升级, 我负责的到期/逾期事项与交底/现场时限, 只读派生供本地提醒."
  [svc actor]
  (todo-rows (:query-fn svc) actor (LocalDate/now)))


;; ── 全局检索 ────────────────────────────────────────────────────

(def search-kinds
  {"requirement" ["URS需求" "需求与治理"] "document" ["证据文档" "需求与治理"] "risk" ["风险" "需求与治理"] "issue" ["问题" "需求与治理"]
   "meeting" ["会议" "需求与治理"] "action" ["行动" "需求与治理"] "change" ["变更" "需求与治理"] "charter" ["章程" "需求与治理"]
   "gate" ["Gate" "需求与治理"] "gate-template" ["Gate模板" "需求与治理"] "stakeholder" ["干系人" "需求与治理"] "dq" ["DQ" "需求与治理"]
   "material" ["备料申请" "工程交付"] "bom" ["BOM" "工程交付"] "assembly" ["装配" "工程交付"] "test" ["试验" "工程交付"]
   "shipment" ["发运" "工程交付"] "service" ["售后" "工程交付"] "survey" ["工勘" "工程交付"] "handover" ["交底" "工程交付"] "site-task" ["现场任务" "工程交付"]
   "lesson" ["经验" "结项与移交"]})


(defn- matches?
  [needle record]
  (let [hay (str/lower-case (str/join " " (remove nil? (map #(get record %)
                                                            [:code :title :text :name :wbs_code :reason :minutes :description :deliverable
                                                             :content :category :applicable_stage]))))]
    (str/includes? hay needle)))


(def ^:private search-kind-set
  "检索允许回链的对象类型: 目录内类型加项目与任务."
  (set (concat (keys search-kinds) ["project" "task"])))


(defn- search-hit?
  "候选记录命中: 属于授权项目, kind 在白名单, 关键字命中受控字段集; 文档另需密级可见与密级过滤."
  [needle classification confidential? project rec]
  (and project
       (contains? search-kind-set (:kind rec))
       (matches? needle rec)
       (or (not= "document" (:kind rec))
           (and (or confidential? (not= "confidential" (:classification rec)))
                (or (nil? classification) (= classification (:classification rec)))))))


(defn- search-hit
  "命中记录投影为回链到项目页签的结果行 (id/code/title 按对象类型回退)."
  [project rec]
  (let [[label tab] (get search-kinds (:kind rec) (if (= "task" (:kind rec)) ["WBS任务" "计划与执行"] ["项目" "项目概况"]))
        hit {:project_id (:project_id project) :project_no (:project_no project) :project_name (:name project)
             :kind (:kind rec) :label label :tab tab :id (or (:id rec) (:task_id rec) (:project_id rec))
             :code (or (:code rec) (:wbs_code rec)) :title (or (:title rec) (:name rec) (:text rec))
             :revision (:revision rec) :status (:status rec) :classification (:classification rec)}]
    ;; 经验不是治理对象, 只有命中经验行时才附带其分类/场景/责任人, 其余类型的命中行形状保持不变.
    (if (= "lesson" (:kind rec))
      (merge hit {:lesson_category (:category rec) :owner_name (:owner_name rec) :applicable_stage (:applicable_stage rec)})
      hit)))


(defn search
  "按项目权限检索项目/任务/治理/交付对象与经验教训; 机密文档仅对具备密级权限者可见; 结果回链到项目页签, 不返回正文."
  [svc actor params]
  (r/permit! actor ["pms:project:list" "pms:project:query"])
  (let [q (:query-fn svc)
        needle (str/lower-case (r/text! (:q params) "检索内容" 200 true))
        classification (not-empty (r/text! (:classification params) "密级" 20 false))
        confidential? (or (:admin? actor) (contains? (:permissions actor) "*:*:*") (contains? (:permissions actor) "pms:document:confidential"))
        projects (authorized-projects q actor)
        by-project (into {} (map (juxt :project_id identity) projects))
        project-ids (mapv :project_id projects)
        ;; 经验不是治理对象, 此前从未进入检索; 按同一授权项目集合批量读取 (空集合不发查询).
        lessons (when (seq project-ids) (q :closure/lessons-by-projects {:project_ids project-ids}))
        params (assoc (r/access-params actor) :q needle)
        ;; SQL 先按授权范围与关键字预筛 (编号/JSON载荷/任务名), 再在内存按可读字段精确匹配, 避免逐项目逐类型扫描.
        candidates (concat (map #(assoc % :kind "project" :code (:project_no %) :title (:name %)) (filter #(matches? needle %) projects))
                           (when (seq project-ids) (map #(assoc % :kind "task") (q :pms/search-tasks params)))
                           (when (seq project-ids) (map g/decode (q :pms/search-gov params)))
                           (when (seq project-ids) (map g/decode (q :pms/search-delivery params)))
                           (map #(assoc % :kind "lesson" :id (:lesson_id %)) lessons))
        results (for [rec candidates
                      :let [project (get by-project (:project_id rec))]
                      :when (search-hit? needle classification confidential? project rec)]
                  (search-hit project rec))]
    {:q needle :count (count (take 200 results)) :truncated (> (count results) 200)
     :results (vec (take 200 results)) :confidential_visible confidential?}))


;; ── 跨项目知识 (H15) ────────────────────────────────────────────

(defn knowledge
  "跨项目可复用经验检索: 只读取当前用户授权项目内的经验, 支持按适用场景/分类/关键字过滤并回链到项目页签.
   与全局检索同源同权限口径, 额外给出覆盖度与按场景分布; 不写存储, 不改变任何门控."
  [svc actor params]
  (r/permit! actor ["pms:project:list" "pms:project:query"])
  (let [q (:query-fn svc)
        stage (not-empty (r/text! (:stage params) "适用场景" 40 false))
        category (not-empty (r/text! (:category params) "经验分类" 40 false))
        needle (not-empty (r/text! (:q params) "检索内容" 200 false))
        projects (authorized-projects q actor)
        lessons (if (seq projects)
                  (q :closure/lessons-by-projects {:project_ids (mapv :project_id projects)})
                  [])]
    (when (and stage (not (contains? (set r/lesson-stages) stage)))
      (r/fail! 400 "无效的适用场景"))
    (assoc (knowledge/knowledge-reuse lessons projects {:stage stage :category category :q needle})
           :stages r/lesson-stages
           :stage stage :category category :q needle)))


;; ── 项目组合看板 ────────────────────────────────────────────────

(defn- version-summary
  "用批量读取的明细复算版本总额, 与 cost/dto 同一口径 (整数分相加, 不用数据库浮点 SUM), 不含明细列表."
  [version entries]
  (let [total (reduce + 0 (map :amount_minor entries))]
    (-> version (dissoc :snapshot_json)
        (assoc :id (:version_id version) :revenue (money/money (:revenue_minor version))
               :total (money/money total) :total_minor total
               :margin (money/money (- (:revenue_minor version) total))))))


(defn- finance-summary
  [actor versions entries]
  (when (or (:admin? actor) (contains? (:permissions actor) "pms:finance:query"))
    (let [entries-by (group-by :version_id entries)
          versions (mapv #(version-summary % (get entries-by (:version_id %) [])) versions)
          latest (fn [kind] (->> versions (filter #(and (= kind (:kind %)) (= "approved" (:status %)))) (sort-by :version_no >) first))
          budget (latest "budget") actual (latest "actual") settlement (latest "settlement") estimate (latest "estimate")]
      {:currency (:currency (or settlement actual budget estimate))
       :estimate (:total estimate) :budget (:total budget) :actual (:total actual) :settlement (:total settlement)
       :revenue (:revenue (or settlement actual budget estimate)) :margin (:margin (or settlement actual budget))
       :budget_variance (when (and budget actual) (money/money (- (:total_minor actual) (:total_minor budget))))})))


(def ^:private card-gov-kinds ["template-instance" "stage-weights" "issue" "risk" "gate-template" "gate" "progress-snapshot"])
(def ^:private card-delivery-kinds ["bom" "test" "shipment" "configuration"])


(defn- project-card
  "用批量预读的同项目数据卷积一张项目卡片; 读取时派生, 不落库."
  [actor project {:keys [tasks nodes gov del versions entries]}]
  (let [template-stages (:stages (first (of-kind gov "template-instance")))
        override (into {} (map (juxt :code :weight) (:stages (first (of-kind gov "stage-weights")))))
        stages (when template-stages (mapv #(if (contains? override (:code %)) (assoc % :weight (override (:code %))) %) template-stages))
        rollup (progress/rollup tasks nodes stages)
        latest-snapshot (first (sort-by :snapshot_date #(compare %2 %1) (of-kind gov "progress-snapshot")))
        issues (of-kind gov "issue") risks (of-kind gov "risk")
        templates (of-kind gov "gate-template") gates (of-kind gov "gate")
        progress-rows (gates/gate-progress templates gates)
        boms (of-kind del "bom") tests (of-kind del "test") shipments (of-kind del "shipment")
        config (d/configuration-of (first (of-kind del "configuration")))
        kitting (materials/kitting-rollup boms tasks nodes)
        today (LocalDate/now)
        leaves (remove #(= "summary" (:task_type %)) tasks)
        task-end (fn [t]
                   (or (:planned_end t)
                       (when (seq (:start_date t))
                         (str (.plusDays (LocalDate/parse (subs (:start_date t) 0 10))
                                         (long (max 0 (dec (or (:duration_days t) 1)))))))))
        pending-leaves (filter #(not (contains? #{"done" "cancelled"} (:status %))) leaves)
        overdue-leaves (filter #(let [d (days-until today (task-end %))] (and (some? d) (neg? d))) pending-leaves)
        done-leaves (filter #(= "done" (:status %)) leaves)
        open-risks (remove #(= "closed" (:status %)) risks)]
    (merge (project-ref project)
           {:project_type (:project_type project) :project_level (or (:project_level project) "order") :parent_project_id (:parent_project_id project)
            :manager_name (:manager_name project) :end_date (:end_date project)
            :dept_id (:dept_id project) :dept_name (or (:dept_name project) "项目管理部")
            :tasks_pending (count pending-leaves)
            :tasks_overdue (count overdue-leaves)
            :tasks_done (count done-leaves)
            :risks_high (count (filter #(>= (or (:score %) 0) 15) open-risks))
            :risks_medium (count (filter #(<= 9 (or (:score %) 0) 14) open-risks))
            :risks_low (count (filter #(< (or (:score %) 0) 9) open-risks))
            :sales_order_no (:sales_order_no project)
            :customer_delivery_date (:customer_delivery_date project)
            :procurement_cycle_days (:procurement_cycle_days project)
            :delivery_terms (:delivery_terms project)
            :days_to_end (days-until today (:end_date project))
            :overall_percent (:overall_percent rollup) :leaf_count (:leaf_count rollup)
            :spi (:spi latest-snapshot) :cpi (:cpi latest-snapshot) :forecast_finish (:forecast_finish latest-snapshot)
            :snapshot_date (:snapshot_date latest-snapshot)
            :stages (mapv #(select-keys % [:code :name :weight :percent]) (:stages rollup))
            :nodes (:nodes rollup)
            :node_count (count nodes)
            :kit_percent (:kit_percent kitting) :bom_count (:bom_count kitting) :shortage_count (count (:shortages kitting))
            :tests_required (:required_test_types config)
            :tests_approved (vec (distinct (map :test_type (filter #(= "approved" (:status %)) tests))))
            :tests_failed (count (filter #(= "rejected" (:status %)) tests))
            :shipments_received (count (filter #(= "received" (:status %)) shipments))
            :open_issues (count (remove #(= "closed" (:status %)) issues))
            :blocker_issues (count (filter #(and (= "blocker" (:severity %)) (not= "closed" (:status %))) issues))
            :open_risks (count (remove #(= "closed" (:status %)) risks))
            :escalations (count (filter #(= "pending" (:escalation_state %)) (concat issues risks)))
            :gates_passed (count (filter :passed progress-rows)) :gates_total (count progress-rows)
            :finance (finance-summary actor versions entries)
            :data_time (str (java.time.Instant/now))})))


(defn portfolio
  "多项目组合看板: 每个可见项目的进度/齐套/试验/问题/关口/成本卷积, 结构节点可下钻.
   全部数据按授权项目集合分七次批量读取 (任务/节点/治理/交付/费用版本/明细), 项目数增加不再线性增加查询次数."
  [svc actor]
  (r/permit! actor ["pms:dashboard:query" "pms:project:list"])
  (let [q (:query-fn svc) projects (authorized-projects q actor)
        tasks-by (by-project q :pms/tasks-in-projects projects)
        nodes-by (by-project q :pms/nodes-in-projects projects)
        gov-by (by-project q :pms/gov-in-projects projects {:kinds card-gov-kinds} g/decode)
        del-by (by-project q :pms/delivery-in-projects projects {:kinds card-delivery-kinds} g/decode)
        finance? (or (:admin? actor) (contains? (:permissions actor) "pms:finance:query"))
        versions-by (if finance? (by-project q :pms/cost-versions-in-projects projects) {})
        entries-by (if finance? (by-project q :pms/cost-entries-in-projects projects) {})
        cards (mapv (fn [project]
                      (let [pid (:project_id project)]
                        (project-card actor project {:tasks (vec (get tasks-by pid [])) :nodes (vec (get nodes-by pid []))
                                                     :gov (get gov-by pid []) :del (get del-by pid [])
                                                     :versions (get versions-by pid []) :entries (get entries-by pid [])})))
                    projects)
        children-by-pgm (group-by :parent_project_id (filter #(:parent_project_id %) cards))
        programs (->> cards
                      (filter #(= "program" (:project_level %)))
                      (mapv (fn [pgm]
                              (let [kids (vec (get children-by-pgm (:project_id pgm) []))
                                    cnt (count kids)
                                    avg-pct (if (pos? cnt) (rm/mean-int cnt (reduce + 0 (map :overall_percent kids))) (:overall_percent pgm))
                                    avg-kit (if (pos? cnt) (rm/mean-int cnt (reduce + 0 (map #(or (:kit_percent %) 0) kids))) (or (:kit_percent pgm) 0))]
                                {:project_id (:project_id pgm)
                                 :project_no (:project_no pgm)
                                 :name (:name pgm)
                                 :status (:status pgm)
                                 :manager_name (:manager_name pgm)
                                 :child_count cnt
                                 :active_count (count (filter #(contains? #{"initiated" "planning" "execution" "paused" "closing"} (:status %)) kids))
                                 :overdue_count (count (filter #(and (some? (:days_to_end %)) (neg? (:days_to_end %)) (not (contains? #{"closed" "cancelled"} (:status %)))) kids))
                                 :overall_percent avg-pct
                                 :kit_percent avg-kit
                                 :open_issues (reduce + 0 (map #(or (:open_issues %) 0) kids))
                                 :blocker_issues (reduce + 0 (map #(or (:blocker_issues %) 0) kids))
                                 :risks_high (reduce + 0 (map #(or (:risks_high %) 0) kids))
                                 :risks_medium (reduce + 0 (map #(or (:risks_medium %) 0) kids))
                                 :risks_low (reduce + 0 (map #(or (:risks_low %) 0) kids))
                                 :shortage_count (reduce + 0 (map #(or (:shortage_count %) 0) kids))
                                 :children kids}))))]
    {:projects cards
     :programs programs
     :summary {:total (count cards)
               :active (count (filter #(contains? #{"initiated" "planning" "execution" "paused" "closing"} (:status %)) cards))
               :overdue (count (filter #(and (some? (:days_to_end %)) (neg? (:days_to_end %)) (not (contains? #{"closed" "cancelled"} (:status %)))) cards))
               :blocker_issues (reduce + 0 (map :blocker_issues cards))
               :escalations (reduce + 0 (map :escalations cards))
               :average_percent (rm/mean-int (count cards) (reduce + 0 (map :overall_percent cards)))}
     :generated_at (str (java.time.Instant/now))}))


;; ── 经营目标达成 ────────────────────────────────────────────────

(defn- quarter-of
  [date]
  (let [d (LocalDate/parse (subs date 0 10))] [(.getYear d) (inc (quot (dec (.getMonthValue d)) 3))]))


(defn goal-attainment-summary
  "F09 季度经营目标达成组合级只读汇总: 按目标编码取当前最新版本 (剔除已退役) 后依达成率分档统计达标 (>=100%)/接近 (60-99%)/落后 (<60%) 目标数与达标率, 并按收入/毛利/结项数/准时率四指标给出目标数·达标数·平均达成率; 只读派生, 不落库不投递, 不构成门控. 键名不带尾随问号."
  [rows]
  (let [current (vals (reduce (fn [acc {:keys [code revision] :as row}]
                                (let [prior (get acc code)]
                                  (if (or (nil? prior) (< (:revision prior) revision))
                                    (assoc acc code row)
                                    acc)))
                              {} rows))
        active (filterv #(not= "retired" (:status %)) current)
        total (count active)
        met (count (filterv #(>= (:achievement_pct %) 100) active))
        near (count (filterv #(and (>= (:achievement_pct %) 60) (< (:achievement_pct %) 100)) active))
        behind (count (filterv #(< (:achievement_pct %) 60) active))
        by-metric (mapv (fn [m]
                          (let [rs (filterv #(= m (:metric %)) active)]
                            {:metric m
                             :total (count rs)
                             :met (count (filterv #(>= (:achievement_pct %) 100) rs))
                             :avg-pct (rm/mean-int (count rs) (reduce + 0 (map :achievement_pct rs)))}))
                        ["revenue" "gross_margin" "closed_projects" "on_time_rate"])]
    {:available (pos? total)
     :total total
     :met met
     :near near
     :behind behind
     :met-pct (rm/pct total met)
     :by-metric by-metric}))


(defn- settlement-of
  "取关闭项目已批准决算的费用 DTO; 无决算返回 nil (revenue/margin 已按 nil 兜底), 不把 nil 交给 cost/dto 复算明细."
  [q finance? p]
  (when finance?
    (some->> (q :finance/versions {:project_id (:project_id p)})
             (filter #(and (= "settlement" (:kind %)) (= "approved" (:status %))))
             (sort-by :version_no >)
             first
             (cost/dto q))))


(defn- on-time-closed?
  "归档日期不晚于计划完成日即准时结项; 缺计划完成日不计准时."
  [closed-at p]
  (and (:end_date p) (not (.isAfter (LocalDate/parse (subs closed-at 0 10)) (LocalDate/parse (:end_date p))))))


(defn- closed-project-row
  "关闭项目在经营目标口径下的季度事实: 归档季度/日期, 决算收入与毛利, 币种与准时判定."
  [p closed-at settlement on-time?]
  {:project_id (:project_id p) :project_no (:project_no p) :name (:name p)
   :quarter (quarter-of closed-at) :closed_at (subs closed-at 0 10)
   :revenue_minor (or (some-> settlement :revenue_minor) (when settlement (money/amount! (:revenue settlement) "收入")) 0)
   :margin_minor (if settlement (- (money/amount! (:revenue settlement) "收入") (:total_minor settlement)) 0)
   :currency (:currency settlement) :on_time on-time?})


(defn- metric-actual
  "按指标把季度内关闭项目折算为实际值: 收入/毛利取决算分求和转金额串, 结项数计数, 准时率为百分比."
  [metric in-quarter]
  (case metric
    "revenue" (money/money (reduce + 0 (map :revenue_minor in-quarter)))
    "gross_margin" (money/money (reduce + 0 (map :margin_minor in-quarter)))
    "closed_projects" (count in-quarter)
    "on_time_rate" (if (seq in-quarter) (double (/ (* 100 (count (filter :on_time in-quarter))) (count in-quarter))) 0.0)))


(defn- target-row
  "单条季度目标的实际值, 达成率, 关联关闭项目与来源标记 (目标/实际金额类从元与分归一到可比小数)."
  [finance? target closed]
  (let [key [(:year target) (:quarter target)]
        in-quarter (filter #(= key (:quarter %)) closed)
        metric (:metric target)
        actual (metric-actual metric in-quarter)
        target-num (case metric
                     ("revenue" "gross_margin") (/ (money/amount! (:target_value target) "目标") 100.0)
                     (:target_value target))
        actual-num (case metric ("revenue" "gross_margin") (/ (money/amount! actual "实际") 100.0) actual)]
    (assoc target :actual actual :achievement_pct (if (number? target-num) (rm/pct target-num actual-num) 0)
           :closed_projects (mapv #(select-keys % [:project_id :project_no :name :on_time :currency]) in-quarter)
           :source (if finance? "approved_settlements" "counts_only"))))


(defn targets
  "季度经营目标与实际达成 (F09): 收入/毛利取该季度关闭项目已批准决算, 结项数取该季度关闭项目数; 目标修订不改写历史."
  [svc actor]
  (r/permit! actor ["pms:finance:query" "pms:dashboard:query"])
  (let [q (:query-fn svc)
        finance? (or (:admin? actor) (contains? (:permissions actor) "pms:finance:query"))
        projects (authorized-projects q actor)
        closed (for [p projects :when (= "closed" (:status p))
                     :let [closed-at (str (or (:archived_at (q :lifecycle/state {:project_id (:project_id p)})) (:updated_at p)))
                           settlement (settlement-of q finance? p)
                           on-time? (on-time-closed? closed-at p)]
                     :when (>= (count closed-at) 10)]
                 (closed-project-row p closed-at settlement on-time?))
        rows (for [target (config/records q "quarterly-target")]
               (target-row finance? target closed))]
    {:rows (vec (sort-by (juxt :year :quarter :metric :revision) rows)) :finance_visible finance?
     :attainment (goal-attainment-summary rows)
     :metrics [{:value "revenue" :label "收入"} {:value "gross_margin" :label "毛利"} {:value "closed_projects" :label "结项数"} {:value "on_time_rate" :label "准时结项率%"}]}))


;; ── 跨项目问题/风险总表与分类典型风险库 (PPT P59) ─────────────────

(defn issues-board
  "跨项目问题管理总表: 汇总当前授权范围内所有未作废问题."
  [svc actor]
  (r/permit! actor ["pms:dashboard:query" "pms:project:list" "pms:project:query"])
  (let [q (:query-fn svc)
        today (LocalDate/now)
        projects (authorized-projects q actor)
        proj-by (into {} (map (juxt :project_id identity) projects))
        users-by (into {} (map (juxt :user_id #(or (:nick_name %) (:user_name %))) (q :pms/users {})))
        gov-by (by-project q :pms/gov-in-projects projects {:kinds ["issue"]} g/decode)
        rows (->> (for [[pid recs] gov-by
                        rec recs
                        :when (not= "discarded" (:status rec))
                        :let [p (get proj-by pid)
                              due (:due_date rec)
                              days (days-until today due)]]
                    {:id (:id rec) :code (:code rec) :title (:title rec)
                     :project_id pid :project_no (:project_no p) :project_name (:name p)
                     :severity (or (:severity rec) "minor")
                     :status (:status rec)
                     :owner_id (:owner_id rec)
                     :owner_name (get users-by (:owner_id rec) "—")
                     :escalated (boolean (:escalated rec))
                     :due_date due
                     :overdue (boolean (and (some? days) (neg? days) (not= "closed" (:status rec))))
                     :created_at (str (:created_at rec))})
                  (sort-by (fn [r] [(if (:overdue r) 0 1) (if (= "blocker" (:severity r)) 0 1) (str (:created_at r))]))
                  vec)]
    {:rows rows
     :summary {:total (count rows)
               :open (count (remove #(= "closed" (:status %)) rows))
               :blocker (count (filter #(and (= "blocker" (:severity %)) (not= "closed" (:status %))) rows))
               :overdue (count (filter :overdue rows))
               :closed (count (filter #(= "closed" (:status %)) rows))}
     :generated_at (str (java.time.Instant/now))}))


(defn risks-board
  "跨项目风险总览: 汇总当前授权范围内所有未作废风险."
  [svc actor]
  (r/permit! actor ["pms:dashboard:query" "pms:project:list" "pms:project:query"])
  (let [q (:query-fn svc)
        projects (authorized-projects q actor)
        proj-by (into {} (map (juxt :project_id identity) projects))
        users-by (into {} (map (juxt :user_id #(or (:nick_name %) (:user_name %))) (q :pms/users {})))
        gov-by (by-project q :pms/gov-in-projects projects {:kinds ["risk"]} g/decode)
        rows (->> (for [[pid recs] gov-by
                        rec recs
                        :when (not= "discarded" (:status rec))
                        :let [p (get proj-by pid)
                              score (or (:score rec) (* (or (:probability rec) 0) (or (:impact rec) 0)))]]
                    {:id (:id rec) :code (:code rec) :title (:title rec)
                     :project_id pid :project_no (:project_no p) :project_name (:name p)
                     :category (or (:category rec) "other")
                     :probability (:probability rec) :impact (:impact rec) :score score
                     :status (:status rec) :escalated (boolean (:escalated rec))
                     :owner_name (get users-by (:owner_id rec) "—")
                     :mitigation (:mitigation rec)
                     :due_date (or (:review_due_date rec) (:due_date rec))})
                  (sort-by (fn [r] [(- (or (:score r) 0)) (str (:code r))]))
                  vec)]
    {:rows rows
     :summary {:total (count rows)
               :high (count (filter #(>= (or (:score %) 0) 15) rows))
               :escalated (count (filter :escalated rows))
               :open (count (remove #(= "closed" (:status %)) rows))
               :closed (count (filter #(= "closed" (:status %)) rows))}
     :generated_at (str (java.time.Instant/now))}))


(def ^:private risk-category-labels
  {"schedule" "进度类" "supply" "供应链/采购类" "technical" "设计/技术类"
   "cost" "成本类" "quality" "品质类" "org" "组织/资源类" "other" "其他类"})


(def ^:private builtin-risk-library
  [{:key "schedule-delay" :category "schedule" :title "关键路径进度延误"
    :probability 4 :impact 4 :mitigation "预留进度缓冲, 按周跟踪关键路径并及早纠偏" :stage "执行"}
   {:key "supply-outage" :category "supply" :title "关键物料断供"
    :probability 5 :impact 5 :mitigation "启用备选供应商并加严来料检验, 提前锁定安全库存" :stage "采购"}
   {:key "tech-uncertainty" :category "technical" :title "关键技术方案不成熟"
    :probability 3 :impact 3 :mitigation "先做技术验证原型, 预留备选技术方案" :stage "设计"}
   {:key "cost-overrun" :category "cost" :title "项目成本超支"
    :probability 4 :impact 5 :mitigation "建立挣值监控, 变更须走成本影响评估审批" :stage "执行"}
   {:key "staff-turnover" :category "other" :title "关键人员流失"
    :probability 2 :impact 3 :mitigation "关键岗位设置 AB 角并做好知识文档化" :stage "全周期"}])


(defn risk-library
  "企业级典型风险分类库 (供项目治理工作台一键分类勾选导入)."
  [_svc actor]
  (r/permit! actor ["pms:project:query" "pms:project:list" "pms:config:list"])
  (let [entries (mapv (fn [e]
                        (assoc e
                               :score (* (or (:probability e) 1) (or (:impact e) 1))
                               :category_label (get risk-category-labels (:category e) (:category e))
                               :source "builtin"))
                      builtin-risk-library)
        groups (->> (group-by :category entries)
                    (mapv (fn [[k items]]
                            {:category k
                             :label (get risk-category-labels k k)
                             :count (count items)
                             :items (vec items)})))]
    {:items entries
     :categories groups}))


;; ── 单项目执行效能总览 (PPT P60) ────────────────────────────────

(defn- task-due-date
  [t]
  (or (:planned_end t)
      (when (seq (:start_date t))
        (str (.plusDays (LocalDate/parse (subs (:start_date t) 0 10))
                        (long (max 0 (dec (or (:duration_days t) 1)))))))))


(defn- task-progress-status
  [today t]
  (let [st (:status t)
        due (task-due-date t)
        d (days-until today due)
        actual-end (:actual_end t)]
    (cond
      (= "cancelled" st) "cancelled"
      (= "done" st) (if (and (seq actual-end) (seq due) (pos? (compare (subs actual-end 0 10) (subs due 0 10))))
                      "overdue_done"
                      "done")
      (and (some? d) (neg? d)) "overdue_incomplete"
      (and (some? d) (zero? d)) "due_today"
      (or (= "todo" st) (zero? (or (:percent_complete t) 0))) "not_started"
      :else "normal")))


(defn- round1 [x] (/ (Math/round (* 10.0 (double (or x 0.0)))) 10.0))


(defn project-overview
  "单项目执行效能总览 (只读派生, PPT P60): 按周/阶段计划统计, 成员任务堆叠, 成员计划vs实际工时, 任务进度状态表."
  [svc actor project-id]
  (r/permit! actor "pms:project:query")
  (let [q (:query-fn svc)
        project (q :pms/project {:project_id project-id})
        _ (r/access! q actor project false)
        tasks (vec (q :planning/tasks {:project_id project-id}))
        times (vec (q :finance/times {:project_id project-id}))
        users-by (into {} (map (juxt :user_id #(or (:nick_name %) (:user_name %))) (q :pms/users {})))
        today (LocalDate/now)
        leaves (mapv (fn [t]
                       (let [ps (task-progress-status today t)
                             due (task-due-date t)
                             owner (or (not-empty (:owner_name t))
                                       (get users-by (:owner_id t))
                                       "未指派")]
                         (assoc t :planned_end due :progress_status ps :owner_label owner)))
                     (remove #(= "summary" (:task_type %)) tasks))
        cnt-of (fn [s] (count (filter #(= s (:progress_status %)) leaves)))
        summary {:total (count leaves)
                 :incomplete (count (remove #(contains? #{"done" "overdue_done" "cancelled"} (:progress_status %)) leaves))
                 :overdue_incomplete (cnt-of "overdue_incomplete")
                 :not_started (cnt-of "not_started")
                 :due_today (cnt-of "due_today")
                 :overdue_done (cnt-of "overdue_done")
                 :done (+ (cnt-of "done") (cnt-of "overdue_done"))}
        weekly-plan (->> (group-by (fn [t]
                                     (if-let [due (:planned_end t)]
                                       (if (>= (count due) 7) (subs due 0 7) due)
                                       (or (not-empty (:stage_code t)) "未排期")))
                                   leaves)
                         (sort-by first)
                         (take 6)
                         (mapv (fn [[k ts]]
                                 {:label k
                                  :done (count (filter #(contains? #{"done" "overdue_done"} (:progress_status %)) ts))
                                  :incomplete (count (filter #(contains? #{"normal" "not_started" "due_today"} (:progress_status %)) ts))
                                  :overdue (count (filter #(= "overdue_incomplete" (:progress_status %)) ts))})))
        by-member-tasks (->> (group-by :owner_label leaves)
                             (mapv (fn [[nm ts]]
                                     {:name nm
                                      :total (count ts)
                                      :normal (count (filter #(contains? #{"normal" "not_started"} (:progress_status %)) ts))
                                      :done (count (filter #(contains? #{"done" "overdue_done"} (:progress_status %)) ts))
                                      :overdue (count (filter #(= "overdue_incomplete" (:progress_status %)) ts))
                                      :due_today (count (filter #(= "due_today" (:progress_status %)) ts))}))
                             (sort-by (comp - :total))
                             (take 8)
                             vec)
        planned-h-by (reduce (fn [acc t]
                               (update acc (:owner_label t) (fnil + 0.0) (* 8.0 (max 0 (or (:duration_days t) 0)))))
                             {} leaves)
        actual-h-by (reduce (fn [acc te]
                              (if (contains? #{"approved" "submitted"} (:status te))
                                (let [nm (or (get users-by (:user_id te)) (str "用户" (:user_id te)))]
                                  (update acc nm (fnil + 0.0) (/ (double (or (:minutes te) 0)) 60.0)))
                                acc))
                            {} times)
        all-owners (distinct (concat (keys planned-h-by) (keys actual-h-by)))
        by-member-hours (->> all-owners
                             (mapv (fn [nm]
                                     {:name nm
                                      :planned_hours (round1 (get planned-h-by nm 0.0))
                                      :actual_hours (round1 (get actual-h-by nm 0.0))}))
                             (sort-by (fn [m] (- (+ (:planned_hours m) (:actual_hours m)))))
                             (take 8)
                             vec)]
    {:project (select-keys project [:project_id :project_no :name :status :start_date :end_date :customer_delivery_date :manager_name])
     :summary summary
     :weekly_plan weekly-plan
     :by_member_tasks by-member-tasks
     :by_member_hours by-member-hours
     :tasks (vec (take 100 (map #(select-keys % [:task_id :wbs_code :name :task_type :status :progress_status
                                                 :owner_label :planned_end :start_date :duration_days
                                                 :percent_complete :actual_start :actual_end])
                                leaves)))
     :generated_at (str (java.time.Instant/now))}))
