(ns com.ruoyi.frontend.pages.pms.pbs-board
  "订单项目 PBS 产品结构全景看板: 顶部 11 阶段里程碑灯带 + 左侧结构树 + 右侧专项页签."
  (:require
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.pms.widgets :as w]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def stage-defs
  [["initiated" "项目立项"] ["design_prep" "设计准备"] ["rd_design" "研发设计"]
   ["kitting" "零件齐套"] ["assembly" "装配管理"] ["sit" "SIT管理"]
   ["fat" "FAT管理"] ["shipment" "发货"] ["site" "现场安装调试"]
   ["sat" "SAT"] ["closure" "项目收尾"]])


(defn- stage-color
  [status]
  (case status
    "done" {:bg "#f6ffed" :bd "#b7eb8f" :fg "#389e0d" :dot "#52c41a" :lbl "已完成"}
    "active" {:bg "#e6f4ff" :bd "#91caff" :fg "#0958d9" :dot "#1677ff" :lbl "进行中"}
    "warn" {:bg "#fff2f0" :bd "#ffccc7" :fg "#cf1322" :dot "#f5222d" :lbl "阻塞/逾期"}
    {:bg "#f8fafc" :bd "#e2e8f0" :fg "#64748b" :dot "#94a3b8" :lbl "未开始"}))


