(ns com.ruoyi.frontend.pages.pms.delivery
  "备料,装配,质量试验,发运签收及售后闭环工作台."
  (:require
    ["antd" :refer [Alert]]
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.pms.delivery-extended :as ext]
    [com.ruoyi.frontend.pages.pms.delivery-forms :as forms]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [com.ruoyi.frontend.pages.pms.widgets :as w]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def labels
  "交付记录的业务状态与配置名称."
  {"frozen" "已冻结" "partial" "部分齐套" "ready" "已就绪" "released" "已放行"
   "accepted" "完整接受" "shipped" "已发运" "received" "已完整接受" "conditional" "条件接收" "returned" "已拒收"
   "materials" "备料与BOM" "assembly" "装配交检" "quality" "质量试验" "shipment" "发运签收"
   "engineering_default" "工程默认要求" "project_configuration" "项目已配置要求"})


(defn- state-column
  "以明确业务名称展示状态."
  []
  {:title "状态" :dataIndex "status" :width 110
   :render #(r/as-element [antd/tag {:color (cond (contains? #{"approved" "frozen" "ready" "received" "closed"} %) "green"
                                                  (contains? #{"rejected" "returned" "conditional"} %) "orange"
                                                  :else "blue")}
                           (get labels % (get w/labels % %))])})


