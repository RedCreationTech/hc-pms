(ns com.ruoyi.frontend.pages.pms.transition-import-modal
  "面向无 MES/QMS/未全打通 ERP/汇联易 场景的过渡导入弹窗:
   1) ERP 齐套与缺件表
   2) ERP 生产工单入库表
   3) OA / 汇联易费用报销归集表."
  (:require
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def ^:private sample-kitting
  (str "bom_code,material_code,material_name,required_qty,available_qty,unit,task_wbs\n"
       "BOM-SS-M1-01,MAT-ROLLER-01,精密压延主辊(陶瓷涂层),2,2,件,M1-KIT\n"
       "BOM-SS-M1-01,MAT-FRAME-01,整体焊接机架组件,1,1,套,M1-KIT\n"
       "BOM-SS-M1-01,MAT-SERVO-01,高扭矩直驱伺服电机,4,4,台,M1-KIT\n"
       "BOM-SS-M1-01,MAT-VALVE-02,防爆气动比例阀组,6,6,套,M1-KIT\n"
       "BOM-SS-M1-01,MAT-PLC-01,倍福主控 PLC 模块,2,1,套,M1-KIT"))


(def ^:private sample-work-orders
  (str "work_order_no,wbs_code,planned_qty,completed_qty,receipt_status,receipt_date\n"
       "WO-ERP-20260301,M1-MFG.01,1,1,completed,2026-12-20\n"
       "WO-ERP-20260302,M1-MFG.02,1,1,partial,2026-12-22\n"
       "WO-ERP-20260303,M1-MFG.03,2,1,partial,2026-12-24"))


(def ^:private sample-expenses
  (str "voucher_no,source_system,category,label,amount,employee_name,expense_date\n"
       "HLY-202612-101,汇联易,travel,宁德基地干法电极现场技术交底差旅,4850.00,张工,2026-12-15\n"
       "HLY-202612-102,汇联易,travel,关键长周期供应商驻厂催货差旅,3260.00,林工,2026-12-18\n"
       "OA-202612-088,OA,other,洁净区成膜样件检测外协费,18500.00,吴工,2026-12-20"))


(def ^:private expense-cat-labels
  {"material" "直接材料"
   "labor" "人工成本"
   "manufacturing" "制造费用"
   "travel" "差旅费用"
   "other" "外协/其他"
   "change_loss" "变更损失"})


