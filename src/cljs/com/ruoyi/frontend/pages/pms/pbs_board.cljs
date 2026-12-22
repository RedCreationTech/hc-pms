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


(defn- ship-tab
  "发运、国际出口与交底页签内容."
  [del]
  (let [exports (:export_requests del)
        handovers (:handovers del)
        g7-ok? (get-in del [:handover_g7 :passed])]
    [:div {:style {:display "grid" :gap 12}}
     [antd/space {:wrap true}
      [antd/tag {:color "blue"} (str "发运单 " (count (:shipments del)))]
      [antd/tag {:color "purple"} (str "国际出口单 " (count exports))]
      [antd/tag {:color (if g7-ok? "green" "orange")}
       (str "G7交底关口: " (if g7-ok? "已放行" "未放行"))]]
     [w/record-table handovers
      [(w/text-column :code "交底编号") (w/text-column :title "交底事项")
       (w/text-column :deadline "截止日期") (w/text-column :status "状态")
       (w/text-column :gate_g7_status "G7状态")] nil]]))


(defn- detail-tabs
  "右侧专项明细视图页签."
  [overview-el gov del ids]
  (let [match-node? (fn [r] (or (nil? ids) (nil? (:node_id r)) (contains? ids (:node_id r))))
        procs (filterv match-node? (:procurements del))]
    [antd/tabs
     {:items
      [{:key "all" :label "全景总览" :children (r/as-element overview-el)}
       {:key "gates" :label "需求/DQ与关口"
        :children (r/as-element
                    [w/record-table (:gate_progress gov)
                     [(w/text-column :title "关口名称") (w/text-column :gate_type "类型")
                      {:title "通过项" :key "chk" :width 100 :render (fn [_ r] (str (aget r "passed_checks") "/" (aget r "total_checks")))}
                      (w/text-column :status "状态")] nil])}
       {:key "proc" :label "齐套与采购"
        :children (r/as-element
                    [w/record-table procs
                     [(w/text-column :code "采购编号") (w/text-column :title "标题")
                      (w/text-column :supplier "供应商") (w/text-column :promised_date "承诺交期")
                      {:title "到货率" :dataIndex "received_pct" :width 100 :render #(str (or % 0) "%")}
                      {:title "延期" :dataIndex "delayed" :width 80 :render #(if % "已延期" "正常")}] nil])}
       {:key "test" :label "装配与SIT/FAT"
        :children (r/as-element
                    [w/record-table (:tests del)
                     [(w/text-column :code "试验编号") (w/text-column :test_type "类型")
                      (w/text-column :title "名称") (w/text-column :status "状态")] nil])}
       {:key "ship" :label "发运/出口与交底"
        :children (r/as-element [ship-tab del])}]}]))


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
       [detail-tabs overview-el gov del ids]]]]))