(defn- action
  "打开对应的受控业务命令表单."
  [{:keys [open!]} label config]
  [w/edit-button label #(open! config)])


(defn- review-actions
  "只有指定独立审核人可以决定冻结记录."
  [{:keys [options approve?] :as context} collection row]
  (when (and approve? (= "in_review" (:status row))
             (= (:currentUserId options) (:reviewer_id row))
             (not= (:currentUserId options) (:submitted_by row)))
    [:<>
     [action context "批准" (forms/decision-dialog context collection row "approved")]
     [action context "驳回" (forms/decision-dialog context collection row "rejected")]]))


(defn- material-actions
  "提交备料申请并冻结实际证据."
  [{:keys [editable?] :as context} row]
  (when (and editable? (contains? #{"draft" "rejected"} (:status row)))
    [action context "提交审批" (forms/submit-dialog context "material-requests" row "submit" true "提交备料申请")]))


(defn- bom-actions
  "冻结BOM后按实际物料逐项登记齐套."
  [{:keys [editable? executing?] :as context} row]
  [antd/space
   (when (and editable? (contains? #{"draft" "rejected"} (:status row)))
     [action context "申请冻结" (forms/submit-dialog context "boms" row "freeze" true "申请BOM冻结")])
   (when (and executing? (contains? #{"frozen" "partial" "ready"} (:status row)))
     [action context "登记齐套" (forms/kit-dialog context row)])])


(defn- assembly-actions
  "实际开工和交检分别保留证据与责任; 上岛/装配/交检/连线/下岛/交接步骤逐项登记."
  [{:keys [executing?] :as context} row]
  [antd/space
   (when (and executing? (contains? #{"draft" "rejected"} (:status row)))
     [action context "登记开工" (forms/submit-dialog context "assemblies" row "start" false "登记装配开工")])
   (when (and executing? (= "in_progress" (:status row)))
     [action context "提交交检" (forms/submit-dialog context "assemblies" row "submit" true "提交装配交检")])
   (when (and executing? (contains? #{"in_progress" "in_review" "approved"} (:status row)) (:next_step row))
     [action context "登记步骤" (forms/step-dialog context row)])])


(defn- survey-actions
  "工勘完成后提交独立确认."
  [{:keys [editable?] :as context} row]
  (when (and editable? (contains? #{"draft" "rejected"} (:status row)))
    [action context "提交工勘确认" (forms/survey-submit-dialog context row)]))


(defn- handover-actions
  [{:keys [executing?] :as context} row]
  (when (and executing? (= "open" (:status row)))
    [action context "完成交底" (forms/handover-dialog context row)]))


(defn- site-task-actions
  [{:keys [executing?] :as context} row]
  [antd/space
   (when (and executing? (= "draft" (:status row))) [action context "开始" (forms/site-start-dialog context row)])
   (when (and executing? (= "in_progress" (:status row))) [action context "完成" (forms/site-complete-dialog context row)])])


(defn- test-actions
  "试验结果逐项登记后提交独立评审."
  [{:keys [executing?] :as context} row]
  [antd/space
   (when (and executing? (contains? #{"draft" "ready" "rejected"} (:status row)))
     [action context "登记结果" (forms/results-dialog context row)])
   (when (and executing? (= "ready" (:status row)))
     [action context "提交试验评审" (forms/submit-dialog context "tests" row "submit" true "提交质量试验评审")])])


(defn- shipment-actions
  "放行,实际发运与独立签收验证保持职责分离."
  [{:keys [editable? executing? approve? options project] :as context} row]
  (let [current (:currentUserId options)]
    [antd/space
     (when (and editable? (contains? #{"draft" "rejected" "released"} (:status row)))
       [action context "发货前条件" (forms/conditions-dialog context row)])
     (when (and editable? (contains? #{"draft" "rejected"} (:status row)))
       [action context "申请放行" (forms/submit-dialog context "shipments" row "submit" false "提交发运放行")])
     (when (and executing? (= "released" (:status row)) (not= current (:reviewer_id row)))
       [action context "登记发运" (forms/dispatch-dialog context row)])
     (when (and approve? (contains? #{"execution" "closing"} (:status project))
                (contains? #{"shipped" "conditional" "returned"} (:status row))
                (= current (:reviewer_id row)) (not= current (:shipped_by row)) (not= current (:submitted_by row)))
       [action context "验证签收" (forms/receipt-dialog context row)])]))


(defn- service-actions
  "售后解决后由独立人员验证关闭."
  [{:keys [executing?] :as context} row]
  (when (and executing? (contains? #{"open" "rejected"} (:status row)))
    [action context "提交解决验证" (forms/resolve-dialog context row)]))


(def direct-ship-type-labels
  {"laminar" "层流罩直发 (D04)" "non_laminar" "非层流罩直发 (D05)"})


(defn- direct-ship-actions
  "直发申请: 草稿可提交独立审批, 独立审核人可批准或驳回."
  [{:keys [editable? approve? options] :as context} collection row]
  (let [current (:currentUserId options)]
    [antd/space {:wrap true}
     (when (and editable? (contains? #{"draft" "rejected"} (:status row)))
       [action context "提交审批" (forms/submit-dialog context collection row "submit" true "提交直发申请审批")])
     (when (and approve? (= "in_review" (:status row))
                (= current (:reviewer_id row)) (not= current (:submitted_by row)))
       [action context "批准" (forms/decision-dialog context collection row "approved")]
       [action context "驳回" (forms/decision-dialog context collection row "rejected")])]))


(defn- direct-ship-summary-section
  "D04/D05 项目级直发申请只读汇总: 类别分布, 审批进度与协调冲突, 外部同步未配置."
  [{:keys [model]}]
  (let [sv (:direct_ship_summary model)]
    [shared/panel "直发申请汇总" "层流罩 (D04) 随任务直接发起, 非层流罩 (D05) 须逐项物料关联采购订单; 已批准申请仅供本地对账, 外部采购与物流系统未接入"
     nil
     [:div {:style {:display "grid" :gap 12}}
      [antd/space {:wrap true}
       [antd/tag {:color "blue"} (str "直发申请 " (:total sv))]
       [antd/tag {:color "purple"} (str "层流罩 " (:laminar sv))]
       [antd/tag {:color "geekblue"} (str "非层流罩 " (:non_laminar sv))]
       [antd/tag (str "草稿 " (:draft sv))]
       [antd/tag {:color "gold"} (str "审批中 " (:in_review sv))]
       [antd/tag {:color "green"} (str "已批准 " (:approved sv))]
       [antd/tag {:color (if (pos? (or (:rejected sv) 0)) "red" "default")} (str "已驳回 " (:rejected sv))]
       (when (pos? (or (:conflicts sv) 0)) [antd/tag {:color "red"} (str "协调冲突 " (:conflicts sv))])
       [antd/tag {:color "default"} "外部同步 not_configured"]]
      (when (seq (:direct_ship_ledgers model))
        [w/record-table (:direct_ship_ledgers model)
         [(w/text-column :code "编号")
          {:title "直发类别" :dataIndex "direct_ship_type" :width 150 :render #(get direct-ship-type-labels % %)}
          {:title "来源任务" :dataIndex "task_name" :width 180 :ellipsis true}
          {:title "节点" :dataIndex "node_code" :width 110}
          {:title "物料行" :dataIndex "items" :width 80 :render (fn [v] (count (js->clj v)))}
          {:title "采购订单" :dataIndex "purchase_orders" :width 200
           :render (fn [v]
                     (let [orders (js->clj v :keywordize-keys true)
                           entries (seq (or orders {}))]
                       (r/as-element (if entries [:span (str/join ", " (map (fn [[k x]] (str k "=" x)) entries))] [:span "—"]))))}
          {:title "缺单物料" :dataIndex "purchase_orders_missing" :width 140
           :render (fn [v] (let [xs (js->clj v)] (r/as-element [:span (if (seq xs) (str/join ", " xs) "—")])))}
          {:title "既有发运工单" :dataIndex "existing_work_orders" :width 120
           :render (fn [v] (let [xs (js->clj v)] (r/as-element [antd/tag {:color (if (seq xs) "orange" "default")} (count xs)])))}
          {:title "审核结论" :dataIndex "decision_reason"}]])]]))


(defn- record-actions
  "按业务类型显示必要的下一步及明细."
  [{:keys [inspect!] :as context} collection row]
  [antd/space {:wrap true}
   [w/edit-button "查看明细" #(inspect! (assoc row :collection collection))]
   (case collection
     "direct-ships" [direct-ship-actions context collection row]
     [:<>
      [(case collection "material-requests" material-actions "boms" bom-actions "assemblies" assembly-actions
             "tests" test-actions "shipments" shipment-actions "service-cases" service-actions
             "surveys" survey-actions "handovers" handover-actions "site-tasks" site-task-actions) context row]
      [review-actions context collection row]])])


(defn- record-section
  "统一业务台账,每条记录对应真实服务端命令."
  [context key collection title subtitle create-label create-form columns]
  [shared/panel title subtitle
   (when (:editable? context) [antd/button {:type "primary" :on-click #((:open! context) (create-form context))} create-label])
   [w/record-table (get (:model context) key)
    (vec (concat [(w/text-column :code "编号") (w/text-column :title "标题")] columns [(state-column)]))
    #(record-actions context collection %)]])


(def request-type-labels
  {"standard" "标准备料" "long_lead" "长周期物料" "raw_material" "原材料预投" "direct_ship" "直发物料" "packaging" "包材申请"})


(defn- kitting-rollup-section
  "D06 齐套率按主/子/单机逐级汇总并可下钻缺件清单 (读取时派生)."
  [{:keys [model options]}]
  (let [rollup (:kitting_rollup model) node-labels {"main" "主项目" "sub" "子项目" "machine" "单机"}]
    [shared/panel "齐套率多层视图" "冻结BOM按关联任务所属结构节点归集: 分子=齐套行数, 分母=冻结行数; 缺件清单可定位责任人"
     [antd/space {:wrap true}
      [antd/tag {:color "blue"} (str "整体齐套率 " (:kit_percent rollup) "%")]
      [antd/tag (str "冻结BOM " (:bom_count rollup))]
      [antd/tag (str "齐套行 " (:complete_lines rollup) "/" (:required_lines rollup))]
      (when (pos? (or (:unassigned_bom_count rollup) 0)) [antd/tag {:color "orange"} (str "未映射节点BOM " (:unassigned_bom_count rollup))])]
     [:div {:style {:display "grid" :gap 16}}
      [antd/table {:rowKey "node_id" :size "small" :pagination false :dataSource (clj->js (:nodes rollup))
                   :columns (clj->js [{:title "层级" :dataIndex "node_type" :width 90 :render (fn [v] (get node-labels v v))}
                                      {:title "节点编号" :dataIndex "node_code" :width 160} {:title "名称" :dataIndex "name"}
                                      {:title "BOM数" :dataIndex "bom_count" :width 80} {:title "齐套行/冻结行" :key "lines" :width 130
                                                                                        :render (fn [_ row] (str (aget row "complete_lines") "/" (aget row "required_lines")))}
                                      {:title "缺件行" :dataIndex "shortage_lines" :width 90}
                                      {:title "齐套率" :dataIndex "kit_percent" :width 220
                                       :render (fn [v] (r/as-element [antd/progress {:percent (or v 0) :size "small" :style {:width 180}}]))}])}]
      [:details
       [:summary (str "缺件清单 " (count (:shortages rollup)) " 行")]
       [w/record-table (:shortages rollup)
        [(w/text-column :bom_code "BOM") (w/text-column :code "物料编号") (w/text-column :name "物料名称")
         (w/text-column :quantity "冻结需求") (w/text-column :available_quantity "实际可用") (w/text-column :shortage "缺口")
         {:title "责任人" :dataIndex "owner_id" :render #(w/related-label (:users options) :user_id :nick_name %)}
         {:title "齐套登记" :dataIndex "kit_recorded" :render #(if % "已登记" "未登记")}] nil]]]]))


(defn- material-approval-summary-section
  "B11/B08 交付物料审批闭环只读汇总: 独立审批链健康度 (批准落地/审批中/已驳回/草稿 + 闭环率) 与申请/清单两源分解 (读取时派生, 不门控)."
  [{:keys [model]}]
  (let [summary (:material_approval_summary model)
        pct (:closure-pct summary 0)
        columns (clj->js [{:title "来源" :dataIndex "label" :width 100}
                          {:title "总数" :dataIndex "total" :width 70}
                          {:title "已批准落地" :dataIndex "approved" :width 100}
                          {:title "审批中" :dataIndex "in-review" :width 80}
                          {:title "已驳回" :dataIndex "rejected" :width 80}
                          {:title "草稿" :dataIndex "draft" :width 70}
                          {:title "闭环率" :dataIndex "closure-pct" :width 200
                           :render (fn [v] (r/as-element [antd/progress {:percent (or v 0) :size "small" :style {:width 160}}]))}])]
    [shared/panel "物料审批闭环" "统计备料申请与BOM清单的独立审批链: 批准落地 (申请approved / BOM冻结及齐套) 计为闭环, 免迁移读取时派生, 不构成任何门控" nil
     (if-not (:available summary)
       [shared/empty-state "暂无物料申请与BOM记录" nil]
       [:div {:style {:display "grid" :gap 16}}
        [antd/space {:wrap true}
         [antd/tag {:color (cond (>= pct 80) "green" (>= pct 50) "gold" :else "orange")} (str "闭环率 " pct "%")]
         [antd/tag {:color "blue"} (str "已批准落地 " (:approved summary) "/" (:total summary))]
         [antd/tag (str "审批中 " (:in-review summary))]
         [antd/tag {:color (if (pos? (or (:rejected summary) 0)) "orange" "default")} (str "已驳回 " (:rejected summary))]
         [antd/tag {:color "default"} (str "草稿 " (:draft summary))]]
        [antd/table {:rowKey "key" :size "small" :pagination false
                     :dataSource (clj->js (:by-source summary)) :columns columns}]])]))


(defn- direct-ships-section
  "D04/D05 直发申请: 层流罩随任务直接发起, 非层流罩逐项物料关联采购订单后方可批准."
  [context]
  [:div {:style {:display "grid" :gap 20}}
   [record-section context :direct_ships "direct-ships" "直发申请与采购协调"
    "直发物料不进入本厂装配与齐套: 层流罩 (D04) 按任务直接发起, 非层流罩 (D05) 须逐项物料编码关联采购订单, 缺单或缺任务归属不得提交批准"
    "新建直发申请" forms/direct-ship-dialog
    [{:title "直发类别" :dataIndex "direct_ship_type" :width 150 :render #(get direct-ship-type-labels % %)}
     {:title "来源任务" :dataIndex "task_name" :width 180 :ellipsis true}
     {:title "物料行" :dataIndex "items" :width 80 :render (fn [v] (count (js->clj v)))}
     {:title "收货地址" :dataIndex "ship_address"}]]
   [direct-ship-summary-section context]])


(defn- materials-section
  "备料审批与冻结BOM保留清晰来源关系."
  [context]
  [:div {:style {:display "grid" :gap 20}}
   [record-section context :material_requests "material-requests" "备料申请" "审批申请形成BOM来源 (含长周期/原材预投/直发/包材), 不把手工登记标记为已采购"
    "新建备料申请" forms/material-dialog [{:title "类型" :dataIndex "request_type" :width 110 :render #(get request-type-labels % %)}
                                    (w/text-column :needed_on "需求日期")
                                    {:title "目标节点" :dataIndex "node_id" :width 120 :render #(w/related-label (get-in context [:planning :nodes]) :node_id :node_code %)}]]
   [record-section context :boms "boms" "BOM与齐套" "冻结清单保持不变,齐套率按满足数量的物料行计算"
    "建立BOM" forms/bom-dialog [(w/text-column :complete_line_count "齐套行数")
                              (w/text-column :required_line_count "总行数") (w/text-column :kit_percent "齐套率%")]]
   [kitting-rollup-section context]
   [material-approval-summary-section context]])


(defn- step-timeline
  "装配执行明细: 上岛/装配/单机交检/连线交检/下岛/交接."
  [row]
  (let [done (into {} (map (juxt :step identity) (:steps row)))]
    [antd/space {:wrap true}
     (for [step forms/step-order] ^{:key step}
          [antd/tag {:color (if (get done step) "green" "default")}
           (str (get forms/step-labels step step) (when-let [d (get done step)] (str " " (:actual_date d))))])]))


(defn- site-task-progress-section
  "E09 现场任务进度只读汇总: 交底后自动生成的定位/安装/调试/SAT现场任务序列整体闭环健康度, 读取时派生, 不门控任何写操作."
  [{:keys [model]}]
  (let [sp (:site_task_progress model)
        key-labels {"positioning" "定位" "installation" "安装" "commissioning" "调试" "sat" "SAT"}]
    [shared/panel "现场任务进度汇总" "交底后自动生成的定位/安装/调试/SAT现场任务整体闭环健康度; 只读派生, 不门控任何写操作" nil
     (if-not (:available sp)
       [shared/empty-state "尚无现场任务, 交底完成后自动生成定位/安装/调试/SAT序列" nil]
       [:div {:style {:display "grid" :gap 12}}
        [antd/space {:wrap true}
         [antd/tag {:color "blue"} (str "现场任务 " (:total sp))]
         [antd/tag {:color "green"} (str "已闭环 " (:closed sp))]
         [antd/tag {:color "processing"} (str "进行中 " (:in-progress sp))]
         [antd/tag (str "待开工 " (:draft sp))]
         (when (pos? (or (:delayed sp) 0)) [antd/tag {:color "red"} (str "已延误 " (:delayed sp))])
         [antd/tag {:color (if (>= (:closure-pct sp) 100) "green" "gold")} (str "闭环率 " (:closure-pct sp) "%")]
         (when-let [eo (:earliest-open sp)] [antd/tag (str "最早未完工计划 " eo)])]
        [antd/table {:rowKey "key" :size "small" :pagination false :dataSource (clj->js (:by-key sp))
                     :columns (clj->js [{:title "环节" :dataIndex "key" :width 120 :render (fn [v] (get key-labels v v))}
                                        {:title "任务数" :dataIndex "total" :width 90}
                                        {:title "已闭环" :dataIndex "closed" :width 90}
                                        {:title "完成度" :key "pct" :width 220
                                         :render (fn [_ row]
                                                   (let [t (aget row "total") c (aget row "closed")]
                                                     (r/as-element [antd/progress {:percent (if (pos? t) (int (* 100 (/ c t))) 0) :size "small" :style {:width 180}}])))}])}]])]))


(defn- assembly-execution-progress-section
  "E01 装配执行闭环只读汇总: 上岛/装配/单机交检/连线交检/下岛/交接序列的整体执行健康度, 读取时派生, 不门控任何写操作."
  [{:keys [model]}]
  (let [ap (:assembly_execution_progress model)
        step-labels {"not_started" "未开始" "on_island" "上岛" "assembling" "装配"
                     "unit_inspection" "单机交检" "wiring_inspection" "连线交检" "off_island" "下岛" "handover" "交接"}]
    [shared/panel "装配执行进度汇总" "装配上岛/装配/单机交检/连线交检/下岛/交接逐步执行与独立交检的整体闭环健康度; 只读派生, 不门控任何写操作" nil
     (if-not (:available ap)
       [shared/empty-state "尚无装配记录, 齐套BOM冻结并放行后建立装配任务" nil]
       [:div {:style {:display "grid" :gap 12}}
        [antd/space {:wrap true}
         [antd/tag {:color "blue"} (str "装配 " (:total ap))]
         [antd/tag (str "草稿 " (:draft ap))]
         [antd/tag {:color "processing"} (str "装配中 " (:in-progress ap))]
         (when (pos? (or (:in-review ap) 0)) [antd/tag {:color "gold"} (str "交检审批中 " (:in-review ap))])
         [antd/tag {:color "green"} (str "已交检通过 " (:approved ap))]
         [antd/tag {:color (if (>= (:closure-pct ap) 100) "green" "gold")} (str "交检闭环率 " (:closure-pct ap) "%")]
         [antd/tag {:color (if (>= (:step-pct ap) 100) "green" "default")} (str "步骤完成度 " (:step-pct ap) "%")]
         [antd/tag {:color (if (and (pos? (:total ap)) (= (:fully-stepped ap) (:total ap))) "green" "default")} (str "全步骤完成 " (:fully-stepped ap) "/" (:total ap))]]
        [antd/progress {:percent (:step-pct ap) :size "small" :style {:width "100%"}}]
        [antd/table {:rowKey "key" :size "small" :pagination false :dataSource (clj->js (:by-step ap))
                     :columns (clj->js [{:title "当前环节" :dataIndex "key" :width 140 :render (fn [v] (get step-labels v v))}
                                        {:title "装配数" :dataIndex "total" :width 90}
                                        {:title "分布" :key "bar" :width 220
                                         :render (fn [_ row]
                                                   (let [t (aget row "total")]
                                                     (r/as-element [antd/progress {:percent (if (pos? (:total ap)) (int (* 100 (/ t (:total ap)))) 0) :size "small" :style {:width 180}}])))}])}]])]))


(defn- preship-readiness-section
  "E04 发货前条件满足度只读汇总: FAT/整改/入库/提货款各条件在项目全部发货单上的适用与满足分布及可放行比例, 读取时派生, 不门控任何写操作 (提交放行时仍由服务端条件门控强制)."
  [{:keys [model]}]
  (let [pr (:preship_readiness model)
        applicable-rows (filterv #(pos? (:applicable %)) (:by-condition pr))]
    [shared/panel "发货前条件满足度汇总" "FAT/整改/入库/提货款各条件在项目全部发货单上的适用与满足分布及可放行比例; 只读派生, 不门控任何写操作 (提交放行时仍由服务端条件门控强制)" nil
     (if-not (:available pr)
       [shared/empty-state "尚无发货单, 质量试验合格后建立发运计划" nil]
       [:div {:style {:display "grid" :gap 12}}
        [antd/space {:wrap true}
         [antd/tag {:color "blue"} (str "发货单 " (:total pr))]
         [antd/tag {:color "green"} (str "条件齐备 " (:ready pr))]
         [antd/tag {:color (if (pos? (or (:blocked pr) 0)) "red" "default")} (str "条件未齐 " (:blocked pr))]
         [antd/tag {:color "processing"} (str "已放行 " (:released pr))]
         [antd/tag {:color (if (>= (:readiness-pct pr) 100) "green" "gold")} (str "可放行率 " (:readiness-pct pr) "%")]]
        [antd/progress {:percent (:readiness-pct pr) :size "small" :style {:width "100%"}}]
        [antd/table {:rowKey "code" :size "small" :pagination false :dataSource (clj->js applicable-rows)
                     :columns (clj->js [{:title "发货前条件" :dataIndex "label" :width 200}
                                        {:title "适用发货单" :dataIndex "applicable" :width 110}
                                        {:title "已满足" :dataIndex "satisfied" :width 90}
                                        {:title "满足度" :key "bar" :width 220
                                         :render (fn [_ row]
                                                   (let [a (aget row "applicable") s (aget row "satisfied")]
                                                     (r/as-element [antd/progress {:percent (if (pos? a) (int (* 100 (/ s a))) 0) :size "small" :style {:width 180}}])))}])}]])]))


(defn- shipment-closure-section
  "E05 发运放行与签收闭环只读汇总: 按发运生命周期状态聚合项目全部发货单的放行进度与签收闭环健康度, 读取时派生, 不门控任何写操作 (放行/发运/签收仍由服务端状态机强制)."
  [{:keys [model]}]
  (let [pr (:shipment_closure model)
        status-rows (:by-status pr)]
    [shared/panel "发运签收闭环汇总" "按发运生命周期 (草稿/放行审批/放行/发运/签收/条件接收/拒收退回) 聚合项目全部发货单的放行进度与签收闭环健康度; 只读派生, 不门控任何写操作" nil
     (if-not (:available pr)
       [shared/empty-state "尚无发货单, 质量试验合格后建立发运计划" nil]
       [:div {:style {:display "grid" :gap 12}}
        [antd/space {:wrap true}
         [antd/tag {:color "blue"} (str "发货单 " (:total pr))]
         [antd/tag {:color "processing"} (str "放行及以后 " (:released-or-beyond pr))]
         [antd/tag {:color "gold"} (str "在途 " (:in-transit pr))]
         [antd/tag {:color "green"} (str "已签收 " (:received pr))]
         [antd/tag {:color (if (pos? (or (:exception pr) 0)) "red" "default")} (str "签收异常 " (:exception pr))]
         [antd/tag {:color (if (>= (:closure-pct pr) 100) "green" "default")} (str "签收闭环率 " (:closure-pct pr) "%")]
         [antd/tag {:color (if (>= (:receipt-pct pr) 100) "green" "gold")} (str "放行后签收率 " (:receipt-pct pr) "%")]]
        [antd/progress {:percent (:receipt-pct pr) :size "small" :style {:width "100%"}}]
        [antd/table {:rowKey "key" :size "small" :pagination false :dataSource (clj->js status-rows)
                     :columns (clj->js [{:title "发运状态" :dataIndex "label" :width 200}
                                        {:title "发货单数" :dataIndex "count" :width 110}
                                        {:title "占比" :key "bar" :width 220
                                         :render (fn [_ row]
                                                   (let [c (aget row "count")]
                                                     (r/as-element [antd/progress {:percent (if (pos? (:total pr)) (int (* 100 (/ c (:total pr)))) 0) :size "small" :style {:width 180}}])))}])}]])]))


(defn- handover-timeliness-section
  "E07 交底及时率只读汇总: 按交底生命周期 (待交底/已逾期/按期完成/逾期完成) 聚合项目全部交底的时限达成健康度, 读取时派生, 不门控任何写操作 (完成交底仍由服务端状态机与日期校验强制)."
  [{:keys [model]}]
  (let [ht (:handover_timeliness model)
        state-rows (:by-state ht)]
    [shared/panel "交底及时率汇总" "按交底生命周期 (待交底/已逾期/按期完成/逾期完成) 聚合项目全部交底的时限达成健康度与最近截止日期; 只读派生, 不门控任何写操作" nil
     (if-not (:available ht)
       [shared/empty-state "尚无交底任务, 发运登记后自动生成 (截止期 = 发运日 + 配置天数)" nil]
       [:div {:style {:display "grid" :gap 12}}
        [antd/space {:wrap true}
         [antd/tag {:color "blue"} (str "交底单 " (:total ht))]
         [antd/tag {:color "processing"} (str "待交底 " (:open ht))]
         [antd/tag {:color (if (pos? (or (:overdue-open ht) 0)) "red" "default")} (str "已逾期 " (:overdue-open ht))]
         [antd/tag {:color "green"} (str "已闭环 " (:closed ht))]
         [antd/tag (str "按期完成 " (:completed-on-time ht))]
         [antd/tag {:color (if (pos? (or (:completed-late ht) 0)) "orange" "default")} (str "逾期完成 " (:completed-late ht))]
         [antd/tag {:color (if (>= (:on-time-pct ht) 100) "green" "gold")} (str "按期率 " (:on-time-pct ht) "%")]
         (when-let [nd (:nearest-deadline ht)] [antd/tag (str "最近截止 " nd)])]
        [antd/progress {:percent (:on-time-pct ht) :size "small" :style {:width "100%"}}]
        [antd/table {:rowKey "key" :size "small" :pagination false :dataSource (clj->js state-rows)
                     :columns (clj->js [{:title "交底状态" :dataIndex "label" :width 200}
                                        {:title "交底单数" :dataIndex "count" :width 110}
                                        {:title "占比" :key "bar" :width 220
                                         :render (fn [_ row]
                                                   (let [c (aget row "count")]
                                                     (r/as-element [antd/progress {:percent (if (pos? (:total ht)) (int (* 100 (/ c (:total ht)))) 0) :size "small" :style {:width 180}}])))}])}]])]))


(defn- survey-closure-section
  "B07 工勘闭环只读汇总: 按工勘生命周期 (待提交/确认中/已确认/已驳回) 聚合项目全部工勘的确认进度/逾期与最近计划日期, 读取时派生, 不门控任何写操作 (收尾阻塞仍由 required_survey_visits 判定)."
  [{:keys [model]}]
  (let [sc (:survey_closure model)
        status-rows (:by-status sc)]
    [shared/panel "工勘闭环汇总" "按工勘生命周期 (待提交/确认中/已确认/已驳回) 聚合项目全部工勘的确认进度/逾期与最近计划日期; 只读派生, 不门控任何写操作" nil
     (if-not (:available sc)
       [shared/empty-state "尚无工勘任务, 按项目适用性登记各次工勘" nil]
       [:div {:style {:display "grid" :gap 12}}
        [antd/space {:wrap true}
         [antd/tag {:color "blue"} (str "工勘 " (:total sc))]
         [antd/tag {:color "default"} (str "待提交 " (:draft sc))]
         [antd/tag {:color "processing"} (str "确认中 " (:in-review sc))]
         [antd/tag {:color "green"} (str "已确认 " (:approved sc))]
         [antd/tag {:color (if (pos? (or (:rejected sc) 0)) "red" "default")} (str "已驳回 " (:rejected sc))]
         [antd/tag {:color (if (pos? (or (:overdue-open sc) 0)) "red" "default")} (str "逾期未确认 " (:overdue-open sc))]
         [antd/tag {:color (if (>= (:closure-pct sc) 100) "green" "gold")} (str "确认闭环率 " (:closure-pct sc) "%")]
         (when-let [np (:nearest-planned sc)] [antd/tag (str "最近计划 " np)])]
        [antd/progress {:percent (:closure-pct sc) :size "small" :style {:width "100%"}}]
        [antd/table {:rowKey "key" :size "small" :pagination false :dataSource (clj->js status-rows)
                     :columns (clj->js [{:title "工勘状态" :dataIndex "label" :width 200}
                                        {:title "工勘数" :dataIndex "count" :width 110}
                                        {:title "占比" :key "bar" :width 220
                                         :render (fn [_ row]
                                                   (let [c (aget row "count")]
                                                     (r/as-element [antd/progress {:percent (if (pos? (:total sc)) (int (* 100 (/ c (:total sc)))) 0) :size "small" :style {:width 180}}])))}])}]])]))


(defn- fieldwork-section
  "B07 工勘,
 E07 交底时限与 E08/E09 现场任务 (本地事实, 外部回传未配置)."
  [context]
  [:div {:style {:display "grid" :gap 20}}
   [record-section context :surveys "surveys" "工勘任务" "按项目适用性登记各次工勘, 责任/日期/交付物明确, 完成须证据并独立确认"
    "登记工勘任务" forms/survey-dialog [(w/text-column :visit_no "次序") (w/text-column :planned_date "计划日期")
                                  (w/text-column :actual_date "实际日期") (w/text-column :deliverable "交付物")
                                  {:title "时限" :key "days" :width 150
                                   :render (fn [_ row]
                                             (let [left (aget row "survey_days_left")
                                                   overdue (true? (aget row "survey_overdue"))
                                                   st (aget row "status")]
                                               (r/as-element (cond overdue [antd/tag {:color "red"} (str "计划已过 " (- left) " 天")]
                                                                   (some? left) [antd/tag {:color "gold"} (str "距计划 " left " 天")]
                                                                   (= "approved" st) [antd/tag {:color "green"} "已确认"]
                                                                   (= "rejected" st) [antd/tag {:color "red"} "已驳回"]
                                                                   :else [:span "—"]))))}]]
   [survey-closure-section context]
   [shared/panel "发货后交底" "发运登记后自动生成, 截止期 = 发运日 + 配置天数 (自然日); 文件清单推CRM未配置, 仅本地签交" nil
    [w/record-table (:handovers (:model context))
     [(w/text-column :code "编号") (w/text-column :shipped_on "发运日期") (w/text-column :deadline "截止日期")
      {:title "时限" :key "days" :width 140
       :render (fn [_ row]
                 (let [left (aget row "handover_days_left") overdue (true? (aget row "handover_overdue")) late (true? (aget row "completed_late"))]
                   (r/as-element (cond overdue [antd/tag {:color "red"} (str "已逾期 " (- left) " 天")]
                                       (some? left) [antd/tag {:color "gold"} (str "剩 " left " 天")]
                                       late [antd/tag {:color "orange"} "逾期完成"]
                                       :else [antd/tag {:color "green"} "按期完成"]))))}
      (w/text-column :completed_on "完成日期") (w/text-column :checklist_note "清单说明")
      {:title "CRM推送" :dataIndex "crm_sync_status" :width 100 :render (fn [v] (if (= v "not_configured") "未配置" v))}
      (state-column)]
     #(record-actions context "handovers" %)]]
   [shared/panel "现场任务 (定位/安装/调试/SAT)" "交底完成后按配置滞后期自动生成, 顺序执行不可乱序; ERP下发与CRM回传未配置" nil
    [w/record-table (sort-by (juxt :handover_id :sequence) (:site_tasks (:model context)))
     [(w/text-column :sequence "序") (w/text-column :title "任务") (w/text-column :planned_start "计划开始")
      {:title "延误" :key "delay" :width 110
       :render (fn [_ row]
                 (r/as-element (if (true? (aget row "site_delayed")) [antd/tag {:color "red"} "计划开始已过"]
                                   (if-let [d (aget row "site_days_to_start")] [antd/tag (str "距开始 " d " 天")] [:span "—"]))))}
      (w/text-column :actual_start "实际开始") (w/text-column :actual_end "实际完成") (w/text-column :result "结果") (state-column)]
     #(record-actions context "site-tasks" %)]]
   [site-task-progress-section context]
   [handover-timeliness-section context]])


(defn- assemblies-section
  "装配台账展示实际开工, 执行步骤明细与独立交检."
  [context]
  [:div {:style {:display "grid" :gap 20}}
   [record-section context :assemblies "assemblies" "装配与交检" "齐套后实际开工 (齐套Gate阻断时拒绝), 上岛/装配/交检/连线/下岛/交接逐步登记, 完工后提交独立交检"
    "建立装配任务" forms/assembly-dialog
    [{:title "BOM来源" :dataIndex "bom_id" :render #(w/related-label (get-in context [:model :boms]) :id :title %)}
     {:title "执行步骤" :dataIndex "steps" :width 420 :render (fn [_ row] (r/as-element [step-timeline (js->clj row :keywordize-keys true)]))}]]
   [assembly-execution-progress-section context]])


(defn- test-execution-section
  "E02/E03 试验执行闭环只读汇总: 按试验生命周期 (草稿/待提交/检验中/已批准/已驳回) 与 SIT/FAT/SAT 类型聚合项目全部试验的执行健康度与必检达标情况, 读取时派生, 不门控任何写操作."
  [{:keys [model]}]
  (let [te (:test_execution model)
        type-rows (:by-type te)]
    [shared/panel "试验执行闭环汇总" "按试验生命周期与 SIT/FAT/SAT 类型聚合项目全部试验的执行健康度与必检达标情况; 只读派生, 不门控任何写操作" nil
     (if-not (:available te)
       [shared/empty-state "尚无试验记录, 装配通过后建立 SIT/FAT/SAT 质量试验" nil]
       [:div {:style {:display "grid" :gap 12}}
        [antd/space {:wrap true}
         [antd/tag {:color "blue"} (str "试验 " (:total te))]
         [antd/tag {:color "default"} (str "草稿 " (:draft te))]
         [antd/tag {:color "default"} (str "待提交 " (:ready te))]
         [antd/tag {:color "processing"} (str "检验中 " (:in-review te))]
         [antd/tag {:color "green"} (str "已批准 " (:approved te))]
         [antd/tag {:color (if (pos? (or (:rejected te) 0)) "red" "default")} (str "已驳回 " (:rejected te))]
         [antd/tag (str "已登记结果 " (:results-recorded te))]
         [antd/tag {:color (if (and (pos? (:total te)) (= (:required-ready te) (:total te))) "green" "gold")} (str "必检达标 " (:required-ready te) "/" (:total te))]
         [antd/tag {:color (if (>= (:closure-pct te) 100) "green" "gold")} (str "批准闭环率 " (:closure-pct te) "%")]]
        [antd/progress {:percent (:closure-pct te) :size "small" :style {:width "100%"}}]
        [antd/table {:rowKey "key" :size "small" :pagination false :dataSource (clj->js type-rows)
                     :columns (clj->js [{:title "试验类别" :dataIndex "label" :width 160}
                                        {:title "试验数" :dataIndex "total" :width 90}
                                        {:title "已批准" :dataIndex "approved" :width 90}
                                        {:title "批准率" :key "bar" :width 220
                                         :render (fn [_ row]
                                                   (let [p (aget row "approved-pct")]
                                                     (r/as-element [antd/progress {:percent p :size "small" :style {:width 180}}])))}])}]])]))


(defn- test-remediation-closure-section
  "E02/E03 试验不合格整改闭环只读汇总: 按试验维度聚合必检不合格自动生成的整改问题是否已全部关闭, 含逾期未关闭预警与闭环率; 只读派生, 不门控任何写操作."
  [{:keys [model]}]
  (let [tr (:test_remediation_closure model)]
    [shared/panel "试验整改闭环汇总" "必检不合格自动生成阻断整改问题, 此处按试验聚合整改是否已全部关闭并给出闭环率; 只读派生, 不门控任何写操作" nil
     (if-not (:available tr)
       [shared/empty-state "尚无试验不合格整改问题, 提交不合格必检结果会自动形成待关闭的整改" nil]
       [:div {:style {:display "grid" :gap 12}}
        [antd/space {:wrap true}
         [antd/tag {:color "blue"} (str "待整改试验 " (:tests-with-remediation tr))]
         [antd/tag {:color "green"} (str "整改已闭环 " (:resolved-tests tr))]
         [antd/tag {:color (if (pos? (or (:pending-tests tr) 0)) "gold" "default")} (str "整改中 " (:pending-tests tr))]
         [antd/tag {:color (if (pos? (or (:overdue-tests tr) 0)) "red" "default")} (str "逾期未闭环 " (:overdue-tests tr))]
         [antd/tag (str "整改问题 " (:issue-closed tr) "/" (:issue-total tr) " 已关闭")]
         [antd/tag {:color (if (pos? (or (:issue-open tr) 0)) "gold" "green")} (str "未关闭 " (:issue-open tr))]
         [antd/tag {:color (if (>= (:closure-pct tr) 100) "green" "gold")} (str "整改闭环率 " (:closure-pct tr) "%")]]
        [antd/progress {:percent (:closure-pct tr) :size "small" :style {:width "100%"}}]])]))


(defn- tests-section
  "质量试验明确类别,逐项记录证据和失败整改. 台账下追加试验执行闭环与整改闭环只读汇总."
  [context]
  [:div {:style {:display "grid" :gap 20}}
   [record-section context :tests "tests" "SIT / FAT / SAT试验" "必需检查项失败自动形成阻断问题,整改关闭后才能独立批准"
    "建立质量试验" forms/test-dialog [(w/text-column :test_type "试验类别")
                                {:title "装配来源" :dataIndex "assembly_id"
                                 :render #(w/related-label (get-in context [:model :assemblies]) :id :title %)}
                                {:title "整改闭环" :dataIndex "test_remediation_state" :width 200
                                 :render (fn [_ row]
                                           (let [state (aget row "test_remediation_state")
                                                 open (aget row "test_remediation_open")
                                                 total (aget row "test_remediation_total")
                                                 overdue (aget row "test_remediation_overdue")]
                                             (r/as-element
                                               (case state
                                                 "resolved" [antd/tag {:color "green"} (str "整改已闭环 " total "/" total)]
                                                 "pending" (into [antd/space {:wrap true}]
                                                                 (concat [[antd/tag {:color "gold"} (str "整改中 " (- total open) "/" total)]]
                                                                         (when (pos? overdue) [[antd/tag {:color "red"} (str "逾期 " overdue)]])))
                                                 [antd/tag {:color "default"} "无整改"]))))}]]
   [test-execution-section context]
   [test-remediation-closure-section context]])


(defn- shipments-section
  "记录放行,真实物流和客户签收验证; 台账下追加发货前条件满足度只读汇总."
  [context]
  [:div {:style {:display "grid" :gap 20}}
   [record-section context :shipments "shipments" "发运与签收" "质量合格后放行,独立审核人依据实际证据验证客户签收"
    "建立发运计划" forms/shipment-dialog [(w/text-column :consignee "收货方") (w/text-column :planned_date "计划日期")
                                    {:title "发货前条件" :dataIndex "preship_checklist" :width 260
                                     :render (fn [v]
                                               (r/as-element (into [antd/space {:wrap true}]
                                                                   (map (fn [c] [antd/tag {:color (if (:satisfied c) "green" "red")} (:label c)])
                                                                        (js->clj v :keywordize-keys true)))))}
                                    (w/text-column :tracking_no "运单编号") (w/text-column :received_on "签收日期")]]
   [preship-readiness-section context]
   [shipment-closure-section context]])


(defn- service-closure-section
  "H11 售后遗留项闭环只读汇总: 按售后生命周期 (待处理/解决审核中/已关闭/已驳回) 聚合项目全部售后异常的期限达成与闭环率, 含逾期未闭环预警, 来源分解 (条件接收自动生成 vs 手工登记) 与最近处理期限; 只读派生, 不门控任何写操作 (解决须证据并独立关闭仍由服务端状态机强制)."
  [{:keys [model]}]
  (let [sv (:service_closure model)
        status-rows (:by-status sv)]
    [shared/panel "售后遗留项闭环汇总" "按售后生命周期 (待处理/解决审核中/已关闭/已驳回) 聚合项目全部售后异常的期限达成与闭环率, 含逾期未闭环与来源分解; 只读派生, 不门控任何写操作" nil
     (if-not (:available sv)
       [shared/empty-state "尚无售后异常, 条件接收或拒收时自动生成, 也可在发运后手工登记" nil]
       [:div {:style {:display "grid" :gap 12}}
        [antd/space {:wrap true}
         [antd/tag {:color "blue"} (str "售后项 " (:total sv))]
         [antd/tag {:color "default"} (str "待处理 " (:open sv))]
         [antd/tag {:color "processing"} (str "解决审核中 " (:in-review sv))]
         [antd/tag {:color "green"} (str "已关闭 " (:closed sv))]
         [antd/tag {:color (if (pos? (or (:rejected sv) 0)) "red" "default")} (str "已驳回 " (:rejected sv))]
         [antd/tag {:color (if (pos? (or (:overdue-unresolved sv) 0)) "red" "default")} (str "逾期未闭环 " (:overdue-unresolved sv))]
         [antd/tag {:color (if (>= (:closure-pct sv) 100) "green" "gold")} (str "闭环率 " (:closure-pct sv) "%")]
         [antd/tag {:color "purple"} (str "条件接收转售后 " (:from-receipt sv))]
         [antd/tag {:color "default"} (str "手工登记 " (:from-manual sv))]
         (when-let [nd (:nearest-due sv)] [antd/tag (str "最近期限 " nd)])]
        [antd/progress {:percent (:closure-pct sv) :size "small" :style {:width "100%"}}]
        [antd/table {:rowKey "key" :size "small" :pagination false :dataSource (clj->js status-rows)
                     :columns (clj->js [{:title "售后状态" :dataIndex "label" :width 200}
                                        {:title "数量" :dataIndex "count" :width 110}
                                        {:title "占比" :key "bar" :width 220
                                         :render (fn [_ row]
                                                   (let [c (aget row "count")]
                                                     (r/as-element [antd/progress {:percent (if (pos? (:total sv)) (int (* 100 (/ c (:total sv)))) 0) :size "small" :style {:width 180}}])))}])}]])]))


(defn- service-turnaround-section
  "H11 售后遗留项处理时限只读汇总: 按登记日期到今天的已历时与承诺期限分段 (<=7 天/8 至 30 天/>30 天/未设期限) 聚合项目全部售后异常, 给出平均已历时、未关闭平均已历时、平均允许天数与未关闭逾期数; 与闭环汇总互补 (本项看时间是否被拖住), 只读派生不门控任何写操作."
  [{:keys [model]}]
  (let [tw (:service_turnaround model)]
    [shared/panel "售后遗留项处理时限" "按登记日期至今的已历时与承诺期限分段聚合全部售后异常, 给出平均历时与未关闭逾期数; 只读派生, 不门控任何写操作" nil
     (if-not (:available tw)
       [shared/empty-state "尚无售后异常, 条件接收或拒收时自动生成, 也可在发运后手工登记" nil]
       [:div {:style {:display "grid" :gap 12}}
        [antd/space {:wrap true}
         [antd/tag {:color "blue"} (str "售后项 " (:total tw))]
         [antd/tag {:color "default"} (str "未关闭 " (:unresolved tw))]
         [antd/tag {:color "geekblue"} (str "平均已历时 " (:avg-days-open tw) " 天")]
         [antd/tag {:color "geekblue"} (str "未关闭平均已历时 " (:avg-unresolved-days-open tw) " 天")]
         [antd/tag {:color "purple"} (str "平均允许 " (:avg-slack-days tw) " 天")]
         [antd/tag {:color (if (pos? (or (:overdue-unresolved tw) 0)) "red" "default")}
          (str "未关闭逾期 " (:overdue-unresolved tw))]]
        [antd/space {:wrap true}
         [:span {:style {:fontWeight 600 :marginRight 4}} "承诺期限分段"]
         [antd/tag {:color "green"} (str "7 天内 " (:short-bucket tw))]
         [antd/tag {:color "gold"} (str "8 至 30 天 " (:medium-bucket tw))]
         [antd/tag {:color (if (pos? (or (:long-bucket tw) 0)) "orange" "default")} (str "超 30 天 " (:long-bucket tw))]
         [antd/tag {:color "default"} (str "未设期限 " (:unspecified-bucket tw))]]])]))


(defn- services-section
  "发运异常和售后处理需要解决证据与独立关闭; 台账下追加售后遗留项闭环只读汇总."
  [context]
  [:div {:style {:display "grid" :gap 20}}
   [record-section context :service_cases "service-cases" "售后异常闭环" "条件接收或拒收保留异常链,解决后再次确认完整接受"
    "登记售后异常" forms/service-dialog [(w/text-column :due_date "处理期限")
                                   {:title "处理时限" :key "svc-days" :width 150
                                    :render (fn [_ row]
                                              (let [left (aget row "service_days_left") overdue (true? (aget row "service_overdue"))]
                                                (r/as-element (cond overdue [antd/tag {:color "red"} (str "已逾期 " (- left) " 天")]
                                                                    (some? left) [antd/tag {:color "gold"} (str "剩 " left " 天")]
                                                                    :else [:span "—"]))))}
                                   (w/text-column :resolution "解决说明")]]
   [service-closure-section context]
   [service-turnaround-section context]])


(defn- overview
  "展示项目要求,尚未完成事项与外部系统状态."
  [{:keys [model editable? project open!] :as context}]
  (let [config (:configuration model)]
    [shared/panel "交付验收要求" (get labels (:source config) "项目交付要求")
     (when (and editable? (contains? #{"draft" "initiated" "planning"} (:status project)))
       [antd/button {:on-click #(open! (forms/configuration-dialog context))} "配置交付要求"])
     [:div {:style {:display "flex" :gap 8 :flexWrap "wrap" :marginBottom 16}}
      (for [stage (:required_stages config)] ^{:key stage} [antd/tag (get labels stage stage)])
      (for [test (:required_test_types config)] ^{:key test} [antd/tag {:color "blue"} test])
      [antd/tag {:color "purple"} (str "工勘 " (or (:required_survey_visits config) 0) " 次")]
      (for [c (:pre_ship_conditions config)] ^{:key c} [antd/tag {:color "orange"} (get {"warehouse_in" "发货前须入库确认" "payment" "发货前须提货款确认"} c c)])
      [antd/tag (str "交底截止 +" (or (:handover_deadline_days config) 2) " 天")]
      [antd/tag (str "现场滞后 +" (or (:site_lag_days config) 2) " 天")]]
     (when (seq (:blockers model))
       [:> Alert {:type "warning" :showIcon true :message "交付尚有待完成事项"
                  :description (r/as-element [:ul {:style {:paddingLeft 20 :margin 0}}
                                              (for [text (:blockers model)] ^{:key text} [:li text])])}])
     [:p {:style {:marginBottom 0 :color "#718096" :fontSize 12}}
      (if (= "not_configured" (:external_sync_status model)) "外部系统未配置,此页显示项目内登记与审批记录." "外部同步状态以实际回执为准.")]]))


(def detail-fields
  "交付明细中可读的业务字段."
  [[:code "编号"] [:title "标题"] [:needed_on "需求日期"] [:consignee "收货方"] [:delivery_address "交付地址"]
   [:planned_date "计划发运日期"] [:shipped_on "实际发运日期"] [:tracking_no "运单编号"]
   [:received_on "签收日期"] [:receiver_name "实际收货人"] [:due_date "处理期限"]
   [:exception_reason "异常原因"] [:resolution "解决记录"] [:decision_reason "审核结论"]])


(defn- evidence-text
  "用确切文档版本的名称解释证据列表."
  [documents ids]
  (str/join ", " (map #(w/related-label documents :id :title %) (js->clj ids))))


(defn- check-table
  "展示实际试验结果及真实整改问题名称."
  [governance checks]
  [w/record-table checks
   [(w/text-column :code "检查编号") {:title "结果" :dataIndex "passed" :render #(if % "通过" "失败")}
    (w/text-column :actual "实际结果")
    {:title "证据版本" :dataIndex "evidence_ids" :render #(evidence-text (:documents governance) %)}
    {:title "整改问题" :dataIndex "issue_id" :render #(w/related-label (:issues governance) :id :title %)}] nil])


(defn- record-history
  "保留可展开的历次复验,签收和各阶段证据."
  [governance row]
  [:div
   (for [[key label] [[:evidence_ids "审批证据"] [:kit_evidence_ids "齐套证据"] [:start_evidence_ids "开工证据"]
                      [:dispatch_evidence_ids "发运证据"] [:receipt_evidence_ids "签收证据"]]
         :when (seq (get row key))]
     ^{:key key} [:p (str label ": " (evidence-text (:documents governance) (get row key)))])
   (for [[index entry] (map-indexed vector (:result_history row))]
     ^{:key index} [:details {:style {:marginTop 12}}
                    [:summary (str "第 " (inc index) " 次试验记录 / 项目版本 " (:project_version entry))]
                    [check-table governance (:checks entry)]])
   (when (seq (:receipt_history row))
     [:details {:style {:marginTop 12}}
      [:summary "历次签收验证"]
      [w/record-table (:receipt_history row)
       [(w/text-column :received_on "签收日期") (w/text-column :receiver_name "实际收货人")
        {:title "结果" :dataIndex "acceptance" :render #(get labels % (get w/labels % %))}
        {:title "证据版本" :dataIndex "receipt_evidence_ids" :render #(evidence-text (:documents governance) %)}] nil]])])


(defn- record-details
  "逐行展示冻结物料,质量准则和实际结果,不输出原始JSON."
  [{:keys [governance planning]} row on-close]
  [antd/modal {:title (str "交付明细 / " (:title row)) :open true :footer nil :onCancel on-close :width 1000 :destroyOnHidden true}
   [:dl {:style {:display "grid" :gridTemplateColumns "130px 1fr" :gap 10}}
    (for [[key label] detail-fields :when (some? (get row key))]
      ^{:key key} [:<> [:dt {:style {:color "#718096"}} label] [:dd {:style {:margin 0}} (shared/display-value (get row key))]])
    [:dt "关联任务"] [:dd (w/related-label (:tasks planning) :task_id :name (:task_id row))]
    [:dt "URS版本"] [:dd (str/join ", " (map #(w/related-label (:requirements governance) :id :code %) (:requirement_ids row)))]]
   (when (seq (:items row)) [w/record-table (or (seq (:availability row)) (:items row))
                             [(w/text-column :code "物料编号") (w/text-column :name "物料名称")
                              (w/text-column :quantity "冻结数量") (w/text-column :unit "单位")
                              (w/text-column :available_quantity "实际可用量")] nil])
   (when (seq (:criteria row)) [w/record-table (:criteria row)
                                [(w/text-column :code "检查编号") (w/text-column :title "验收标准")
                                 {:title "必需项" :dataIndex "required" :render #(if % "是" "否")}] nil])
   (when (seq (:checks row)) [check-table governance (:checks row)])
   [record-history governance row]])


(defn- content
  "按交付链环节组织可执行的工作台页签."
  [context]
  [:div {:style {:display "grid" :gap 20}}
   [overview context]
   [antd/tabs {:items (mapv (fn [[key label component]]
                              {:key key :label label :children (r/as-element [component context])})
                            [["materials" "备料与BOM" materials-section]
                             ["direct-ships" "直发申请" direct-ships-section] ["assemblies" "装配交检" assemblies-section]
                             ["tests" "质量试验" tests-section] ["shipments" "发运签收" shipments-section]
                             ["fieldwork" "工勘与现场" fieldwork-section]
                             ["services" "售后闭环" services-section]
                             ["order-matches" "订单匹配" ext/order-match-section]
                             ["procurements" "采购追踪" ext/procurement-section]
                             ["export-requests" "国际出口" ext/export-section]
                             ["unfreezes" "交期解冻" ext/unfreeze-section]])}]])


(defn delivery-workspace
  "加载交付,需求证据与任务,成功写入后刷新项目统一版本."
  [project revision options changed!]
  (let [project-base (str "/projects/" (:project_id project)) base (str project-base "/delivery")
        resource (shared/use-resource base {} [revision])
        governance (shared/use-resource (str project-base "/governance") {} [revision])
        planning (shared/use-resource (str project-base "/planning") {} [revision])
        [dialog set-dialog!] (hooks/use-state nil) [detail set-detail!] (hooks/use-state nil)
        edit? (shared/use-permission "pms:project:edit") review? (shared/use-permission "pms:quality:approve")
        writable? (not (contains? #{"closed" "cancelled" "paused"} (:status project)))
        context {:base base :model (:data resource) :governance (:data governance) :planning (:data planning)
                 :options options :project project :editable? (and edit? writable?) :approve? (and review? writable?)
                 :executing? (and edit? (contains? #{"execution" "closing"} (:status project)))
                 :open! set-dialog! :inspect! set-detail!}
        loading? (some #(and (:loading? %) (nil? (:data %))) [resource governance planning])
        error (some :error [resource governance planning])]
    [:div
     [w/resource-view (assoc resource :error error :loading? loading? :data (when-not loading? (:data resource)))
      (fn [_] [content context])]
     (when dialog [forms/dialog (merge dialog {:project project :on-close #(set-dialog! nil)
                                               :on-saved (fn [_] (set-dialog! nil) (changed!))})])
     (when detail [record-details context detail #(set-detail! nil)])]))