(defn- stage-statuses
  "根据项目状态、关口、齐套、装配、试验、发运与收尾推导 11 阶段灯色."
  [project gov del]
  (let [ps (:status project)
        rank (get {"draft" 0 "initiated" 1 "planning" 2 "execution" 5 "closing" 10 "closed" 11} ps 0)
        tests (:tests del)
        test-ok? (fn [t] (some #(and (= t (:test_type %)) (= "approved" (:status %))) tests))
        kit-pct (get-in del [:kitting_rollup :kit_percent] 0)
        asm-ok? (some #(= "approved" (:status %)) (:assemblies del))
        ship-ok? (some #(= "received" (:status %)) (:shipments del))
        blocker? (pos? (count (filter #(and (= "blocker" (:severity %)) (not= "closed" (:status %))) (:issues gov))))]
    {"initiated" (if (>= rank 1) "done" "active")
     "design_prep" (cond (>= rank 3) "done" (= rank 2) "active" :else "todo")
     "rd_design" (cond (>= rank 5) "done" (>= rank 2) "active" :else "todo")
     "kitting" (cond (>= kit-pct 100) "done" (pos? kit-pct) "active" (>= rank 5) "active" :else "todo")
     "assembly" (cond asm-ok? "done" (seq (:assemblies del)) "active" :else "todo")
     "sit" (cond (test-ok? "SIT") "done" blocker? "warn" (some #(= "SIT" (:test_type %)) tests) "active" :else "todo")
     "fat" (cond (test-ok? "FAT") "done" (some #(= "FAT" (:test_type %)) tests) "active" :else "todo")
     "shipment" (cond ship-ok? "done" (seq (:shipments del)) "active" :else "todo")
     "site" (cond (some #(= "closed" (:status %)) (:site_tasks del)) "done" (seq (:site_tasks del)) "active" :else "todo")
     "sat" (cond (test-ok? "SAT") "done" (some #(= "SAT" (:test_type %)) tests) "active" :else "todo")
     "closure" (cond (= ps "closed") "done" (= ps "closing") "active" :else "todo")}))


(defn milestone-strip
  "顶部 11 阶段里程碑状态灯带."
  [project gov del]
  (let [states (stage-statuses project gov del)]
    [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(92px, 1fr))" :gap 6}}
     (for [[k lbl] stage-defs
           :let [c (stage-color (get states k "todo"))]]
       ^{:key k}
       [:div {:style {:padding "7px 8px" :borderRadius 6 :textAlign "center"
                      :background (:bg c) :border (str "1px solid " (:bd c))}}
        [:div {:style {:display "flex" :alignItems "center" :justifyContent "center" :gap 4}}
         [:span {:style {:width 7 :height 7 :borderRadius "50%" :background (:dot c) :flexShrink 0}}]
         [:span {:style {:fontSize 11.5 :fontWeight 600 :color (:fg c) :whiteSpace "nowrap"}} lbl]]
        [:div {:style {:fontSize 10 :color (:fg c) :opacity 0.85 :marginTop 2}} (:lbl c)]])]))


(defn- node-level
  [t]
  (case t "main" 1 "sub" 2 "machine" 3 1))


(defn- filter-nodes
  [nodes q lvl]
  (let [ql (str/lower-case (str/trim (or q "")))]
    (filterv (fn [n]
               (and (or (= lvl 0) (<= (node-level (:node_type n)) lvl))
                    (or (empty? ql)
                        (str/includes? (str/lower-case (str (:node_code n) " " (:name n))) ql))))
             nodes)))


(defn pbs-tree-panel
  "左侧 PBS 产品结构树与层级筛选."
  [nodes selected set-selected!]
  (let [[q set-q!] (hooks/use-state "")
        [lvl set-lvl!] (hooks/use-state 0)
        shown (filter-nodes nodes q lvl)]
    [:div {:style {:border "1px solid #e4e8ee" :borderRadius 10 :padding 14 :background "#fff" :display "grid" :gap 10 :alignContent "start"}}
     [:div {:style {:fontWeight 650 :fontSize 14}} "PBS 产品结构树"]
     [antd/input {:size "small" :allowClear true :placeholder "搜索节点编号/名称"
                  :value q :onChange #(set-q! (.. % -target -value))}]
     [antd/space {:size 4 :wrap true}
      (for [[n lbl] [[0 "全部"] [1 "1级"] [2 "2级"] [3 "3级"]]]
        ^{:key n}
        [antd/button {:size "small" :type (if (= lvl n) "primary" "default")
                      :on-click #(set-lvl! n)} lbl])]
     [:div {:style {:display "grid" :gap 4 :maxHeight 360 :overflowY "auto"}}
      [:div {:style {:padding "6px 8px" :borderRadius 6 :cursor "pointer" :fontSize 12.5
                     :background (if (nil? selected) "#e6f4ff" "transparent")
                     :fontWeight (if (nil? selected) 600 400)}
             :on-click #(set-selected! nil)} "全部节点（整项目汇总）"]
      (for [nd shown
            :let [lv (node-level (:node_type nd))
                  on? (= selected (:node_id nd))]]
        ^{:key (:node_id nd)}
        [:div {:style {:padding "6px 8px" :paddingLeft (+ 8 (* 12 (dec lv))) :borderRadius 6
                       :cursor "pointer" :fontSize 12
                       :background (if on? "#e6f4ff" "transparent")
                       :color (if on? "#0958d9" "#334155")
                       :fontWeight (if on? 600 400)}
               :on-click #(set-selected! (:node_id nd))}
         [:span {:style {:fontSize 10.5 :color "#94a3b8" :marginRight 5}}
          (case (:node_type nd) "main" "主" "sub" "子" "机")]
         (str (:name nd) " · " (:node_code nd))])]]))


(defn- scope-ids
  "选定节点及其所有子节点 ID 集合; 未选节点返回 nil (不筛选)."
  [nodes selected]
  (when selected
    (loop [ids #{selected} frontier [selected]]
      (let [kids (filterv #(contains? (set frontier) (:parent_id %)) nodes)]
        (if (empty? kids)
          ids
          (recur (into ids (map :node_id kids)) (mapv :node_id kids)))))))


(def step-labels
  {"not_started" "未开始" "on_island" "上岛" "assembling" "装配"
   "unit_inspection" "单机交检" "wiring_inspection" "连线交检"
   "off_island" "下岛" "handover" "交接"})


(def state-labels
  {"draft" "草稿" "open" "待处理" "in_progress" "进行中" "in_review" "待审批"
   "approved" "已批准" "rejected" "已驳回" "received" "已签收/到齐"
   "released" "已放行" "shipped" "已发运" "closed" "已关闭" "waived" "已豁免"
   "not_started" "未发起" "registered" "已登记" "none" "无关口"})


(defn- lbl-of [s] (get state-labels s s))


(defn- gates-dq-tab
  "需求/DQ 与关口检查页签 (对标 P19, P25-P27)."
  [gov]
  (let [gates (or (:gate_progress gov) [])
        dqs (or (:dqs gov) [])
        reqs (or (:requirements gov) [])
        passed (count (filter :passed gates))]
    [:div {:style {:display "grid" :gap 12}}
     [antd/space {:wrap true}
      [antd/tag {:color "blue"} (str "URS 需求 " (count reqs))]
      [antd/tag {:color "cyan"} (str "DQ 确认 " (count dqs))]
      [antd/tag {:color "green"} (str "关口放行 " passed " / " (count gates))]]
     [:div {:style {:fontWeight 600 :fontSize 13}} "关口评审进展（G1/主机/附件/G7 等）"]
     [w/record-table gates
      [(w/text-column :title "关口名称") (w/text-column :gate_type "类型")
       {:title "通过项" :key "chk" :width 100
        :render (fn [_ r] (str (aget r "passed_checks") "/" (aget r "total_checks")))}
       {:title "状态" :dataIndex "status" :width 100 :render #(lbl-of %)}] nil]
     [:div {:style {:fontWeight 600 :fontSize 13 :marginTop 4}} "DQ 文件确认清单"]
     [w/record-table dqs
      [(w/text-column :code "DQ 编号") (w/text-column :title "确认事项")
       {:title "状态" :dataIndex "status" :width 100 :render #(lbl-of %)}] nil]]))


(defn- kitting-proc-tab
  "零件齐套、缺件下钻与六类采购追踪页签 (对标 P21-P24, P29-P30)."
  [del selected ids]
  (let [rollup (:kitting_rollup del)
        nd (when selected (first (filter #(= selected (:node_id %)) (:nodes rollup))))
        kit-pct (if nd (:kit_percent nd) (or (:kit_percent rollup) 0))
        req-ln (if nd (:required_lines nd) (or (:required_lines rollup) 0))
        cmp-ln (if nd (:complete_lines nd) (or (:complete_lines rollup) 0))
        bom-cnt (if nd (:bom_count nd) (or (:bom_count rollup) 0))
        shortages (filterv #(or (nil? ids) (contains? ids (:node_id %))) (:shortages rollup))
        procs (filterv #(or (nil? ids) (nil? (:node_id %)) (contains? ids (:node_id %))) (:procurements del))]
    [:div {:style {:display "grid" :gap 12}}
     [antd/space {:wrap true}
      [antd/tag {:color "blue"} (str "冻结BOM " bom-cnt)]
      [antd/tag {:color "green"} (str "齐套行 " cmp-ln " / " req-ln)]
      [antd/tag {:color (if (seq shortages) "red" "green")} (str "缺件行 " (count shortages))]
      [antd/tag {:color "purple"} (str "采购追踪 " (count procs))]]
     [:div {:style {:display "flex" :alignItems "center" :gap 12}}
      [:span {:style {:fontSize 12.5 :color "#475569" :whiteSpace "nowrap"}} "当前节点齐套率"]
      [antd/progress {:percent kit-pct :size "small" :style {:maxWidth 320}}]]
     [:div {:style {:fontWeight 600 :fontSize 13}} "缺件清单下钻（Shortage List）"]
     [w/record-table shortages
      [(w/text-column :bom_code "BOM") (w/text-column :code "物料编码")
       (w/text-column :name "物料名称") (w/text-column :quantity "需求量")
       (w/text-column :available_quantity "可用量")
       {:title "缺口" :dataIndex "shortage" :width 80
        :render #(r/as-element [antd/tag {:color "red"} (str %)])}] nil]
     [:div {:style {:fontWeight 600 :fontSize 13 :marginTop 4}} "六类采购分类追踪"]
     [w/record-table procs
      [(w/text-column :code "采购编号") (w/text-column :title "标题")
       (w/text-column :supplier "供应商") (w/text-column :promised_date "承诺交期")
       {:title "到货率" :dataIndex "received_pct" :width 90 :render #(str (or % 0) "%")}
       {:title "延期" :dataIndex "delayed" :width 80
        :render #(r/as-element (if % [antd/tag {:color "red"} "已延期"] [antd/tag {:color "green"} "正常"]))}] nil]]))


(defn- assembly-test-tab
  "装配六步工序与 SIT/FAT/SAT 试验整改页签 (对标 P36-P40)."
  [del]
  (let [asms (or (:assemblies del) [])
        tests (or (:tests del) [])]
    [:div {:style {:display "grid" :gap 12}}
     [:div {:style {:fontWeight 600 :fontSize 13}} "装配执行进度（上岛/装配/交检/下岛/交接）"]
     [w/record-table asms
      [(w/text-column :code "装配编号") (w/text-column :title "装配任务")
       {:title "当前工序" :dataIndex "current_step" :width 110 :render #(get step-labels % %)}
       {:title "工序进度" :key "stp" :width 150
        :render (fn [_ r]
                  (let [c (or (aget r "step_count") 0)
                        t (max 1 (or (aget r "step_total") 6))]
                    (r/as-element [antd/progress {:percent (int (* 100 (/ c t))) :size "small"
                                                  :format (fn [_] (str c "/" t "步"))}])))}
       {:title "状态" :dataIndex "status" :width 95 :render #(lbl-of %)}] nil]
     [:div {:style {:fontWeight 600 :fontSize 13 :marginTop 4}} "SIT / FAT / SAT 试验执行与整改"]
     [w/record-table tests
      [(w/text-column :code "试验编号") (w/text-column :test_type "类型")
       (w/text-column :title "试验名称")
       {:title "必检通过" :key "reqp" :width 100
        :render (fn [_ r] (str (or (aget r "test_required_passed") 0) "/" (or (aget r "test_criteria_required") 0)))}
       {:title "整改待闭环" :key "rem" :width 110
        :render (fn [_ r]
                  (let [o (or (aget r "test_remediation_open") 0)
                        tot (or (aget r "test_remediation_total") 0)]
                    (r/as-element [antd/tag {:color (cond (pos? o) "red" (pos? tot) "green" :else "default")}
                                   (str o "/" tot)])))}
       {:title "状态" :dataIndex "status" :width 95 :render #(lbl-of %)}] nil]]))


(defn- ship-tab
  "发运单、国际出口申请与项目交底页签内容 (对标 P41-P47)."
  [del]
  (let [ships (or (:shipments del) [])
        exports (or (:export_requests del) [])
        handovers (or (:handovers del) [])
        g7-ok? (get-in del [:handover_g7 :passed])]
    [:div {:style {:display "grid" :gap 12}}
     [antd/space {:wrap true}
      [antd/tag {:color "blue"} (str "发运单 " (count ships))]
      [antd/tag {:color "purple"} (str "国际出口单 " (count exports))]
      [antd/tag {:color (if g7-ok? "green" "orange")}
       (str "G7交底关口: " (if g7-ok? "已放行" "未放行"))]]
     [:div {:style {:fontWeight 600 :fontSize 13}} "外向交货发运单"]
     [w/record-table ships
      [(w/text-column :code "发运编号") (w/text-column :title "发运事项")
       (w/text-column :tracking_no "运单号") (w/text-column :shipped_on "发运日期")
       {:title "状态" :dataIndex "status" :width 100 :render #(lbl-of %)}] nil]
     [:div {:style {:fontWeight 600 :fontSize 13 :marginTop 4}} "国际项目出口申请"]
     [w/record-table exports
      [(w/text-column :code "出口编号") (w/text-column :title "申请标题")
       (w/text-column :customer_name "海外客户") (w/text-column :planned_factory_date "计划出厂")
       {:title "状态" :dataIndex "status" :width 100 :render #(lbl-of %)}] nil]
     [:div {:style {:fontWeight 600 :fontSize 13 :marginTop 4}} "项目交底与 G7 关口"]
     [w/record-table handovers
      [(w/text-column :code "交底编号") (w/text-column :title "交底事项")
       (w/text-column :deadline "截止日期") {:title "状态" :dataIndex "status" :width 90 :render #(lbl-of %)}
       {:title "G7状态" :dataIndex "gate_g7_status" :width 90 :render #(lbl-of %)}] nil]]))


(defn- detail-tabs
  "右侧专项明细视图页签."
  [overview-el gov del selected ids]
  [antd/tabs
   {:items
    [{:key "all" :label "全景总览" :children (r/as-element overview-el)}
     {:key "gates" :label "需求/DQ与关口" :children (r/as-element [gates-dq-tab gov])}
     {:key "proc" :label "齐套与采购" :children (r/as-element [kitting-proc-tab del selected ids])}
     {:key "test" :label "装配与SIT/FAT" :children (r/as-element [assembly-test-tab del])}
     {:key "ship" :label "发运/出口与交底" :children (r/as-element [ship-tab del])}]}])


(defn pbs-layout
  "组合顶部 11 阶段灯带、左侧 PBS 产品结构树与右侧 5 个专项页签."
  [{:keys [project nodes gov del overview-el]}]
  (let [[selected set-selected!] (hooks/use-state nil)
        ids (scope-ids nodes selected)]
    [:div {:style {:display "grid" :gap 14}}
     [milestone-strip project gov del]
     [:div {:style {:display "grid" :gridTemplateColumns "260px 1fr" :gap 16 :alignItems "start"}}
      [pbs-tree-panel nodes selected set-selected!]
      [:div {:style {:minWidth 0 :background "#fff" :border "1px solid #e4e8ee" :borderRadius 10 :padding "8px 16px 16px"}}
       [detail-tabs overview-el gov del selected ids]]]]))
