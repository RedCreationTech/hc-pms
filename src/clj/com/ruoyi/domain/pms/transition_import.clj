(ns com.ruoyi.domain.pms.transition-import
  "面向无 MES/QMS/未全打通 ERP/汇联易 场景的过渡导入中心:
   1) ERP 齐套与缺件表 -> 更新冻结/过渡 BOM 与 erp_kitting 计划节点进度
   2) ERP 生产工单入库表 -> 更新绑定工单/WBS 的制造任务进度并向上卷积
   3) OA / 汇联易费用报销表 -> 按项目号自动归集至核算成本草稿版本 (按单号幂等去重)."
  (:require
    [clojure.string :as str]
    [com.ruoyi.domain.pms.delivery.store :as d]
    [com.ruoyi.domain.pms.finance-cost :as cost]
    [com.ruoyi.domain.pms.finance-money :as money]
    [com.ruoyi.domain.pms.governance.store :as g]
    [com.ruoyi.domain.pms.integration.codec :as codec]
    [com.ruoyi.domain.pms.kernel :as k]
    [com.ruoyi.domain.pms.planning.tasks :as tasks]
    [com.ruoyi.domain.pms.rules :as r])
  (:import
    (java.time
      LocalDate
      YearMonth)))


(defn- record-inbox!
  "将过渡导入批次登记进通用 pms_inbox 收件箱以保留完整审计与幂等去重键."
  [q project actor source entity-type batch-no payload-map]
  (let [encoded (codec/payload! payload-map)
        params (merge {:message_id (k/id)
                       :project_id (:project_id project)
                       :source source
                       :event_id batch-no
                       :entity_type entity-type
                       :external_key (str "transition:" entity-type ":" batch-no)
                       :source_revision 1
                       :received_by (:user_id actor)
                       :status "applied"}
                      encoded)]
    (when (q :integration/inbox-key params)
      (r/fail! 409 (str "导入批次号已存在: " batch-no "，请使用新批次号避免重复导入")))
    (q :integration/insert-inbox! params)
    (:message_id params)))


