(ns com.ruoyi.domain.pms.delivery.procurement
  "D07 采购分类追踪与供应商交期反馈 (本地侧).
   按长周期/关键件/外协/自制/原材料/标准件六类追踪采购订单到货进度与延期预警.
   外部 SRM/SAP 实时回执仍待合同, 本地如实标注 not_configured."
  (:require
    [com.ruoyi.domain.pms.delivery.store :as d]
    [com.ruoyi.domain.pms.governance.store :as g]
    [com.ruoyi.domain.pms.rules :as r])
  (:import
    (java.time
      LocalDate)))


(def kind
  "交付对象类型: 采购分类追踪."
  "procurement")


(def categories
  #{"long_lead" "key_part" "outsourced" "in_house" "raw_material" "standard"})


(defn- parse-item
  "校验单条采购明细行."
  [item]
  (r/object! item [:code :name :quantity :unit])
  (let [qty (:quantity item)]
    (when-not (and (integer? qty) (<= 1 qty 1000000000))
      (r/fail! 400 "采购数量必须为正整数"))
    {:code (g/text! item :code 100)
     :name (g/text! item :name 200)
     :quantity qty
     :received_quantity 0
     :unit (g/text! item :unit 30)}))


(defn- items!
  "校验 1 到 200 条不重复编码的采购行."
  [items]
  (when-not (and (vector? items) (<= 1 (count items) 200))
    (r/fail! 400 "采购明细需要 1 到 200 行"))
  (let [rows (mapv parse-item items)]
    (when-not (= (count rows) (count (set (map :code rows))))
      (r/fail! 400 "采购物料编码不得重复"))
    rows))


(defn create!
  "登记采购分类追踪记录."
  [svc actor id _ body]
  (d/mutate! svc actor id body "delivery.procurement.created" false
             (fn [q project]
               (g/input! body [:code :title :category :supplier :po_no :owner_id :promised_date :node_id :material_request_id :items])
               (when (seq (:node_id body))
                 (when-not (q :pms/node {:project_id (:project_id project) :node_id (:node_id body)})
                   (r/fail! 404 "结构节点不存在或不属于本项目")))
               (when (seq (:material_request_id body))
                 (d/record! q project "material" (:material_request_id body)))
               (d/insert! q project actor kind
                          {:code (g/text! body :code 100)
                           :title (g/text! body :title 200)
                           :category (g/enum! (:category body) categories "category")
                           :supplier (g/text! body :supplier 200)
                           :po_no (g/text! body :po_no 100)
                           :owner_id (d/owner! q project (:owner_id body))
                           :promised_date (g/date! body :promised_date)
                           :node_id (when (seq (:node_id body)) (:node_id body))
                           :material_request_id (when (seq (:material_request_id body)) (:material_request_id body))
                           :items (items! (:items body))
                           :feedback_history []
                           :srm_sync_status "not_configured"}
                          "open"))))


(defn- apply-received
  "核对并累加/更新每行实到数量, 禁止超收."
  [orig updates]
  (when-not (vector? updates)
    (r/fail! 400 "received_items 必须是数组"))
  (let [by-code (into {} (map (fn [u]
                                (r/object! u [:code :received_quantity])
                                (let [q (:received_quantity u)]
                                  (when-not (and (integer? q) (<= 0 q 1000000000))
                                    (r/fail! 400 "实到数量必须是非负整数"))
                                  [(g/text! u :code 100) q]))
                              updates))]
    (mapv (fn [item]
            (if (contains? by-code (:code item))
              (let [rq (get by-code (:code item))]
                (when (> rq (:quantity item))
                  (r/fail! 400 (str "物料 " (:code item) " 实到数量不能超过采购数量")))
                (assoc item :received_quantity rq))
              item))
          orig)))


(defn feedback!
  "登记供应商交期调整或到货进度反馈."
  [svc actor id rid body]
  (d/mutate! svc actor id body "delivery.procurement.feedback" false
             (fn [q project]
               (g/input! body [:received_items :promised_date :actual_arrival_date :note])
               (let [record (d/record! q project kind rid)
                     _ (g/status! record #{"open" "in_progress"})
                     new-items (if (seq (:received_items body))
                                 (apply-received (:items record) (:received_items body))
                                 (:items record))
                     all-received? (every? #(>= (:received_quantity % 0) (:quantity %)) new-items)
                     any-received? (some #(pos? (:received_quantity % 0)) new-items)
                     next-status (cond all-received? "received" any-received? "in_progress" :else (:status record))
                     promised (if (seq (:promised_date body)) (g/date! body :promised_date) (:promised_date record))
                     actual (when (seq (:actual_arrival_date body)) (d/actual-date! body :actual_arrival_date))
                     entry {:at (str (LocalDate/now)) :by (:user_id actor)
                            :promised_date promised :actual_arrival_date actual
                            :note (g/optional-text! body :note 500)}]
                 (d/change! q project record next-status
                            (cond-> {:items new-items :promised_date promised
                                     :feedback_history (conj (vec (:feedback_history record)) entry)}
                              actual (assoc :actual_arrival_date actual)))))))


(defn read-model
  "只读派生每条采购追踪的到货率与延期标志."
  [today record]
  (let [items (:items record)
        total (reduce + 0 (map :quantity items))
        got (reduce + 0 (map #(or (:received_quantity %) 0) items))
        pct (if (pos? total) (int (Math/round (/ (* 100.0 got) total))) 0)
        delayed? (boolean (and (not= "received" (:status record))
                               (seq (:promised_date record))
                               (.isBefore (LocalDate/parse (:promised_date record)) today)))]
    (assoc record :received_pct pct :delayed delayed?)))


(defn summary
  "只读聚合六类采购追踪汇总与延期数."
  [rows]
  {:total (count rows)
   :open (count (filter #(= "open" (:status %)) rows))
   :in_progress (count (filter #(= "in_progress" (:status %)) rows))
   :received (count (filter #(= "received" (:status %)) rows))
   :delayed (count (filter :delayed rows))
   :by_category (into {} (for [c categories]
                           [c (count (filter #(= c (:category %)) rows))]))
   :srm_sync_status "not_configured"})
