(ns com.ruoyi.domain.pms.delivery.order-match
  "A06 订单/订单行接收与物料匹配任务 (本地侧).
   创建订单行时自动在 pms_plan_task 派生归属责任人的物料匹配任务;
   逐行确认匹配结果且全部完成后自动推进该任务为已完成.
   外部 CRM/SAP 订单回执仍待合同, 本地统一标注 not_configured."
  (:require
    [clojure.string :as str]
    [com.ruoyi.domain.pms.delivery.store :as d]
    [com.ruoyi.domain.pms.governance.store :as g]
    [com.ruoyi.domain.pms.kernel :as k]
    [com.ruoyi.domain.pms.rules :as r]))


(def kind
  "交付对象类型: 订单行与物料匹配."
  "order-match")


(def sources #{"local" "crm" "sap"})
(def match-statuses #{"matched" "substitute" "unmatched"})


(defn- parse-item
  "校验并规范化单条订单行."
  [item]
  (r/object! item [:line_no :material_code :material_name :quantity :unit :unit_price])
  (let [qty (:quantity item)]
    (when-not (and (integer? qty) (<= 1 qty 1000000000))
      (r/fail! 400 "订单行数量必须为正整数"))
    (cond-> {:line_no (g/text! item :line_no 50)
             :material_code (g/text! item :material_code 100)
             :material_name (g/text! item :material_name 200)
             :quantity qty
             :unit (g/text! item :unit 30)
             :match_status "unmatched"}
      (not-empty (str (or (:unit_price item) "")))
      (assoc :unit_price (g/text! item :unit_price 30)))))


(defn- items!
  "校验 1 到 200 条不重复行号的订单行."
  [items]
  (when-not (and (vector? items) (<= 1 (count items) 200))
    (r/fail! 400 "订单行清单需要 1 到 200 行"))
  (let [rows (mapv parse-item items)]
    (when-not (= (count rows) (count (set (map :line_no rows))))
      (r/fail! 400 "订单行号不得重复"))
    rows))


(defn- spawn-match-task!
  "在主节点下自动派生 PM 物料匹配任务 (幂等使用 OM-<order_no>)."
  [q project order-no owner-id]
  (let [wbs (str "OM-" order-no)
        existing (q :planning/task-code {:project_id (:project_id project) :wbs_code wbs})]
    (if existing
      (:task_id existing)
      (let [nodes (q :pms/nodes {:project_id (:project_id project)})
            main-node (first (filter #(= "main" (:node_type %)) nodes))
            tid (k/id)]
        (q :planning/create-task!
           {:task_id tid :project_id (:project_id project) :parent_id nil
            :wbs_code wbs :name (str "项目物料匹配: " order-no)
            :task_type "task" :duration_days 3 :owner_id owner-id
            :start_date (or (:start_date project) (str (java.time.LocalDate/now)))
            :description (str "由订单行接收自动派生, 完成订单 " order-no " 的物料匹配确认")
            :source_type "order_match" :source_id order-no
            :node_id (:node_id main-node) :stage_code "S1" :required_skills nil})
        tid))))


(defn create!
  "登记订单与订单行并自动派生 PM 物料匹配任务."
  [svc actor id _ body]
  (d/mutate! svc actor id body "delivery.order-match.created" false
             (fn [q project]
               (g/input! body [:order_no :customer_po :product_line :source :owner_id :items])
               (let [order-no (g/text! body :order_no 100)
                     source (g/enum! (or (:source body) "local") sources "source")
                     owner-id (d/owner! q project (:owner_id body))
                     rows (items! (:items body))
                     task-id (spawn-match-task! q project order-no owner-id)]
                 (d/insert! q project actor kind
                            {:code order-no :order_no order-no
                             :customer_po (g/optional-text! body :customer_po 100)
                             :product_line (g/text! body :product_line 100)
                             :source source :owner_id owner-id
                             :items rows :match_task_id task-id
                             :erp_sync_status "not_configured"}
                            "open")))))


(defn- apply-matches!
  "将逐行匹配结果合并到原订单行."
  [orig matches]
  (when-not (and (vector? matches) (seq matches))
    (r/fail! 400 "必须提供至少一条匹配确认结果"))
  (let [by-line (into {} (map (fn [m]
                                (r/object! m [:line_no :matched_code :match_status :erp_ref :note])
                                [(g/text! m :line_no 50)
                                 {:matched_code (g/optional-text! m :matched_code 100)
                                  :match_status (g/enum! (:match_status m) match-statuses "match_status")
                                  :erp_ref (g/optional-text! m :erp_ref 100)
                                  :note (g/optional-text! m :note 500)}])
                              matches))]
    (mapv (fn [item]
            (if-let [u (get by-line (:line_no item))]
              (merge item u)
              item))
          orig)))


(defn confirm!
  "确认订单行物料匹配结果; 全部完成时自动闭环关联计划任务."
  [svc actor id rid body]
  (d/mutate! svc actor id body "delivery.order-match.confirmed" false
             (fn [q project]
               (g/input! body [:matches :note])
               (let [record (d/record! q project kind rid)
                     _ (g/status! record #{"open" "in_progress"})
                     updated-items (apply-matches! (:items record) (:matches body))
                     all-done? (every? #(contains? #{"matched" "substitute"} (:match_status %)) updated-items)
                     next-status (if all-done? "approved" "in_progress")
                     today (str (java.time.LocalDate/now))]
                 (when (and all-done? (:match_task_id record))
                   (q :planning/task-progress!
                      {:project_id (:project_id project) :task_id (:match_task_id record)
                       :status "done" :percent_complete 100 :remaining_days 0
                       :actual_start today :actual_end today}))
                 (d/change! q project record next-status
                            {:items updated-items
                             :matched_by (:user_id actor)
                             :matched_on today
                             :note (g/optional-text! body :note 1000)})))))


(defn summary
  "只读统计订单行接收与物料匹配进度."
  [rows]
  (let [all-items (mapcat :items rows)
        matched-lines (count (filter #(contains? #{"matched" "substitute"} (:match_status %)) all-items))]
    {:total (count rows)
     :open (count (filter #(= "open" (:status %)) rows))
     :in_progress (count (filter #(= "in_progress" (:status %)) rows))
     :approved (count (filter #(= "approved" (:status %)) rows))
     :total_lines (count all-items)
     :matched_lines matched-lines
     :erp_sync_status "not_configured"}))
