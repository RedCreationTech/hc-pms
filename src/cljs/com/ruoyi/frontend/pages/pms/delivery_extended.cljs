(ns com.ruoyi.frontend.pages.pms.delivery-extended
  "蓝图偏差追平扩展工作台: A06 订单行物料匹配, D07 采购分类追踪, E06 国际出口申请, B18 交期变更与项目解冻."
  (:require
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [com.ruoyi.frontend.pages.pms.widgets :as w]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def proc-cat-labels
  {"long_lead" "长周期件" "key_part" "关键件" "outsourced" "外协件"
   "in_house" "自制件" "raw_material" "原材料" "standard" "标准件"})


(def status-labels
  {"open" "待处理" "in_progress" "进行中" "approved" "已批准" "draft" "草稿"
   "in_review" "待审批" "rejected" "已驳回" "received" "已到齐"})


(def status-colors
  {"open" "blue" "in_progress" "processing" "approved" "green" "draft" "default"
   "in_review" "orange" "rejected" "red" "received" "green"})


(defn- state-tag
  [s]
  [antd/tag {:color (get status-colors s "default")} (get status-labels s s)])


(defn- parse-lines
  "将逗号分隔多行文本 (编码,名称,数量,单位) 解析为结构化数组."
  [text]
  (->> (str/split-lines (or text ""))
       (map str/trim)
       (remove str/blank?)
       (mapv (fn [ln]
               (let [[c n q u] (map str/trim (str/split ln #"[,，]"))]
                 {:code (or c "") :name (or n "") :quantity (js/parseInt (or q "1") 10) :unit (or u "件")})))))


(defn- parse-order-lines
  "将每行 (行号,物料编码,物料名称,数量,单位) 解析为订单行数组."
  [text]
  (->> (str/split-lines (or text ""))
       (map str/trim)
       (remove str/blank?)
       (mapv (fn [ln]
               (let [[l c n q u] (map str/trim (str/split ln #"[,，]"))]
                 {:line_no (or l "") :material_code (or c "") :material_name (or n "")
                  :quantity (js/parseInt (or q "1") 10) :unit (or u "台")})))))


(defn- can-review?
  [{:keys [options approve?]} row]
  (let [uid (:currentUserId options)]
    (and approve? (= "in_review" (:status row))
         (= uid (:reviewer_id row)) (not= uid (:submitted_by row)))))


(defn- order-match-dialog
  [{:keys [base options]}]
  {:title "登记订单行并派生匹配任务" :path (str base "/order-matches")
   :initial {:source "sap" :lines_text "10,MAT-001,双行星搅拌主机,1,台\n20,MAT-002,PLC主控柜,1,套"}
   :description "登记订单行后系统自动派生 PM 物料匹配任务; 外部 CRM/SAP 回执尚未接入."
   :transform (fn [d] (-> d (dissoc :lines_text) (assoc :items (parse-order-lines (:lines_text d)))))
   :fields [{:key :order_no :label "订单编号" :required? true}
            {:key :customer_po :label "客户 PO 号"}
            {:key :product_line :label "所属产品线" :required? true}
            {:key :source :label "订单来源" :type :select :required? true
             :options [{:value "local" :label "本地登记"} {:value "crm" :label "CRM（待对接）"} {:value "sap" :label "ERP/SAP（待对接）"}]}
            {:key :owner_id :label "匹配责任人" :type :select :required? true :options (w/user-options (:users options))}
            {:key :lines_text :label "订单行（每行：行号,编码,名称,数量,单位）" :type :textarea :required? true}]})


(defn- order-confirm-dialog
  [{:keys [base]} row]
  {:title "确认订单行物料匹配" :path (str base "/order-matches/" (:id row) "/confirm")
   :initial {:note "已在本地完成物料匹配核对"}
   :description "确认后若全部订单行均已匹配/替代, 自动将关联计划任务推进为已完成."
   :transform (fn [d]
                {:note (:note d)
                 :matches (mapv (fn [it]
                                  {:line_no (:line_no it) :matched_code (:material_code it)
                                   :match_status "matched" :erp_ref (or (:erp_ref d) "")})
                                (:items row))})
   :fields [{:key :erp_ref :label "参考匹配单号（选填）"}
            {:key :note :label "匹配说明" :type :textarea}]})


(defn order-match-section
  "A06 订单行接收与物料匹配工作台."
  [{:keys [model editable? open!] :as ctx}]
  (let [sv (:order_match_summary model)]
    [shared/panel "订单行与物料匹配 (A06)" "登记订单行自动派生匹配任务; 全部确认后自动闭环任务 · ERP 同步未接入"
     (when editable?
       [antd/button {:type "primary" :on-click #(open! (order-match-dialog ctx))} "登记订单行"])
     [:div {:style {:display "grid" :gap 12}}
      [antd/space {:wrap true}
       [antd/tag {:color "blue"} (str "订单单据 " (:total sv 0))]
       [antd/tag {:color (if (pos? (+ (:open sv 0) (:in_progress sv 0))) "orange" "default")} (str "待匹配 " (+ (:open sv 0) (:in_progress sv 0)))]
       [antd/tag {:color "green"} (str "已批准 " (:approved sv 0))]
       [antd/tag (str "匹配行 " (:matched_lines sv 0) " / " (:total_lines sv 0))]
       [antd/tag {:color "default"} "ERP回执: 待合同"]]
      [w/record-table (:order_matches model)
       [(w/text-column :order_no "订单编号")
        (w/text-column :product_line "产品线")
        (w/text-column :source "来源")
        {:title "匹配进度" :key "cnt" :width 110
         :render (fn [_ r]
                   (let [items (js->clj (aget r "items") :keywordize-keys true)
                         done (count (filter #(contains? #{"matched" "substitute"} (:match_status %)) items))]
                     (str done " / " (count items))))}
        {:title "状态" :dataIndex "status" :width 100 :render #(r/as-element [state-tag %])}]
       (fn [row]
         (when (and editable? (contains? #{"open" "in_progress"} (:status row)))
           [w/edit-button "一键确认匹配" #(open! (order-confirm-dialog ctx row))]))]]]))


(defn- procurement-dialog
  [{:keys [base options]}]
  {:title "新增采购分类追踪" :path (str base "/procurements")
   :initial {:category "long_lead" :lines_text "MTR-01,防爆主电机,2,台"}
   :description "按长周期/关键件/外协/自制/原材料/标准件六类追踪到货进度; SRM/SAP 实时回执未接入."
   :transform (fn [d] (-> d (dissoc :lines_text) (assoc :items (parse-lines (:lines_text d)))))
   :fields [{:key :code :label "追踪编号" :required? true}
            {:key :title :label "采购标题" :required? true}
            {:key :category :label "采购分类" :type :select :required? true
             :options (mapv (fn [[v l]] {:value v :label l}) proc-cat-labels)}
            {:key :supplier :label "供应商" :required? true}
            {:key :po_no :label "采购订单号 (PO)" :required? true}
            {:key :promised_date :label "承诺交期" :type :date :required? true}
            {:key :owner_id :label "跟单责任人" :type :select :required? true :options (w/user-options (:users options))}
            {:key :lines_text :label "明细（每行：编码,名称,数量,单位）" :type :textarea :required? true}]})


(defn- procurement-feedback-dialog
  [{:keys [base]} row]
  {:title "登记到货与交期反馈" :path (str base "/procurements/" (:id row) "/feedback")
   :initial {:promised_date (:promised_date row) :note "供应商确认交期与到货数量"}
   :transform (fn [d]
                {:promised_date (:promised_date d)
                 :actual_arrival_date (:actual_arrival_date d)
                 :note (:note d)
                 :received_items (mapv #(hash-map :code (:code %) :received_quantity (:quantity %))
                                       (:items row))})
   :fields [{:key :promised_date :label "调整承诺交期" :type :date}
            {:key :actual_arrival_date :label "实际到货日期" :type :date}
            {:key :note :label "反馈说明（提交即按全额到齐登记）" :type :textarea}]})


(defn procurement-section
  "D07 采购分类追踪与供应商交期反馈工作台."
  [{:keys [model editable? open!] :as ctx}]
  (let [sv (:procurement_summary model)]
    [shared/panel "采购分类追踪 (D07)" "六类采购 PO 进度、承诺交期与延期预警 · SRM/SAP 实时同步未接入"
     (when editable?
       [antd/button {:type "primary" :on-click #(open! (procurement-dialog ctx))} "新增采购追踪"])
     [:div {:style {:display "grid" :gap 12}}
      [antd/space {:wrap true}
       [antd/tag {:color "blue"} (str "采购单 " (:total sv 0))]
       [antd/tag {:color "green"} (str "已到齐 " (:received sv 0))]
       [antd/tag {:color (if (pos? (:delayed sv 0)) "red" "default")} (str "交期延期 " (:delayed sv 0))]
       [antd/tag {:color "default"} "SRM回执: 待合同"]]
      [w/record-table (:procurements model)
       [(w/text-column :code "编号")
        (w/text-column :title "标题")
        {:title "分类" :dataIndex "category" :width 100 :render #(get proc-cat-labels % %)}
        (w/text-column :supplier "供应商")
        (w/text-column :po_no "PO号")
        (w/text-column :promised_date "承诺交期")
        {:title "到货率" :dataIndex "received_pct" :width 120
         :render #(r/as-element [antd/progress {:percent (or % 0) :size "small"}])}
        {:title "延期" :dataIndex "delayed" :width 80
         :render #(r/as-element (if % [antd/tag {:color "red"} "已延期"] [antd/tag {:color "green"} "正常"]))}
        {:title "状态" :dataIndex "status" :width 95 :render #(r/as-element [state-tag %])}]
       (fn [row]
         (when (and editable? (contains? #{"open" "in_progress"} (:status row)))
           [w/edit-button "登记到货" #(open! (procurement-feedback-dialog ctx row))]))]]]))


(defn- export-dialog
  [{:keys [base options governance]}]
  {:title "新建国际项目出口申请" :path (str base "/export-requests")
   :initial {:business_units ["整线装备BU"]}
   :description "海外项目出厂前发起出口审批并绑定包装箱明细受控文档; OA 审批回执未接入."
   :fields [{:key :code :label "出口申请编号" :required? true}
            {:key :title :label "申请标题" :required? true}
            {:key :customer_name :label "海外客户名称" :required? true}
            {:key :sap_order_no :label "SAP 订单号" :required? true}
            {:key :planned_factory_date :label "计划出厂日期" :type :date :required? true}
            {:key :confirmed_factory_date :label "确认出厂日期" :type :date}
            {:key :business_units :label "相关经营单元" :type :multi :required? true
             :options [{:value "整线装备BU" :label "整线装备BU"} {:value "无菌制剂BU" :label "无菌制剂BU"}
                       {:value "检测单元BU" :label "检测单元BU"} {:value "售后交付BU" :label "售后交付BU"}]}
            {:key :equipment_detail :label "设备明细" :type :textarea :required? true}
            {:key :packing_list_note :label "包装箱明细说明" :type :textarea}
            {:key :owner_id :label "负责人" :type :select :required? true :options (w/user-options (:users options))}
            {:key :evidence_ids :label "关联文档证据（可选）" :type :multi
             :options (w/options (:documents governance) :id :title)}]})


(defn- submit-review-dialog
  [{:keys [base options governance]} res-path title]
  {:title title :path (str base "/" res-path "/submit")
   :fields [{:key :reviewer_id :label "独立审核人" :type :select :required? true :options (w/user-options (:users options))}
            {:key :evidence_ids :label "证据文档版本" :type :multi :required? true
             :options (w/options (:documents governance) :id :title)}]})


(defn- decide-dialog
  [{:keys [base]} res-path title decision]
  {:title title :path (str base "/" res-path "/decision")
   :transform #(assoc % :decision decision)
   :fields [{:key :reason :label "审批意见" :type :textarea :required? true}]})


(defn export-section
  "E06 国际项目出口申请与交付物工作台."
  [{:keys [model editable? open!] :as ctx}]
  (let [sv (:export_request_summary model)]
    [shared/panel "国际项目出口申请 (E06)" "记录出口设备明细、经营单元与包装箱证据并走独立审批 · OA 回执未接入"
     (when editable?
       [antd/button {:type "primary" :on-click #(open! (export-dialog ctx))} "新建出口申请"])
     [:div {:style {:display "grid" :gap 12}}
      [antd/space {:wrap true}
       [antd/tag {:color "blue"} (str "出口单 " (:total sv 0))]
       [antd/tag {:color (if (pos? (:in_review sv 0)) "orange" "default")} (str "审批中 " (:in_review sv 0))]
       [antd/tag {:color "green"} (str "已批准 " (:approved sv 0))]
       [antd/tag {:color "default"} "OA回执: 待合同"]]
      [w/record-table (:export_requests model)
       [(w/text-column :code "编号") (w/text-column :title "标题")
        (w/text-column :customer_name "海外客户") (w/text-column :sap_order_no "SAP单号")
        (w/text-column :planned_factory_date "计划出厂")
        {:title "状态" :dataIndex "status" :width 100 :render #(r/as-element [state-tag %])}]
       (fn [row]
         (let [rp (str "export-requests/" (:id row))]
           [antd/space
            (when (and editable? (contains? #{"draft" "rejected"} (:status row)))
              [w/edit-button "提交审批" #(open! (submit-review-dialog ctx rp "提交出口申请审批"))])
            (when (can-review? ctx row)
              [:<>
               [w/edit-button "批准" #(open! (decide-dialog ctx rp "批准出口申请" "approved"))]
               [w/edit-button "驳回" #(open! (decide-dialog ctx rp "驳回出口申请" "rejected"))]])]))]]]))


(defn- unfreeze-dialog
  [{:keys [base options project governance]}]
  {:title "发起交期变更与项目解冻" :path (str base "/unfreezes")
   :initial {:new_end_date (:end_date project) :resume_project (= "paused" (:status project))}
   :description (str "当前计划完工日期: " (or (:end_date project) "未设置") " · 批准后自动更新项目日期并按需恢复暂停项目.")
   :fields [{:key :code :label "解冻申请编号" :required? true}
            {:key :title :label "申请标题" :required? true}
            {:key :new_end_date :label "新计划完工日期" :type :date :required? true}
            {:key :resume_project :label "批准后同步恢复暂停项目" :type :select :required? true
             :options [{:value true :label "是（恢复为执行/收尾中）"} {:value false :label "否（仅更新交期）"}]}
            {:key :reason :label "客户交期变更说明" :type :textarea :required? true}
            {:key :owner_id :label "经办人" :type :select :required? true :options (w/user-options (:users options))}
            {:key :evidence_ids :label "变更依据文档（可选）" :type :multi
             :options (w/options (:documents governance) :id :title)}]})


(defn unfreeze-section
  "B18 客户交期变更与项目解冻工作台."
  [{:keys [model project options open!] :as ctx}]
  (let [sv (:unfreeze_summary model)
        can-init? (and (shared/use-permission "pms:project:edit")
                       (not (contains? #{"closed" "cancelled"} (:status project))))
        rev-ok? (shared/use-permission "pms:quality:approve")
        uid (:currentUserId options)]
    [shared/panel "交期变更与项目解冻 (B18)" "批准后同事务更新计划完工日并支持恢复暂停项目 · OA 回执未接入"
     (when can-init?
       [antd/button {:type "primary" :on-click #(open! (unfreeze-dialog ctx))} "发起解冻申请"])
     [:div {:style {:display "grid" :gap 12}}
      [antd/space {:wrap true}
       [antd/tag {:color "blue"} (str "申请总数 " (:total sv 0))]
       [antd/tag {:color (if (pos? (:in_review sv 0)) "orange" "default")} (str "审批中 " (:in_review sv 0))]
       [antd/tag {:color "green"} (str "已批准 " (:approved sv 0))]
       [antd/tag {:color "default"} "OA回执: 待合同"]]
      [w/record-table (:unfreezes model)
       [(w/text-column :code "编号") (w/text-column :title "标题")
        (w/text-column :previous_end_date "原完工日") (w/text-column :new_end_date "新完工日")
        {:title "同步恢复" :dataIndex "resume_project" :width 95 :render #(if % "是" "否")}
        {:title "状态" :dataIndex "status" :width 100 :render #(r/as-element [state-tag %])}]
       (fn [row]
         (let [rp (str "unfreezes/" (:id row))]
           [antd/space
            (when (and can-init? (contains? #{"draft" "rejected"} (:status row)))
              [w/edit-button "提交审批" #(open! (submit-review-dialog ctx rp "提交解冻审批"))])
            (when (and rev-ok? (= "in_review" (:status row)) (= uid (:reviewer_id row)) (not= uid (:submitted_by row)))
              [:<>
               [w/edit-button "批准" #(open! (decide-dialog ctx rp "批准交期变更解冻" "approved"))]
               [w/edit-button "驳回" #(open! (decide-dialog ctx rp "驳回解冻申请" "rejected"))]])]))]]]))
