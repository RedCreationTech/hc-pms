(ns com.ruoyi.domain.pms.delivery.fieldwork
  "工勘交付型任务 (B07), 装配上岛/交检/连线/下岛/交接明细 (E01), 发货前本地条件 (E04),
   发货后交底时限 (E07) 与现场定位/安装/调试/SAT任务 (E08/E09) 的本地闭环.
   外部 CRM/ERP/MES 回传保持 not_configured, 不冒充已同步."
  (:require
    [com.ruoyi.domain.pms.delivery.store :as d]
    [com.ruoyi.domain.pms.governance.store :as g]
    [com.ruoyi.domain.pms.kernel :as k]
    [com.ruoyi.domain.pms.read-model :as rm]
    [com.ruoyi.domain.pms.rules :as r])
  (:import
    (java.time
      LocalDate
      LocalDateTime
      ZoneId
      ZoneOffset)
    (java.time.format
      DateTimeFormatter)
    (java.time.temporal
      ChronoUnit)))


;; ── B07 工勘 ────────────────────────────────────────────────────

(defn- visit!
  [value]
  (when-not (and (integer? value) (<= 1 value 20)) (r/fail! 400 "工勘次序必须是1到20的整数"))
  value)


(defn create-survey!
  "按项目适用性登记一次工勘: 次序, 责任人, 计划日期与交付物."
  [svc actor id _ body]
  (d/mutate! svc actor id body "delivery.survey.created" false
             (fn [q project]
               (g/input! body [:code :title :visit_no :owner_id :planned_date :deliverable :task_id])
               (when (seq (:task_id body))
                 (when-not (q :planning/task {:project_id (:project_id project) :task_id (:task_id body)})
                   (r/fail! 404 "关联任务不存在或不属于本项目")))
               (let [visit (visit! (:visit_no body))]
                 (when (some #(and (= visit (:visit_no %)) (not= "rejected" (:status %))) (d/records q project "survey"))
                   (r/fail! 409 "该次序的工勘已登记"))
                 (d/insert! q project actor "survey"
                            (cond-> {:code (g/text! body :code 100) :title (g/text! body :title 200) :visit_no visit
                                     :owner_id (d/owner! q project (:owner_id body)) :planned_date (g/date! body :planned_date)
                                     :deliverable (g/text! body :deliverable 500)}
                              (seq (:task_id body)) (assoc :task_id (:task_id body)))
                            "draft")))))


(defn submit-survey!
  "工勘完成后以实际日期和交付证据提交独立确认."
  [svc actor id rid body]
  (d/mutate! svc actor id body "delivery.survey.submitted" false
             (fn [q project]
               (g/input! body [:reviewer_id :evidence_ids :actual_date :findings])
               (let [survey (d/record! q project "survey" rid)
                     actual (d/actual-date! body :actual_date)]
                 (d/submit! q project actor (d/change! q project survey (:status survey)
                                                       {:actual_date actual :findings (g/optional-text! body :findings 2000)})
                            body)))))


(defn decide-survey!
  "指定审核人确认工勘交付物."
  [svc actor id rid body]
  (d/decide-endpoint! svc actor id rid body "delivery.survey.decided" "survey" "approved" nil))


(defn survey-blockers
  "配置了必需工勘次数时, 已确认工勘不足则阻塞收尾."
  [q project config]
  (let [required (or (:required_survey_visits config) 0)
        approved (count (filter #(= "approved" (:status %)) (d/records q project "survey")))]
    (when (< approved required) [(str "已确认工勘 " approved " 次, 少于配置要求 " required " 次")])))


(defn survey-read-model
  "只读派生工勘计划日期剩余天数/逾期标记 (仅对未决定的 draft/in_review 计算, 已确认或已驳回不再计逾期)."
  [today survey]
  (let [open? (contains? #{"draft" "in_review"} (:status survey))
        days (when (and open? (:planned_date survey))
               (.between java.time.temporal.ChronoUnit/DAYS today (LocalDate/parse (:planned_date survey))))]
    (assoc survey :survey_days_left days
           :survey_overdue (boolean (and open? (some? days) (neg? days))))))


(defn survey-closure-summary
  "B07 工勘闭环只读汇总: 对整项目 :surveys (已 survey-read-model enrich) 读取时聚合,
   给出各次工勘的整体确认进度/逾期与最近计划日; 只读派生, 不落库不投递, 不构成任何门控
   (收尾是否阻塞仍由 survey-blockers 按 required_survey_visits 判定, 键名不带尾随问号)."
  [surveys]
  (let [total (count surveys)
        draft (filterv #(= "draft" (:status %)) surveys)
        in-review (filterv #(= "in_review" (:status %)) surveys)
        approved (filterv #(= "approved" (:status %)) surveys)
        rejected (filterv #(= "rejected" (:status %)) surveys)
        open (filterv #(contains? #{"draft" "in_review"} (:status %)) surveys)
        overdue-open (filterv :survey_overdue open)
        closure-pct (rm/pct total (count approved))
        nearest-planned (when-let [ds (seq (remove nil? (map :planned_date open)))] (first (sort ds)))
        by-status [{:key "draft" :label "待提交" :count (count draft)}
                   {:key "in_review" :label "确认中" :count (count in-review)}
                   {:key "approved" :label "已确认" :count (count approved)}
                   {:key "rejected" :label "已驳回" :count (count rejected)}]]
    {:available (boolean (seq surveys))
     :total total
     :draft (count draft)
     :in-review (count in-review)
     :approved (count approved)
     :rejected (count rejected)
     :open (count open)
     :overdue-open (count overdue-open)
     :closure-pct closure-pct
     :nearest-planned nearest-planned
     :by-status by-status}))


(defn attach-survey-closure
  "把 survey-closure-summary 挂到交付工作区读模型顶层 :survey_closure; 读取时派生, 不改变任何逐条工勘."
  [data]
  (assoc data :survey_closure (survey-closure-summary (:surveys data))))


;; ── E01 装配步骤 ───────────────────────────────────────────────

(def assembly-steps
  "上岛 -> 装配 -> 单机交检 -> 连线交检 -> 下岛 -> 交接, 顺序不可倒退."
  ["on_island" "assembling" "unit_inspection" "wiring_inspection" "off_island" "handover"])


(defn record-step!
  "登记装配执行明细步骤的实际日期, 顺序单调且不得晚于今天."
  [svc actor id rid body]
  (d/mutate! svc actor id body "delivery.assembly.step-recorded" false
             (fn [q project]
               (g/input! body [:step :actual_date :note :evidence_ids])
               (d/execution! project)
               (let [assembly (d/record! q project "assembly" rid)
                     step (g/enum! (:step body) (set assembly-steps) "step")
                     steps (vec (:steps assembly))
                     index (.indexOf ^java.util.List assembly-steps step)
                     done (set (map :step steps))
                     actual (d/actual-date! body :actual_date)]
                 (g/status! assembly #{"in_progress" "in_review" "approved"})
                 (when (done step) (r/fail! 409 "该步骤已登记"))
                 (when (some #(> (.indexOf ^java.util.List assembly-steps (:step %)) index) steps)
                   (r/fail! 409 "后续步骤已登记, 不能倒退补录"))
                 (when (and (pos? index) (not (done (nth assembly-steps (dec index)))))
                   (r/fail! 409 (str "请先登记前一步骤: " (nth assembly-steps (dec index)))))
                 (when-let [last-date (:actual_date (last steps))]
                   (when (.isBefore (LocalDate/parse actual) (LocalDate/parse last-date))
                     (r/fail! 400 "步骤日期不能早于上一步骤")))
                 (d/change! q project assembly (:status assembly)
                            {:steps (conj steps {:step step :actual_date actual :note (g/optional-text! body :note 500)
                                                 :recorded_by (:user_id actor) :recorded_at (str (java.time.Instant/now))
                                                 :evidence_ids (g/evidence! q project (or (:evidence_ids body) []) false)})
                             :mes_sync_status "not_configured"})))))


(defn assembly-read-model
  "只读派生装配步骤进度."
  [assembly]
  (let [steps (:steps assembly)]
    (assoc assembly :step_count (count steps) :step_total (count assembly-steps)
           :current_step (or (:step (last steps)) "not_started")
           :next_step (get assembly-steps (count steps)))))


(defn assembly-execution-summary
  "E01 装配执行闭环只读汇总: 对已按 assembly-read-model 富化的整项目 :assemblies 读取时聚合,
   给出装配上岛/装配/单机交检/连线交检/下岛/交接序列的整体执行健康度; 只读派生, 不落库不投递,
   不构成任何门控. 键名不带尾随问号."
  [assemblies]
  (let [total (count assemblies)
        step-total (count assembly-steps)
        step-count (fn [a] (or (:step_count a) 0))
        approved (count (filterv #(= "approved" (:status %)) assemblies))
        fully-stepped (count (filterv #(>= (step-count %) step-total) assemblies))
        done-steps (reduce + (map (fn [a] (min step-total (step-count a))) assemblies))
        step-denom (* total step-total)
        by-step (mapv (fn [k] {:key k :total (count (filterv #(= k (:current_step %)) assemblies))})
                      (into ["not_started"] assembly-steps))]
    {:available (boolean (seq assemblies))
     :total total
     :draft (count (filterv #(= "draft" (:status %)) assemblies))
     :in-progress (count (filterv #(= "in_progress" (:status %)) assemblies))
     :in-review (count (filterv #(= "in_review" (:status %)) assemblies))
     :approved approved
     :closure-pct (rm/pct total approved)
     :fully-stepped fully-stepped
     :step-pct (rm/pct step-denom done-steps)
     :by-step by-step}))


(defn attach-assembly-execution-progress
  "把 assembly-execution-summary 挂到交付工作区读模型顶层 :assembly_execution_progress; 读取时派生, 不改变任何逐条装配."
  [data]
  (assoc data :assembly_execution_progress (assembly-execution-summary (:assemblies data))))


;; ── E04 发货前本地条件 ─────────────────────────────────────────

(defn confirm-conditions!
  "登记入库/提货款等本地事实 (含证据与来源说明), 不冒充OA/ERP回执."
  [svc actor id rid body]
  (d/mutate! svc actor id body "delivery.shipment.conditions" false
             (fn [q project]
               (g/input! body [:warehouse_in_confirmed :warehouse_note :payment_confirmed :payment_note :evidence_ids])
               (let [shipment (d/record! q project "shipment" rid)]
                 (g/status! shipment #{"draft" "in_review" "rejected" "released"})
                 (d/change! q project shipment (:status shipment)
                            {:preconditions {:warehouse_in_confirmed (boolean (:warehouse_in_confirmed body))
                                             :warehouse_note (g/optional-text! body :warehouse_note 500)
                                             :payment_confirmed (boolean (:payment_confirmed body))
                                             :payment_note (g/optional-text! body :payment_note 500)
                                             :evidence_ids (g/evidence! q project (or (:evidence_ids body) []) false)
                                             :confirmed_by (:user_id actor) :confirmed_at (str (java.time.Instant/now))
                                             :source "local_fact"}})))))


(defn conditions-ready!
  "按配置要求的发货前条件核对本地事实."
  [config shipment]
  (let [required (set (:pre_ship_conditions config)) pre (:preconditions shipment)]
    (when (and (required "warehouse_in") (not (:warehouse_in_confirmed pre)))
      (r/fail! 409 "发货前条件未满足: 入库/装箱未确认"))
    (when (and (required "payment") (not (:payment_confirmed pre)))
      (r/fail! 409 "发货前条件未满足: 提货款条件未确认")))
  true)


(defn shipment-read-model
  "只读派生发货前条件清单."
  [config fat-ok? blocker-free? shipment]
  (let [required (set (:pre_ship_conditions config)) pre (:preconditions shipment)]
    (assoc shipment :preship_checklist
           (cond-> [{:code "fat" :label "适用FAT/SIT试验已批准" :required true :satisfied (boolean fat-ok?) :source "derived"}
                    {:code "remediation" :label "阻塞整改已关闭" :required true :satisfied (boolean blocker-free?) :source "derived"}]
             (required "warehouse_in") (conj {:code "warehouse_in" :label "入库/装箱已确认" :required true
                                              :satisfied (boolean (:warehouse_in_confirmed pre)) :source "local_fact"})
             (required "payment") (conj {:code "payment" :label "提货款条件已确认" :required true
                                         :satisfied (boolean (:payment_confirmed pre)) :source "local_fact"})))))


(def ^:private preship-condition-catalog
  "发货前条件固定目录 (与 shipment-read-model 一致), 供只读汇总按条件维度聚合."
  [["fat" "适用FAT/SIT试验已批准"]
   ["remediation" "阻塞整改已关闭"]
   ["warehouse_in" "入库/装箱已确认"]
   ["payment" "提货款条件已确认"]])


(defn preship-readiness-summary
  "E04 发货前条件满足度只读汇总: 对已按 shipment-read-model 富化 :preship_checklist 的整项目 :shipments 读取时聚合,
   给出各发货前条件 (FAT/整改/入库/提货款) 的适用数与满足数分布及可放行比例; 只读派生, 不落库不投递,
   不构成任何门控 (真正的放行门控仍由 conditions-ready! 在写入时执行). 键名不带尾随问号."
  [shipments]
  (let [total (count shipments)
        has-cond (fn [s code] (some #(= code (:code %)) (:preship_checklist s)))
        cond-sat (fn [s code] (some #(and (= code (:code %)) (:satisfied %)) (:preship_checklist s)))
        ready (count (filterv #(every? :satisfied (:preship_checklist %)) shipments))
        released (count (filterv #(= "released" (:status %)) shipments))
        by-condition (mapv (fn [[code label]]
                             {:code code :label label
                              :applicable (count (filterv #(has-cond % code) shipments))
                              :satisfied (count (filterv #(cond-sat % code) shipments))})
                           preship-condition-catalog)]
    {:available (boolean (seq shipments))
     :total total
     :ready ready
     :blocked (- total ready)
     :released released
     :readiness-pct (rm/pct total ready)
     :by-condition by-condition}))


(defn attach-preship-readiness
  "把 preship-readiness-summary 挂到交付工作区读模型顶层 :preship_readiness; 读取时派生, 不改变任何逐条发货."
  [data]
  (assoc data :preship_readiness (preship-readiness-summary (:shipments data))))


(def ^:private shipment-status-catalog
  "发运签收生命周期固定状态目录 (与 shipping.clj 状态机一致), 供只读闭环汇总按状态维度聚合."
  [["draft" "草稿"]
   ["in_review" "放行审批中"]
   ["rejected" "放行被驳回"]
   ["released" "已放行待发运"]
   ["shipped" "已发运待签收"]
   ["received" "已签收"]
   ["conditional" "条件接收"]
   ["returned" "拒收退回"]])


(defn shipment-closure-summary
  "E05 发运放行与签收闭环只读汇总: 对整项目 :shipments 按发运生命周期状态读取时聚合,
   给出放行进度与签收闭环健康度; 只读派生, 不落库不投递, 不构成任何门控
   (放行/发运/签收仍由 shipping-ready!/decide-shipment!/dispatch!/receipt! 在写入时强制). 键名不带尾随问号."
  [shipments]
  (let [total (count shipments)
        freq (frequencies (map :status shipments))
        cnt (fn [k] (get freq k 0))
        draft (cnt "draft")
        in-review (cnt "in_review")
        rejected (cnt "rejected")
        released (cnt "released")
        shipped (cnt "shipped")
        received (cnt "received")
        conditional (cnt "conditional")
        returned (cnt "returned")
        released-or-beyond (+ released shipped received conditional returned)
        dispatched (+ shipped received conditional returned)
        in-transit (+ released shipped)
        exception (+ conditional returned)
        receipted (+ received conditional)
        closure-pct (rm/pct total received)
        receipt-pct (rm/pct released-or-beyond receipted)
        by-status (rm/freq-rows shipment-status-catalog :key cnt)]
    {:available (boolean (seq shipments))
     :total total
     :draft draft
     :in-review in-review
     :rejected rejected
     :released released
     :shipped shipped
     :received received
     :conditional conditional
     :returned returned
     :released-or-beyond released-or-beyond
     :dispatched dispatched
     :in-transit in-transit
     :exception exception
     :closure-pct closure-pct
     :receipt-pct receipt-pct
     :by-status by-status}))


(defn attach-shipment-closure
  "把 shipment-closure-summary 挂到交付工作区读模型顶层 :shipment_closure; 读取时派生, 不改变任何逐条发货."
  [data]
  (assoc data :shipment_closure (shipment-closure-summary (:shipments data))))


;; ── H11 售后交付遗留项 ─────────────────────────────────────────

(def service-status-catalog
  "售后遗留项生命周期状态与人读标签."
  [["open" "待处理"]
   ["in_review" "解决审核中"]
   ["closed" "已关闭"]
   ["rejected" "已驳回"]])


(defn service-read-model
  "只读派生售后遗留项剩余天数/逾期标记 (仅对未关闭的 open/in_review 计算, 已关闭或已驳回不再计逾期)."
  [today service]
  (let [open? (contains? #{"open" "in_review"} (:status service))
        days (when (and open? (:due_date service))
               (.between java.time.temporal.ChronoUnit/DAYS today (LocalDate/parse (:due_date service))))]
    (assoc service :service_days_left days
           :service_overdue (boolean (and open? (some? days) (neg? days))))))


(defn service-closure-summary
  "H11 售后交付遗留项闭环只读汇总: 对整项目 :service_cases (已 service-read-model enrich) 读取时聚合,
   给出遗留项整体关闭进度, 未决构成与逾期及按来源分布; 只读派生, 不落库不投递, 不构成任何门控
   (关闭仍由 resolve-service!/decide-service! 在写入时强制独立审核, 收尾是否阻塞仍由 closure-blockers 判定). 键名不带尾随问号."
  [services]
  (let [total (count services)
        freq (frequencies (map :status services))
        cnt (fn [k] (get freq k 0))
        open (cnt "open")
        in-review (cnt "in_review")
        closed (cnt "closed")
        rejected (cnt "rejected")
        unresolved-rows (filterv #(contains? #{"open" "in_review"} (:status %)) services)
        unresolved (count unresolved-rows)
        overdue-unresolved (count (filterv :service_overdue unresolved-rows))
        from-receipt (count (filterv #(= "receipt" (:source %)) services))
        from-manual (count (filterv #(= "manual_record" (:source %)) services))
        closure-pct (rm/pct total closed)
        nearest-due (when-let [ds (seq (remove nil? (map :due_date unresolved-rows)))] (first (sort ds)))
        by-status (rm/freq-rows service-status-catalog :key cnt)]
    {:available (boolean (seq services))
     :total total
     :open open
     :in-review in-review
     :closed closed
     :rejected rejected
     :unresolved unresolved
     :overdue-unresolved overdue-unresolved
     :from-receipt from-receipt
     :from-manual from-manual
     :closure-pct closure-pct
     :nearest-due nearest-due
     :by-status by-status}))


(defn attach-service-closure
  "把 service-closure-summary 挂到交付工作区读模型顶层 :service_closure; 读取时派生, 不改变任何逐条售后遗留项."
  [data]
  (assoc data :service_closure (service-closure-summary (:service_cases data))))


(defn- service-edate
  "取售后遗留项的登记日期. 数据库存储的 created_at 是 UTC 时间戳 (SQLite/MySQL 的 CURRENT_TIMESTAMP 均为 UTC), 而界面上所有日期口径 (due_date 与 LocalDate/now 的对比) 都是服务器本地时区; 先按 UTC 解析完整时间戳再换算到本地时区取日期, 避免本地零点至时区差小时内'当天登记'被算成已历时 1 天. 解析失败回退取前 10 位按本地日期解析, 再失败返回 nil."
  [service]
  (when-some [raw (:created_at service)]
    (let [s (str raw)]
      (or (try (-> (LocalDateTime/parse (subs s 0 (min 19 (count s)))
                                        (DateTimeFormatter/ofPattern "yyyy-MM-dd HH:mm:ss"))
                   (.atZone (ZoneOffset/UTC))
                   (.withZoneSameInstant (ZoneId/systemDefault))
                   (.toLocalDate))
            (catch Exception _))
          (try (LocalDate/parse (subs s 0 (min 10 (count s))))
               (catch Exception _))))))


(defn- service-turnaround
  "计算某售后遗留项的处理用时(天)与相对承诺期限的提前天数; 无登记日期返回 nil 用时. 未关闭项另给已逾期天数."
  [today service]
  (let [start (service-edate service)
        registered (when start (.between ChronoUnit/DAYS start today))
        due (when-some [raw (:due_date service)]
              (try (LocalDate/parse (str raw)) (catch Exception _ nil)))
        slack (when (and due start) (.between ChronoUnit/DAYS start due))
        overdue (when due
                  (let [n (.between ChronoUnit/DAYS due today)] (if (neg? n) 0 n)))]
    {:days-open registered
     :slack-days slack
     :overdue-days (if (contains? #{"open" "in_review"} (:status service)) overdue 0)}))


(defn service-turnaround-summary
  "H11 售后遗留项处理时限只读汇总: 对整项目 :service_cases (已 service-read-model enrich) 读取时聚合, 给出每条遗留项从登记到今天的已历时天数, 承诺期限允许多少天(slack), 以及未关闭项的已逾期天数; 再汇总 平均已历时/未关闭平均已历时/按承诺期限分段(<=7 天/8 至 30 天/>30 天/未设期限)与逾期处罚面.
   与 service-closure-summary 互补: 后者看关闭进度与状态构成, 本项看时间是否被拖住. 只读派生, 不落库不投递, 不改变任何售后状态或门控 (关闭仍由 resolve-service!/decide-service! 强制独立审核). 键名 kebab-case 无尾随问号."
  [today services]
  (let [rows (mapv (fn [svc] (merge svc (service-turnaround today svc))) services)
        total (count rows)
        unresolved (filterv #(contains? #{"open" "in_review"} (:status %)) rows)
        elapsed (keep :days-open rows)
        slack-bucket (fn [svc]
                       (let [s (:slack-days svc)]
                         (cond
                           (nil? s) "unspecified"
                           (<= s 7) "short"
                           (<= s 30) "medium"
                           :else "long")))
        bucket-count (fn [k] (count (filterv #(= k (slack-bucket %)) rows)))
        positive-slack (keep :slack-days rows)]
    {:available (pos? total)
     :total total
     :unresolved (count unresolved)
     :avg-days-open (rm/mean-int (count elapsed) (reduce + 0 elapsed))
     :avg-unresolved-days-open (rm/mean-int (count (keep :days-open unresolved))
                                            (reduce + 0 (keep :days-open unresolved)))
     :short-bucket (bucket-count "short")
     :medium-bucket (bucket-count "medium")
     :long-bucket (bucket-count "long")
     :unspecified-bucket (bucket-count "unspecified")
     :avg-slack-days (rm/mean-int (count positive-slack) (reduce + 0 positive-slack))
     :overdue-unresolved (count (filterv #(pos? (or (:overdue-days %) 0)) unresolved))}))


(defn attach-service-turnaround
  "把 service-turnaround-summary 挂到交付工作区读模型顶层 :service_turnaround; 读取时派生, 不改变任何逐条售后遗留项."
  [data]
  (assoc data :service_turnaround (service-turnaround-summary (LocalDate/now) (:service_cases data))))


(defn handover-timeliness-summary
  "E07 交底及时率只读汇总: 对整项目 :handovers (已 handover-read-model enrich) 读取时聚合,
   给出交底完成进度与按期率; 只读派生, 不落库不投递, 不构成任何门控
   (交底完成与逾期完成标记仍由 complete-handover! 在写入时按实际日期如实判定). 键名不带尾随问号."
  [handovers]
  (let [total (count handovers)
        open (filterv #(= "open" (:status %)) handovers)
        closed (filterv #(= "closed" (:status %)) handovers)
        overdue-open (filterv :handover_overdue open)
        open-pending (- (count open) (count overdue-open))
        completed-late (filterv :completed_late closed)
        completed-on-time (- (count closed) (count completed-late))
        on-time-pct (rm/pct (count closed) completed-on-time)
        nearest-deadline (when (seq open) (first (sort (map :deadline open))))
        by-state [{:key "open-pending" :label "待交底 (未逾期)" :count open-pending}
                  {:key "open-overdue" :label "待交底 (已逾期)" :count (count overdue-open)}
                  {:key "closed-on-time" :label "按期完成" :count completed-on-time}
                  {:key "closed-late" :label "逾期完成" :count (count completed-late)}]]
    {:available (boolean (seq handovers))
     :total total
     :open (count open)
     :closed (count closed)
     :overdue-open (count overdue-open)
     :completed-on-time completed-on-time
     :completed-late (count completed-late)
     :on-time-pct on-time-pct
     :nearest-deadline nearest-deadline
     :by-state by-state}))


(defn attach-handover-timeliness
  "把 handover-timeliness-summary 挂到交付工作区读模型顶层 :handover_timeliness; 读取时派生, 不改变任何逐条交底."
  [data]
  (assoc data :handover_timeliness (handover-timeliness-summary (:handovers data))))


;; ── E07 交底 ───────────────────────────────────────────────────

(defn create-handover!
  "发运登记后在同一事务内生成交底任务: 截止期 = 发运日 + 配置天数 (自然日, 工程默认2天)."
  [q project actor shipment config]
  (let [days (or (:handover_deadline_days config) 2)
        deadline (str (.plusDays (LocalDate/parse (:shipped_on shipment)) days))]
    (d/insert! q project actor "handover"
               {:code (str "HO-" (:code shipment)) :title (str "项目交底: " (:title shipment))
                :shipment_id (:id shipment) :shipped_on (:shipped_on shipment) :deadline deadline
                :deadline_days days :deadline_basis "calendar_days" :owner_id (:owner_id shipment)
                :crm_sync_status "not_configured"}
               "open")))


(defn complete-handover!
  "在期限内完成资料签交: 检查清单版本与文件清单 (项目内文档版本), 逾期完成如实标记."
  [svc actor id rid body]
  (d/mutate! svc actor id body "delivery.handover.completed" false
             (fn [q project]
               (g/input! body [:document_ids :checklist_note :completed_on])
               (let [handover (d/record! q project "handover" rid)
                     completed (d/actual-date! body :completed_on)
                     documents (g/evidence! q project (:document_ids body) true)
                     config (d/configuration q project)
                     late? (.isAfter (LocalDate/parse completed) (LocalDate/parse (:deadline handover)))]
                 (g/status! handover #{"open"})
                 (when (.isBefore (LocalDate/parse completed) (LocalDate/parse (:shipped_on handover)))
                   (r/fail! 400 "交底完成日期不能早于发运日期"))
                 (let [closed (d/change! q project handover "closed"
                                         {:document_ids documents :checklist_note (g/optional-text! body :checklist_note 1000)
                                          :completed_on completed :completed_late late? :completed_by (:user_id actor)
                                          :crm_sync_status "not_configured"})
                       lag (or (:site_lag_days config) 2)
                       start (str (.plusDays (LocalDate/parse completed) lag))]
                   ;; E08: 交底完成后按配置滞后期生成现场任务序列, 不下发 ERP.
                   (doseq [[seq-no key name] [[1 "positioning" "现场定位"] [2 "installation" "现场安装"]
                                              [3 "commissioning" "现场调试"] [4 "sat" "现场SAT"]]]
                     (d/insert! q project actor "site-task"
                                {:code (str "SITE-" (:code handover) "-" seq-no) :title (str name ": " (:title handover))
                                 :handover_id (:id handover) :shipment_id (:shipment_id handover) :sequence seq-no :task_key key
                                 :planned_start start :lag_days lag :owner_id (:owner_id handover)
                                 :erp_dispatch_status "not_configured" :crm_feedback_status "not_configured"}
                                "draft"))
                   closed)))))


(defn handover-read-model
  "只读派生交底剩余天数/逾期标记."
  [today handover]
  (let [deadline (LocalDate/parse (:deadline handover))
        days (.between java.time.temporal.ChronoUnit/DAYS today deadline)]
    (assoc handover :handover_days_left (when (= "open" (:status handover)) days)
           :handover_overdue (boolean (and (= "open" (:status handover)) (neg? days))))))


;; ── E08/E09 现场任务 ───────────────────────────────────────────

(defn start-site-task!
  "按序启动现场任务, 前序未完成不得开始, 实际日期不得晚于今天."
  [svc actor id rid body]
  (d/mutate! svc actor id body "delivery.site-task.started" false
             (fn [q project]
               (g/input! body [:actual_start :note])
               (let [task (d/record! q project "site-task" rid)
                     siblings (filter #(= (:handover_id task) (:handover_id %)) (d/records q project "site-task"))
                     prior (filter #(< (:sequence %) (:sequence task)) siblings)]
                 (g/status! task #{"draft"})
                 (when (some #(not= "closed" (:status %)) prior) (r/fail! 409 "前序现场任务尚未完成"))
                 (d/change! q project task "in_progress"
                            {:actual_start (d/actual-date! body :actual_start) :started_by (:user_id actor)
                             :note (g/optional-text! body :note 500)})))))


(defn complete-site-task!
  "以实际完成日期与现场证据关闭任务; 完成日期不早于开始日期."
  [svc actor id rid body]
  (d/mutate! svc actor id body "delivery.site-task.completed" false
             (fn [q project]
               (g/input! body [:actual_end :evidence_ids :result])
               (let [task (d/record! q project "site-task" rid)
                     end (d/actual-date! body :actual_end)]
                 (g/status! task #{"in_progress"})
                 (when (.isBefore (LocalDate/parse end) (LocalDate/parse (:actual_start task)))
                   (r/fail! 400 "完成日期不能早于开始日期"))
                 (d/change! q project task "closed"
                            {:actual_end end :result (g/optional-text! body :result 1000) :completed_by (:user_id actor)
                             :evidence_ids (g/evidence! q project (:evidence_ids body) true)})))))


(defn site-task-read-model
  "只读派生现场任务是否延误."
  [today task]
  (let [planned (LocalDate/parse (:planned_start task))]
    (assoc task :site_delayed (boolean (and (= "draft" (:status task)) (.isAfter today planned)))
           :site_days_to_start (when (= "draft" (:status task)) (.between java.time.temporal.ChronoUnit/DAYS today planned)))))


(defn site-task-progress-summary
  "E09 现场任务进度只读汇总: 对已按 site-task-read-model 富化的整项目 :site_tasks 读取时聚合,
   给出定位/安装/调试/SAT 现场任务序列的整体闭环健康度; 只读派生, 不落库不投递, 不构成任何门控. 键名不带尾随问号."
  [tasks]
  (let [closed (filterv #(= "closed" (:status %)) tasks)
        in-progress (filterv #(= "in_progress" (:status %)) tasks)
        draft (filterv #(= "draft" (:status %)) tasks)
        delayed (filterv :site_delayed tasks)
        open (remove #(= "closed" (:status %)) tasks)
        total (count tasks)
        by-key (mapv (fn [k]
                       (let [grp (filterv #(= k (:task_key %)) tasks)]
                         {:key k
                          :total (count grp)
                          :closed (count (filterv #(= "closed" (:status %)) grp))}))
                     ["positioning" "installation" "commissioning" "sat"])]
    {:available (boolean (seq tasks))
     :total total
     :closed (count closed)
     :in-progress (count in-progress)
     :draft (count draft)
     :delayed (count delayed)
     :closure-pct (rm/pct total (count closed))
     :earliest-open (when-let [ds (seq (remove nil? (map :planned_start open)))] (first (sort ds)))
     :by-key by-key}))


(defn attach-site-task-progress
  "把 site-task-progress-summary 挂到交付工作区读模型顶层 :site_task_progress; 读取时派生, 不改变任何逐条现场任务."
  [data]
  (assoc data :site_task_progress (site-task-progress-summary (:site_tasks data))))


;; ── E02/E03 试验执行闭环 (SIT/FAT/SAT) ────────────────────────

(def test-execution-types
  "试验类型固定目录 (SIT/FAT/SAT), 供只读汇总按类型聚合, 与 production/create-test! 的枚举一致."
  [["SIT" "系统集成试验"] ["FAT" "工厂验收试验"] ["SAT" "现场验收试验"]])


(defn test-execution-read-model
  "只读派生单个试验的必检准则通过情况. checks 镜像 criteria 且随结果登记带上 :required/:passed;
   未登记结果 (draft) 时无 checks, 按尚未通过计. 键名不带尾随问号, 读取时派生不落库."
  [test]
  (let [checks (:checks test)
        required-total (count (filterv :required (:criteria test)))
        required-passed (count (filterv #(and (:required %) (:passed %)) checks))
        recorded (boolean (seq checks))]
    (assoc test :test_criteria_required required-total
           :test_required_passed required-passed
           :test_results_recorded recorded
           :test_required_all_passed (boolean (and recorded (pos? required-total)
                                                   (>= required-passed required-total))))))


(defn test-execution-summary
  "E02/E03 试验执行闭环只读汇总: 对已按 test-execution-read-model 富化的整项目 :tests 读取时聚合,
   给出 SIT/FAT/SAT 试验从登记 -> 记录结果 -> 提交 -> 独立签核的整体闭环进度, 必检准则就绪度与分类型批准分布;
   只读派生, 不落库不投递, 不构成任何门控 (真正的门控仍由 prerequisites!/ready-test! 在写入时执行). 键名不带尾随问号."
  [tests]
  (let [total (count tests)
        status-count (fn [s] (count (filterv #(= s (:status %)) tests)))
        draft (status-count "draft")
        ready (status-count "ready")
        in-review (status-count "in_review")
        approved (status-count "approved")
        rejected (status-count "rejected")
        open (count (filterv #(contains? #{"draft" "ready" "in_review"} (:status %)) tests))
        results-recorded (count (filterv :test_results_recorded tests))
        required-ready (count (filterv :test_required_all_passed tests))
        closure-pct (rm/pct total approved)
        by-type (mapv (fn [[key label]]
                        (let [ts (filterv #(= key (:test_type %)) tests)
                              tp (count ts)
                              ta (count (filterv #(= "approved" (:status %)) ts))]
                          {:key key :label label :total tp :approved ta
                           :approved-pct (rm/pct tp ta)}))
                      test-execution-types)]
    {:available (boolean (seq tests))
     :total total
     :draft draft
     :ready ready
     :in-review in-review
     :approved approved
     :rejected rejected
     :open open
     :results-recorded results-recorded
     :required-ready required-ready
     :closure-pct closure-pct
     :by-type by-type}))


(defn attach-test-execution
  "把 test-execution-summary 挂到交付工作区读模型顶层 :test_execution; 读取时派生, 不改变任何逐条试验."
  [data]
  (assoc data :test_execution (test-execution-summary (:tests data))))


;; ── E02/E03 试验不合格整改闭环只读派生 ──────────────────────────

(defn- issue-tally
  "单个最新问题对所属试验整改计数的增量: 总数 +1, 按状态分未关闭/已关闭桶, 逾期未关闭另计 (与 issue-read-model 到期日口径一致)."
  [{:keys [total open closed overdue]} issue]
  (let [closed? (= "closed" (:status issue))
        overdue? (boolean (and (:due_date issue) (not closed?)
                               (not (.isAfter (LocalDate/parse (:due_date issue)) (LocalDate/now)))))
        total (or total 0) open (or open 0) closed (or closed 0) overdue (or overdue 0)]
    {:total (inc total)
     :open (if closed? open (inc open))
     :closed (if closed? (inc closed) closed)
     :overdue (if overdue? (inc overdue) overdue)}))


(defn remediation-rollup-by-test
  "按问题记录持久化的 source_test_id 反向聚合每个试验因必检不合格自动生成的整改问题: 总数/未关闭数/已关闭数/其中逾期未关闭数.
   问题状态变更会堆叠版本, 故先取每个问题编码的最新有效版本再分组, 避免重复计数; 未关闭即非 closed, 逾期复用与 issue-read-model 一致的到期日口径.
   只读派生不落库, 与风险/DQ/关口侧整改落实汇总对称, 键名不带尾随问号."
  [issues]
  (reduce (fn [acc issue]
            (if-let [tid (:source_test_id issue)]
              (update acc tid issue-tally issue)
              acc))
          {}
          (g/latest issues)))


(defn test-remediation-read-model
  "在试验记录上追加只读派生键: test_remediation_total/open/closed/overdue 为该试验因必检不合格自动生成的整改问题总数/未关闭数/已关闭数/其中逾期未关闭数,
   test_remediation_state 取 none(尚无整改问题) / pending(整改未全部关闭) / resolved(整改已全部关闭). 登记必检不合格才会生成问题, 故未通过前一般为 none;
   只读派生不落库, 不构成门控 (真正的门控仍由 ready-test! 在提交/签核时执行), 键名不带尾随问号."
  [rollup test]
  (let [{:keys [total open closed overdue]} (get rollup (:id test) {:total 0 :open 0 :closed 0 :overdue 0})
        state (cond
                (zero? total) "none"
                (pos? open) "pending"
                :else "resolved")]
    (assoc test :test_remediation_total total
           :test_remediation_open open
           :test_remediation_closed closed
           :test_remediation_overdue overdue
           :test_remediation_state state)))


(defn test-remediation-closure-summary
  "E02/E03 试验不合格整改闭环只读汇总: 对已按 test-remediation-read-model 富化的整项目 :tests 读取时聚合,
   给出存在整改问题的试验数, 其整改已全部关闭/仍有未关闭的试验数, 含逾期未关闭整改的试验数, 以及问题层面的总数/已关闭/未关闭与闭环率;
   只读派生, 不落库不投递, 不构成任何门控. 键名不带尾随问号."
  [tests]
  (let [with-rem (filterv #(pos? (:test_remediation_total % 0)) tests)
        tests-with (count with-rem)
        resolved-tests (count (filterv #(= "resolved" (:test_remediation_state %)) with-rem))
        pending-tests (count (filterv #(= "pending" (:test_remediation_state %)) with-rem))
        overdue-tests (count (filterv #(pos? (:test_remediation_overdue % 0)) with-rem))
        issue-total (reduce + 0 (map :test_remediation_total with-rem))
        issue-closed (reduce + 0 (map :test_remediation_closed with-rem))
        issue-open (- issue-total issue-closed)]
    {:available (pos? tests-with)
     :tests-with-remediation tests-with
     :resolved-tests resolved-tests
     :pending-tests pending-tests
     :overdue-tests overdue-tests
     :issue-total issue-total
     :issue-closed issue-closed
     :issue-open issue-open
     :closure-pct (rm/pct issue-total issue-closed)}))


(defn attach-test-remediation-closure
  "把 test-remediation-closure-summary 挂到交付工作区读模型顶层 :test_remediation_closure; 须在 test-remediation-read-model 之后调用, 读取时派生, 不改变任何逐条试验."
  [data]
  (assoc data :test_remediation_closure (test-remediation-closure-summary (:tests data))))
