(ns com.ruoyi.domain.pms.delivery.export-request
  "E06 国际项目出口申请与交付物 (本地侧).
   创建出口申请表 -> 绑定包装箱明细证据文档提交独立审批 -> 质量/独立审核人批准或驳回.
   外部 OA 审批回执仍待合同, 本地如实标注 not_configured."
  (:require
    [com.ruoyi.domain.pms.delivery.store :as d]
    [com.ruoyi.domain.pms.governance.store :as g]
    [com.ruoyi.domain.pms.rules :as r]))


(def kind
  "交付对象类型: 国际项目出口申请."
  "export-request")


(defn- units!
  "校验 1 到 10 个相关经营单元标签."
  [units]
  (when-not (and (vector? units) (<= 1 (count units) 10))
    (r/fail! 400 "请至少选择 1 个相关经营单元（最多 10 个）"))
  (vec (distinct (map #(r/text! % "经营单元" 60 true) units))))


(defn create!
  "创建国际项目出口申请草稿."
  [svc actor id _ body]
  (d/mutate! svc actor id body "delivery.export-request.created" false
             (fn [q project]
               (g/input! body [:code :title :customer_name :sap_order_no :planned_factory_date
                               :confirmed_factory_date :equipment_detail :business_units
                               :packing_list_note :owner_id :task_id :evidence_ids])
               (when (seq (:task_id body))
                 (when-not (q :planning/task {:project_id (:project_id project) :task_id (:task_id body)})
                   (r/fail! 404 "关联任务不存在或不属于本项目")))
               (d/insert! q project actor kind
                          {:code (g/text! body :code 100)
                           :title (g/text! body :title 200)
                           :customer_name (g/text! body :customer_name 200)
                           :sap_order_no (g/text! body :sap_order_no 100)
                           :planned_factory_date (g/date! body :planned_factory_date)
                           :confirmed_factory_date (when (seq (:confirmed_factory_date body))
                                                     (g/date! body :confirmed_factory_date))
                           :equipment_detail (g/text! body :equipment_detail 2000)
                           :business_units (units! (:business_units body))
                           :packing_list_note (g/optional-text! body :packing_list_note 1000)
                           :owner_id (d/owner! q project (:owner_id body))
                           :task_id (when (seq (:task_id body)) (:task_id body))
                           :evidence_ids (g/evidence! q project (vec (:evidence_ids body)) false)
                           :oa_sync_status "not_configured"}
                          "draft"))))


(defn submit!
  "冻结出口申请并提交独立审核 (须绑定包装箱明细等受控文档证据)."
  [svc actor id rid body]
  (d/mutate! svc actor id body "delivery.export-request.submitted" false
             (fn [q project]
               (g/input! body [:reviewer_id :evidence_ids])
               (d/submit! q project actor (d/record! q project kind rid) body))))


(defn decide!
  "独立审核人批准或驳回出口申请."
  [svc actor id rid body]
  (d/decide-endpoint! svc actor id rid body "delivery.export-request.decided" kind "approved" nil))


(defn summary
  "只读统计国际项目出口申请状态分布."
  [rows]
  {:total (count rows)
   :draft (count (filter #(= "draft" (:status %)) rows))
   :in_review (count (filter #(= "in_review" (:status %)) rows))
   :approved (count (filter #(= "approved" (:status %)) rows))
   :rejected (count (filter #(= "rejected" (:status %)) rows))
   :oa_sync_status "not_configured"})