(defn- safe-int
  [v label min-v max-v]
  (let [n (cond (integer? v) v
                (number? v) (long (Math/round (double v)))
                (and (string? v) (re-matches #"[0-9]+(\.[0-9]+)?" (str/trim v)))
                (long (Math/round (Double/parseDouble (str/trim v))))
                :else nil)]
    (when-not (and (integer? n) (<= min-v n max-v))
      (r/fail! 400 (str label "必须是 " min-v " 至 " max-v " 的整数")))
    n))


(defn- write-feedback!
  "记录导入驱动的任务进度回写与反馈审计 (不降低已有进度)."
  [q project actor task pct status comment actual-date]
  (let [cur-pct (or (:percent_complete task) 0)
        new-pct (max cur-pct (min 100 (max 0 (int pct))))
        new-status (cond (= "done" (:status task)) "done"
                         (>= new-pct 100) "done"
                         (pos? new-pct) "in_progress"
                         :else status)
        remaining (if (= "done" new-status)
                    0
                    (max 1 (int (Math/ceil (* (max 1 (or (:duration_days task) 1))
                                              (/ (- 100 new-pct) 100.0))))))
        today (str (LocalDate/now))
        dt (or (when (and actual-date (re-matches #"[0-9]{4}-[0-9]{2}-[0-9]{2}" (str actual-date))
                          (not (pos? (compare (str actual-date) today))))
                 (str actual-date))
               today)
        actual-start (or (:actual_start task) (when (contains? #{"in_progress" "done"} new-status) dt))
        actual-end (when (= "done" new-status) (or (:actual_end task) dt))
        pid (:project_id project)
        cur-proj (q :pms/project {:project_id pid})
        cur-ver (:version cur-proj)
        existing-fb (some #(= cur-ver (:project_version %)) (q :planning/feedback {:project_id pid}))
        fb-ver (if existing-fb
                 (do (r/changed! (q :pms/touch-project! {:project_id pid :version cur-ver}))
                     (inc cur-ver))
                 cur-ver)
        record {:feedback_id (k/id)
                :project_id pid
                :task_id (:task_id task)
                :user_id (:user_id actor)
                :status new-status
                :percent_complete new-pct
                :remaining_days remaining
                :actual_start actual-start
                :actual_end actual-end
                :project_version fb-ver
                :comment comment}]
    (q :planning/create-feedback! record)
    (q :planning/task-progress! record)
    {:task_id (:task_id task)
     :wbs_code (:wbs_code task)
     :name (:name task)
     :percent_complete new-pct
     :status new-status}))


(defn import-erp-kitting!
  "ERP 齐套与缺件过渡导入: 更新或建立冻结 BOM 齐套率, 并同步回写 erp_kitting 计划节点进度."
  [svc actor id body]
  (r/object! body [:version :batch_no :reason :rows])
  (let [rows (:rows body)]
    (when-not (and (vector? rows) (<= 1 (count rows) 200))
      (r/fail! 400 "齐套导入行数须为 1 至 200 行"))
    (k/mutate! svc actor id ["pms:project:edit" "pms:delivery:edit"] body "transition.erp-kitting.imported"
               (fn [q project]
                 (let [batch-no (r/text! (or (not-empty (:batch_no body)) (str "KIT-" (subs (k/id) 0 8))) "批次号" 100 true)
                       reason (r/text! (or (:reason body) "ERP 齐套与缺件表过渡导入") "导入说明" 500 false)
                       msg-id (record-inbox! q project actor "erp" "material" batch-no
                                             {:batch_no batch-no :reason reason :row_count (count rows)})
                       all-tasks (vec (q :planning/tasks {:project_id id}))
                       by-wbs (into {} (map (juxt :wbs_code identity) all-tasks))
                       grouped (group-by #(r/text! (or (:bom_code %) "ERP-BOM-DEFAULT") "BOM编码" 100 true) rows)
                       boms (d/records q project "bom")
                       bom-by-code (into {} (map (juxt :code identity) boms))
                       bom-results (atom [])
                       task-results (atom [])]
                   (doseq [[bom-code items] grouped]
                     (let [normalized (mapv (fn [row]
                                              (let [req-qty (safe-int (:required_qty row) "需求数量" 1 100000000)
                                                    avail-qty (min req-qty (safe-int (:available_qty row) "齐套数量" 0 100000000))]
                                                {:code (r/text! (:material_code row) "物料编码" 100 true)
                                                 :name (r/text! (:material_name row) "物料名称" 200 true)
                                                 :quantity req-qty
                                                 :available_quantity avail-qty
                                                 :unit (r/text! (or (not-empty (:unit row)) "件") "计量单位" 30 true)
                                                 :complete (= avail-qty req-qty)}))
                                            items)
                           total (count normalized)
                           complete (count (filter :complete normalized))
                           pct (int (Math/round (/ (* 100.0 complete) (max 1 total))))
                           status (if (= complete total) "ready" "partial")
                           existing (get bom-by-code bom-code)
                           linked-wbs (some #(not-empty (:task_wbs %)) items)
                           linked-task (when linked-wbs (get by-wbs linked-wbs))
                           updated (if existing
                                     (d/change! q project existing status
                                                {:items (mapv #(select-keys % [:code :name :quantity :unit]) normalized)
                                                 :availability normalized
                                                 :complete_line_count complete
                                                 :required_line_count total
                                                 :kit_percent (double pct)
                                                 :kit_recorded_by (:user_id actor)
                                                 :external_source "erp_kitting_import"
                                                 :import_batch batch-no})
                                     (d/insert! q project actor "bom"
                                                {:code bom-code
                                                 :title (str "ERP 过渡齐套 BOM (" bom-code ")")
                                                 :task_id (:task_id linked-task)
                                                 :owner_id (:manager_id project)
                                                 :items (mapv #(select-keys % [:code :name :quantity :unit]) normalized)
                                                 :availability normalized
                                                 :complete_line_count complete
                                                 :required_line_count total
                                                 :kit_percent (double pct)
                                                 :kit_recorded_by (:user_id actor)
                                                 :external_sync_status "transition_imported"
                                                 :external_source "erp_kitting_import"
                                                 :import_batch batch-no}
                                                status))]
                       (swap! bom-results conj {:bom_id (:id updated) :code bom-code :status status
                                                :complete complete :total total :kit_percent pct})
                       (let [targets (cond
                                       linked-task (if (not= "summary" (:task_type linked-task)) [linked-task] [])
                                       :else (filterv #(and (= "erp_kitting" (:data_source_mode %))
                                                            (not= "summary" (:task_type %)))
                                                      all-tasks))]
                         (doseq [t targets]
                           (swap! task-results conj
                                  (write-feedback! q project actor t pct
                                                   (if (pos? pct) "in_progress" "todo")
                                                   (str "[ERP齐套过渡导入:" batch-no "] BOM " bom-code " 齐套 " complete "/" total " (" pct "%)")
                                                   nil))))))
                   {:batch_no batch-no
                    :inbox_message_id msg-id
                    :bom_count (count @bom-results)
                    :boms @bom-results
                    :updated_tasks @task-results})))))


(defn import-erp-work-orders!
  "ERP 生产工单入库过渡导入: 按 external_work_order 或 wbs_code 回写制造任务进度并触发向上卷积."
  [svc actor id body]
  (r/object! body [:version :batch_no :reason :rows])
  (let [rows (:rows body)]
    (when-not (and (vector? rows) (<= 1 (count rows) 200))
      (r/fail! 400 "工单导入行数须为 1 至 200 行"))
    (k/mutate! svc actor id ["pms:project:edit" "pms:project:query"] body "transition.erp-wo.imported" {:write? false}
               (fn [q project]
                 (r/editable! project)
                 (let [batch-no (r/text! (or (not-empty (:batch_no body)) (str "WO-" (subs (k/id) 0 8))) "批次号" 100 true)
                       reason (r/text! (or (:reason body) "ERP 生产工单入库表过渡导入") "导入说明" 500 false)
                       all-tasks (vec (q :planning/tasks {:project_id id}))
                       by-id (into {} (map (juxt :task_id identity) all-tasks))
                       by-wo (into {} (keep (fn [t] (when-let [wo (not-empty (:external_work_order t))] [wo t])) all-tasks))
                       by-wbs (into {} (map (juxt :wbs_code identity) all-tasks))
                       main? (tasks/main-plan-editor? q actor project)
                       msg-id (record-inbox! q project actor "erp" "field_progress" batch-no
                                             {:batch_no batch-no :reason reason :row_count (count rows)})
                       updated (atom [])
                       skipped (atom [])]
                   (doseq [row rows]
                     (let [wo-no (r/text! (or (:work_order_no row) "") "生产工单号" 100 false)
                           wbs (r/text! (or (:wbs_code row) "") "WBS编号" 64 false)
                           task (or (when (seq wo-no) (get by-wo wo-no))
                                    (when (seq wbs) (get by-wbs wbs)))]
                       (cond
                         (or (nil? task) (= "summary" (:task_type task)))
                         (swap! skipped conj {:work_order_no wo-no :wbs_code wbs :reason "未找到匹配的叶子任务"})

                         (not (or main?
                                  (when-let [sp (tasks/enclosing-subplan by-id task false)]
                                    (= (:user_id actor) (:subplan_owner_id sp)))))
                         (r/fail! 403 (str "无权更新工单对应任务: " (:wbs_code task)))

                         :else
                         (let [planned (safe-int (or (:planned_qty row) 1) "计划数量" 1 100000000)
                               completed (safe-int (or (:completed_qty row) (if (= "completed" (:receipt_status row)) planned 0)) "入库数量" 0 100000000)
                               st (or (not-empty (:receipt_status row)) (if (>= completed planned) "completed" "partial"))
                               pct (if (= "completed" st)
                                     100
                                     (min 99 (int (Math/round (/ (* 100.0 completed) planned)))))]
                           (swap! updated conj
                                  (assoc (write-feedback! q project actor task pct
                                                          (if (pos? pct) "in_progress" "todo")
                                                          (str "[ERP生产工单入库回写:" batch-no "] 工单 " (or (not-empty wo-no) "-")
                                                               " 入库 " completed "/" planned " (" pct "%)")
                                                          (:receipt_date row))
                                         :work_order_no wo-no))))))
                   {:batch_no batch-no
                    :inbox_message_id msg-id
                    :updated_count (count @updated)
                    :skipped_count (count @skipped)
                    :updated_tasks @updated
                    :skipped @skipped})))))


(defn- ensure-actual-version!
  "查找当前期间的核算草稿版本, 若无则自动建立一个草稿版本用于归集 OA/汇联易费用."
  [q project actor period]
  (let [existing (->> (q :finance/versions {:project_id (:project_id project)})
                      (filter #(and (= "actual" (:kind %)) (= period (:period %)) (= "draft" (:status %))))
                      (sort-by :version_no >)
                      first)]
    (if existing
      existing
      (let [members (q :pms/members {:project_id (:project_id project)})
            reviewer (or (first (remove #(= (:user_id actor) (:user_id %)) members))
                         (when (not= (:user_id actor) (:manager_id project)) {:user_id (:manager_id project)})
                         (first (remove #(= (:user_id actor) (:user_id %)) (q :pms/users {}))))
            reviewer-id (or (:user_id reviewer) (:user_id actor))
            ver {:version_id (k/id)
                 :project_id (:project_id project)
                 :kind "actual"
                 :period period
                 :currency "CNY"
                 :revenue_minor 0
                 :name (str "OA/汇联易费用归集核算 (" period ")")
                 :submitted_by (:user_id actor)
                 :reviewer_id reviewer-id}
            ver (assoc ver :version_no (:next_no (q :finance/next-version ver)))]
        (q :finance/insert-version! ver)
        (cost/version! q (:project_id project) (:version_id ver))))))


(defn import-oa-expenses!
  "OA / 汇联易费用报销过渡导入: 按项目号自动归集至核算草稿版本, 按单号 source_ref 幂等去重."
  [svc actor id body]
  (r/object! body [:version :period :batch_no :reason :rows])
  (let [rows (:rows body)
        period (r/text! (or (not-empty (:period body)) (str (YearMonth/now))) "核算期间" 7 true)]
    (when-not (re-matches #"[0-9]{4}-[0-9]{2}" period)
      (r/fail! 400 "核算期间格式必须为 YYYY-MM"))
    (try (YearMonth/parse period) (catch Exception _ (r/fail! 400 "核算期间无效")))
    (when-not (and (vector? rows) (<= 1 (count rows) 200))
      (r/fail! 400 "报销导入行数须为 1 至 200 行"))
    (k/mutate! svc actor id ["pms:finance:edit" "pms:project:edit"] body "transition.oa-expense.imported"
               (fn [q project]
                 (cost/period-open! q period)
                 (let [batch-no (r/text! (or (not-empty (:batch_no body)) (str "HLY-" (subs (k/id) 0 8))) "批次号" 100 true)
                       reason (r/text! (or (:reason body) "OA/汇联易报销费用过渡归集") "导入说明" 500 false)
                       msg-id (record-inbox! q project actor "oa" "cost" batch-no
                                             {:batch_no batch-no :period period :reason reason :row_count (count rows)})
                       ver (ensure-actual-version! q project actor period)
                       existing-entries (q :finance/entries {:project_id id :version_id (:version_id ver)})
                       seen-refs (atom (set (keep :source_ref existing-entries)))
                       imported (atom [])
                       skipped (atom [])
                       total-minor (atom 0)]
                   (doseq [row rows]
                     (let [voucher (r/text! (:voucher_no row) "报销单号" 100 true)
                           source-sys (r/text! (or (not-empty (:source_system row)) "汇联易") "来源系统" 40 false)
                           cat (or (not-empty (:category row)) "travel")
                           cat (if (contains? cost/categories cat) cat "other")
                           amt-minor (money/amount! (str (:amount row)) "报销金额")
                           emp (r/text! (or (:employee_name row) "") "报销人" 60 false)
                           lbl (str "[" source-sys "] "
                                    (r/text! (:label row) "费用摘要" 140 true)
                                    (when (seq emp) (str " · " emp)))]
                       (if (contains? @seen-refs voucher)
                         (swap! skipped conj {:voucher_no voucher :reason "单号已导入，自动去重跳过"})
                         (let [entry {:entry_id (k/id)
                                      :project_id id
                                      :version_id (:version_id ver)
                                      :category cat
                                      :label (subs lbl 0 (min 200 (count lbl)))
                                      :amount_minor amt-minor
                                      :change_code nil
                                      :source_ref voucher}]
                           (q :finance/insert-entry! entry)
                           (swap! seen-refs conj voucher)
                           (swap! total-minor + amt-minor)
                           (swap! imported conj {:voucher_no voucher :category cat :amount (money/money amt-minor)})))))
                   {:batch_no batch-no
                    :inbox_message_id msg-id
                    :version_id (:version_id ver)
                    :period period
                    :imported_count (count @imported)
                    :skipped_count (count @skipped)
                    :total_amount (money/money @total-minor)
                    :imported @imported
                    :skipped @skipped})))))