(defn- parse-csv
  "简易 CSV 解析 (首行为表头, 跳过空行, 自动 trim)."
  [text]
  (let [lines (->> (str/split-lines (or text ""))
                   (map str/trim)
                   (remove str/blank?)
                   vec)]
    (if (< (count lines) 2)
      []
      (let [headers (mapv #(keyword (str/trim %)) (str/split (first lines) #","))]
        (mapv (fn [line]
                (let [cols (mapv str/trim (str/split line #"," -1))]
                  (zipmap headers (concat cols (repeat "")))))
              (rest lines))))))


(defn- parse-int-or
  [s default-val]
  (let [t (str/trim (str (or s "")))]
    (if (re-matches #"[0-9]+" t) (js/parseInt t 10) default-val)))


(defn- fmt-cny
  [v]
  (let [n (js/parseFloat (str (or v "0")))]
    (if (js/Number.isFinite n)
      (str "¥" (.toLocaleString n "zh-CN" #js {:minimumFractionDigits 2 :maximumFractionDigits 2}))
      (str v))))


(defn- build-payload
  [tab project batch-no period reason rows]
  (let [base {:version (:version project)
              :batch_no (str/trim (or batch-no ""))
              :reason (str/trim (or reason ""))}]
    (case tab
      "kitting" (assoc base :rows (mapv (fn [r]
                                          {:bom_code (:bom_code r)
                                           :material_code (:material_code r)
                                           :material_name (:material_name r)
                                           :required_qty (parse-int-or (:required_qty r) 1)
                                           :available_qty (parse-int-or (:available_qty r) 0)
                                           :unit (or (not-empty (:unit r)) "件")
                                           :task_wbs (:task_wbs r)})
                                        rows))
      "work-orders" (assoc base :rows (mapv (fn [r]
                                              {:work_order_no (:work_order_no r)
                                               :wbs_code (:wbs_code r)
                                               :planned_qty (parse-int-or (:planned_qty r) 1)
                                               :completed_qty (parse-int-or (:completed_qty r) 0)
                                               :receipt_status (or (not-empty (:receipt_status r)) "completed")
                                               :receipt_date (:receipt_date r)})
                                            rows))
      "expenses" (assoc base
                        :period (str/trim (or period "2026-12"))
                        :rows (mapv (fn [r]
                                      {:voucher_no (:voucher_no r)
                                       :source_system (or (not-empty (:source_system r)) "汇联易")
                                       :category (or (not-empty (:category r)) "travel")
                                       :label (:label r)
                                       :amount (str (or (not-empty (:amount r)) "0"))
                                       :employee_name (:employee_name r)
                                       :expense_date (:expense_date r)})
                                    rows)))))


(defn- default-batch
  [tab]
  (let [ts (.slice (.toISOString (js/Date.)) 0 19)
        clean (str/replace ts #"[^0-9]" "")]
    (str (case tab "kitting" "KIT-" "work-orders" "WO-" "HLY-") clean)))


(defn- preview-columns
  [tab rows]
  (let [base-cols (case tab
                    "kitting"
                    [{:title "BOM编码" :dataIndex "bom_code" :width 125 :ellipsis true :sorter false}
                     {:title "物料编码" :dataIndex "material_code" :width 120 :ellipsis true :sorter false}
                     {:title "物料名称" :dataIndex "material_name" :width 195 :ellipsis true :sorter false}
                     {:title "需用量" :dataIndex "required_qty" :width 72 :align "right" :sorter false}
                     {:title "齐套量" :dataIndex "available_qty" :width 72 :align "right" :sorter false
                      :render (fn [v row]
                                (let [req (parse-int-or (aget row "required_qty") 0)
                                      avail (parse-int-or v 0)]
                                  (r/as-element [:span {:style {:color (if (< avail req) "#cf1322" "#389e0d")
                                                                :fontWeight 600}} v])))}
                     {:title "单位" :dataIndex "unit" :width 56 :align "center" :sorter false}
                     {:title "关联WBS" :dataIndex "task_wbs" :width 88 :align "center" :sorter false
                      :render (fn [v] (r/as-element [:span {:style {:fontFamily "monospace" :fontSize 12}} v]))}]

                    "work-orders"
                    [{:title "ERP工单号" :dataIndex "work_order_no" :width 155 :ellipsis true :sorter false
                      :render (fn [v] (r/as-element [:span {:style {:fontFamily "monospace" :fontSize 12}} v]))}
                     {:title "WBS编号" :dataIndex "wbs_code" :width 105 :align "center" :sorter false
                      :render (fn [v] (r/as-element [:span {:style {:fontFamily "monospace" :fontSize 12}} v]))}
                     {:title "计划数" :dataIndex "planned_qty" :width 78 :align "right" :sorter false}
                     {:title "已入库" :dataIndex "completed_qty" :width 78 :align "right" :sorter false}
                     {:title "入库状态" :dataIndex "receipt_status" :width 108 :align "center" :sorter false
                      :render (fn [v]
                                (r/as-element [antd/tag {:color (if (= v "completed") "green" "blue")
                                                         :style {:marginRight 0 :fontSize 11.5}}
                                               (case v "completed" "已完工入库" "partial" "部分入库" v)]))}
                     {:title "入库日期" :dataIndex "receipt_date" :width 115 :align "center" :sorter false}]

                    "expenses"
                    [{:title "报销单号" :dataIndex "voucher_no" :width 138 :ellipsis true :sorter false
                      :render (fn [v] (r/as-element [:span {:style {:fontFamily "monospace" :fontSize 12}} v]))}
                     {:title "来源系统" :dataIndex "source_system" :width 82 :align "center" :sorter false
                      :render (fn [v]
                                (r/as-element [antd/tag {:color (cond (str/includes? (str v) "汇联易") "cyan"
                                                                      (str/includes? (str v) "OA") "blue"
                                                                      :else "default")
                                                         :style {:marginRight 0 :fontSize 11.5}}
                                               (or (not-empty v) "外部")]))}
                     {:title "费用科目" :dataIndex "category" :width 88 :align "center" :sorter false
                      :render (fn [v]
                                (r/as-element [antd/tag {:style {:marginRight 0 :fontSize 11.5}}
                                               (get expense-cat-labels v v)]))}
                     {:title "费用摘要" :dataIndex "label" :width 230 :ellipsis true :sorter false}
                     {:title "金额 (元)" :dataIndex "amount" :width 106 :align "right" :sorter false
                      :render (fn [v]
                                (r/as-element [:span {:style {:fontVariantNumeric "tabular-nums" :fontWeight 600 :color "#0f172a"}}
                                               (fmt-cny v)]))}
                     {:title "报销人" :dataIndex "employee_name" :width 72 :align "center" :sorter false}
                     {:title "发生日期" :dataIndex "expense_date" :width 102 :align "center" :sorter false}]

                    nil)]
    (or base-cols
        (when (seq rows)
          (mapv (fn [k] {:title (name k) :dataIndex (name k) :width 120 :ellipsis true :sorter false})
                (keys (first rows)))))))


(def ^:private all-import-tabs
  [{:key "kitting" :label "1. ERP 齐套与缺件（单向拉取）"}
   {:key "work-orders" :label "2. ERP 生产工单入库（免车间报工）"}
   {:key "expenses" :label "3. OA / 汇联易报销归集"}])


(defn transition-import-modal
  "外部数据过渡导入弹窗 (ERP 齐套 / ERP 工单入库 / OA·汇联易报销归集)."
  [{:keys [base project initial-tab allowed-tabs on-close on-saved]}]
  (let [allowed-set (if (seq allowed-tabs) (set allowed-tabs) #{"kitting" "work-orders" "expenses"})
        tab-items (filterv #(contains? allowed-set (:key %)) all-import-tabs)
        start-tab (if (contains? allowed-set initial-tab) initial-tab (:key (first tab-items)))
        [tab set-tab!] (hooks/use-state start-tab)
        [csv-text set-csv-text!] (hooks/use-state (case start-tab "kitting" sample-kitting "work-orders" sample-work-orders sample-expenses))
        [batch-no set-batch-no!] (hooks/use-state (default-batch start-tab))
        [period set-period!] (hooks/use-state (.slice (.toISOString (js/Date.)) 0 7))
        [reason set-reason!] (hooks/use-state "")
        [busy? set-busy!] (hooks/use-state false)
        [result set-result!] (hooks/use-state nil)
        [err-msg set-err-msg!] (hooks/use-state nil)
        [cur-ver set-cur-ver!] (hooks/use-state (:version project))
        rows (parse-csv csv-text)
        switch-tab! (fn [k]
                      (set-tab! k)
                      (set-result! nil)
                      (set-err-msg! nil)
                      (set-batch-no! (default-batch k))
                      (set-csv-text! (case k "kitting" sample-kitting "work-orders" sample-work-orders sample-expenses)))
        handle-file (fn [e]
                      (when-let [file (aget (.. e -target -files) 0)]
                        (let [reader (js/FileReader.)]
                          (set! (.-onload reader) #(set-csv-text! (.. % -target -result)))
                          (.readAsText reader file "UTF-8"))))
        submit! (fn []
                  (if (empty? rows)
                    (set-err-msg! "请先粘贴或上传至少 1 行有效 CSV 数据（含表头）")
                    (let [endpoint (case tab
                                     "kitting" "/transition-import/erp-kitting"
                                     "work-orders" "/transition-import/erp-work-orders"
                                     "/transition-import/oa-expenses")
                          payload (build-payload tab (assoc project :version (or cur-ver (:version project))) batch-no period reason rows)]
                      (set-busy! true)
                      (set-err-msg! nil)
                      (shared/request! :post (str base endpoint) payload
                                       (fn [data]
                                         (set-busy! false)
                                         (when-let [nv (:project_version data)] (set-cur-ver! nv))
                                         (set-result! (or (:result data) data))
                                         (antd/success! "过渡数据导入成功，已同步写入审计与收件箱")
                                         (when on-saved (on-saved data)))
                                       (fn [msg]
                                         (set-busy! false)
                                         (set-err-msg! msg))))))
        preview-cols (preview-columns tab rows)]
    [antd/modal {:title "外部数据过渡导入中心（ERP / OA · 汇联易）"
                 :open true
                 :width 920
                 :onCancel on-close
                 :footer (r/as-element
                           [antd/space
                            [antd/button {:on-click on-close} "关闭"]
                            [antd/button {:type "primary" :loading busy? :disabled (empty? rows)
                                          :on-click submit!}
                             (str "确认导入 (" (count rows) " 行)")]])}
     [:div {:style {:display "flex" :flexDirection "column" :gap 12 :width "100%" :minWidth 0}}
      [antd/tabs {:activeKey tab
                  :onChange switch-tab!
                  :items tab-items}]
      [antd/alert {:type "info" :showIcon true
                   :style {:width "100%"}
                   :message (case tab
                              "kitting" "尚水物料齐套不走手工报工：导入 ERP 导出齐套表后，自动更新 BOM 齐套率/缺件清单，并刷新挂接的「ERP齐套」计划节点进度。"
                              "work-orders" "应对当前无 MES 现状：导入 ERP 生产工单入库表，按工单号或 WBS 编号自动将对应制造任务推进为完工/部分完工并向上自动汇总。"
                              "按项目号导入 OA/汇联易差旅与费用报销单，自动归集进当前期间核算（actual）草稿版本，按报销单号幂等去重，杜绝员工二次录入。")}]
      [:div {:style {:display "grid"
                     :gridTemplateColumns (if (= tab "expenses") "minmax(0, 1fr) 140px minmax(0, 1fr)" "minmax(0, 1fr) minmax(0, 1fr)")
                     :gap 10 :width "100%"}}
       [:div {:style {:minWidth 0}}
        [:div {:style {:fontSize 12 :color "#64748b" :marginBottom 4}} "导入批次号（收件箱幂等去重键）"]
        [antd/input {:value batch-no :onChange #(set-batch-no! (.. % -target -value))}]]
       (when (= tab "expenses")
         [:div {:style {:minWidth 0}}
          [:div {:style {:fontSize 12 :color "#64748b" :marginBottom 4}} "核算期间"]
          [antd/input {:value period :placeholder "YYYY-MM" :onChange #(set-period! (.. % -target -value))}]])
       [:div {:style {:minWidth 0}}
        [:div {:style {:fontSize 12 :color "#64748b" :marginBottom 4}} "备注说明"]
        [antd/input {:value reason :placeholder "如：12月第4周 ERP 导出快照" :onChange #(set-reason! (.. % -target -value))}]]]
      [:div {:style {:display "flex" :gap 8 :alignItems "center" :flexWrap "wrap"}}
       [:label {:style {:fontSize 12 :color "#475569"}}
        "选择 CSV 文件："
        [:input {:type "file" :accept ".csv,.txt" :onChange handle-file :style {:fontSize 12}}]]
       [antd/button {:size "small"
                     :on-click #(set-csv-text! (case tab "kitting" sample-kitting "work-orders" sample-work-orders sample-expenses))}
        "填入尚水示例数据"]
       [antd/button {:size "small" :on-click #(do (set-csv-text! "") (set-result! nil))} "清空"]]
      [antd/text-area {:rows 4 :value csv-text
                       :style {:fontFamily "monospace" :fontSize 12 :width "100%"}
                       :placeholder "粘贴 CSV 内容（首行为英文字段表头）"
                       :onChange #(set-csv-text! (.. % -target -value))}]
      (when err-msg
        [antd/alert {:type "error" :showIcon true :message err-msg}])
      (when result
        [antd/alert {:type "success" :showIcon true
                     :message (case tab
                                "kitting" (str "导入完成：更新 " (:bom_count result) " 份 BOM，同步回写 " (count (:updated_tasks result)) " 个计划节点。")
                                "work-orders" (str "导入完成：更新 " (:updated_count result) " 条工单任务，跳过 " (:skipped_count result) " 条。")
                                (str "归集完成：导入 " (:imported_count result) " 笔（¥" (:total_amount result) "），去重跳过 " (:skipped_count result) " 笔。"))}])
      (when (seq rows)
        [:div {:style {:width "100%" :minWidth 0 :overflow "hidden"}}
         [antd/table {:rowKey (fn [_ idx] (str "row-" idx))
                      :size "small"
                      :bordered true
                      :pagination false
                      :scroll {:y 200 :x "max-content"}
                      :dataSource (clj->js rows)
                      :columns (clj->js preview-cols)}]])]]))
