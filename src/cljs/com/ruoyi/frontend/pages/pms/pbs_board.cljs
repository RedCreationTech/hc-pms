(ns com.ruoyi.frontend.pages.pms.pbs-board
  "订单项目 PBS 产品结构全景看板 (PPT P19/P25-30/P36-40/P43/P47):
   顶部 11 阶段可点击时间轴 + 左侧 All/1/2/3/4 层级结构树 + 右侧专项页签与缺件/试验项下钻弹窗."
  (:require
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [com.ruoyi.frontend.pages.pms.widgets :as w]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def stage-defs
  [["initiated" "项目立项" "all"] ["design_prep" "设计准备" "gates"] ["rd_design" "研发设计" "gates"]
   ["kitting" "零件齐套" "proc"] ["assembly" "装配管理" "test"] ["sit" "SIT管理" "test"]
   ["fat" "FAT管理" "test"] ["shipment" "发货" "ship"] ["site" "现场安装调试" "ship"]
   ["sat" "SAT" "ship"] ["closure" "项目收尾" "all"]])


(defn- stage-color
  [status]
  (case status
    "done" {:bg "#f6ffed" :bd "#b7eb8f" :fg "#389e0d" :dot "#52c41a" :lbl "已完成"}
    "active" {:bg "#e6f4ff" :bd "#91caff" :fg "#0958d9" :dot "#1677ff" :lbl "进行中"}
    "warn" {:bg "#fff2f0" :bd "#ffccc7" :fg "#cf1322" :dot "#f5222d" :lbl "阻塞/逾期"}
    {:bg "#f8fafc" :bd "#e2e8f0" :fg "#64748b" :dot "#94a3b8" :lbl "未开始"}))


(defn- stage-statuses
  "根据项目状态、关口、齐套、装配、试验、发运与收尾推导 11 阶段灯色 (缺件/延期/试验不合格标红告警)."
  [project gov del]
  (let [ps (:status project)
        rank (get {"draft" 0 "initiated" 1 "planning" 2 "execution" 5 "closing" 10 "closed" 11} ps 0)
        tests (:tests del)
        test-ok? (fn [t] (some #(and (= t (:test_type %)) (= "approved" (:status %))) tests))
        test-warn? (fn [t] (some #(and (= t (:test_type %))
                                       (or (= "rejected" (:status %))
                                           (pos? (or (:test_remediation_open %) 0))))
                                 tests))
        kit-pct (get-in del [:kitting_rollup :kit_percent] 0)
        shortage? (pos? (count (get-in del [:kitting_rollup :shortages] [])))
        delayed-proc? (boolean (some :delayed (:procurements del)))
        asm-ok? (some #(= "approved" (:status %)) (:assemblies del))
        ship-ok? (some #(= "received" (:status %)) (:shipments del))
        blocker? (pos? (count (filter #(and (= "blocker" (:severity %)) (not= "closed" (:status %))) (:issues gov))))]
    {"initiated" (if (>= rank 1) "done" "active")
     "design_prep" (cond (>= rank 3) "done" (= rank 2) "active" :else "todo")
     "rd_design" (cond (>= rank 5) "done" (>= rank 2) "active" :else "todo")
     "kitting" (cond (and (>= kit-pct 100) (not delayed-proc?)) "done"
                     (or shortage? delayed-proc?) "warn"
                     (or (pos? kit-pct) (>= rank 5)) "active"
                     :else "todo")
     "assembly" (cond asm-ok? "done" (seq (:assemblies del)) "active" :else "todo")
     "sit" (cond (test-warn? "SIT") "warn" (test-ok? "SIT") "done" blocker? "warn" (some #(= "SIT" (:test_type %)) tests) "active" :else "todo")
     "fat" (cond (test-warn? "FAT") "warn" (test-ok? "FAT") "done" (some #(= "FAT" (:test_type %)) tests) "active" :else "todo")
     "shipment" (cond ship-ok? "done" (seq (:shipments del)) "active" :else "todo")
     "site" (cond (some #(= "closed" (:status %)) (:site_tasks del)) "done" (seq (:site_tasks del)) "active" :else "todo")
     "sat" (cond (test-warn? "SAT") "warn" (test-ok? "SAT") "done" (some #(= "SAT" (:test_type %)) tests) "active" :else "todo")
     "closure" (cond (= ps "closed") "done" (= ps "closing") "active" :else "todo")}))


(def ^:private stage-patterns
  {"initiated" #"立项|章程" "design_prep" #"设计准备|工勘|预投" "rd_design" #"研发|设计|DQ"
   "kitting" #"齐套|备料|采购" "assembly" #"装配|上岛" "sit" #"SIT|联调"
   "fat" #"FAT|出厂验收" "shipment" #"发货|发运|出口" "site" #"现场|安装|调试"
   "sat" #"SAT" "closure" #"收尾|结项|归档"})


(defn- stage-dates
  [project plan]
  (let [tasks (or (:tasks plan) [])]
    (into {}
          (for [[k _ _] stage-defs
                :let [pat (get stage-patterns k)
                      matched (filterv #(and pat (re-find pat (str (:name %)))) tasks)
                      dates (sort (keep #(or (:planned_end %) (:start_date %)) matched))
                      d (cond (seq dates) (last dates)
                              (= k "initiated") (:start_date project)
                              (= k "closure") (or (:customer_delivery_date project) (:end_date project))
                              :else nil)]]
            [k d]))))


(defn milestone-strip
  "顶部 11 阶段可点击圆点时间轴 (PPT P19/P36/P40: 阶段计划日期 + 异常红点警示)."
  [project gov del & [active-stage on-stage-click plan]]
  (let [states (stage-statuses project gov del)
        dates (stage-dates project plan)]
    [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(92px, 1fr))" :gap 6
                   :padding "12px 10px" :borderRadius 10 :background "#fff" :border "1px solid #e4e8ee"}}
     (for [[k lbl target-tab] stage-defs
           :let [st (get states k "todo")
                 c (stage-color st)
                 sel? (= active-stage k)
                 dt (get dates k)]]
       ^{:key k}
       [:div {:role (when on-stage-click "button")
              :on-click (when on-stage-click #(on-stage-click k target-tab))
              :style {:padding "8px 6px" :borderRadius 8 :textAlign "center"
                      :cursor (if on-stage-click "pointer" "default")
                      :background (if sel? "#e6f4ff" (:bg c))
                      :border (str (if sel? "2px solid #1677ff" (str "1px solid " (:bd c))))
                      :transition "all 0.15s"}}
        [:div {:style {:display "flex" :alignItems "center" :justifyContent "center" :marginBottom 4}}
         [:span {:style {:width 12 :height 12 :borderRadius "50%" :background (:dot c)
                         :boxShadow (cond sel? "0 0 0 3px rgba(22,119,255,0.22)"
                                          (= st "warn") "0 0 0 3px rgba(245,34,45,0.18)"
                                          :else nil)
                         :display "inline-block"}}]]
        [:div {:style {:fontSize 11.5 :fontWeight 650 :color (if sel? "#0958d9" (:fg c)) :whiteSpace "nowrap"}} lbl]
        [:div {:style {:fontSize 10 :color (:fg c) :opacity 0.85 :marginTop 2}} (:lbl c)]
        [:div {:style {:fontSize 9.5 :color "#64748b" :fontFamily "monospace" :marginTop 2}}
         (or (when (and dt (>= (count dt) 10)) (subs dt 0 10)) "—")]])]))


(defn- node-level
  [t]
  (case t "main" 1 "sub" 2 "machine" 3 "part" 4 1))


(defn- filter-nodes
  [nodes q lvl]
  (let [ql (str/lower-case (str/trim (or q "")))]
    (filterv (fn [n]
               (and (or (= lvl 0) (<= (node-level (:node_type n)) lvl))
                    (or (empty? ql)
                        (str/includes? (str/lower-case (str (:node_code n) " " (:name n))) ql))))
             nodes)))


(defn pbs-tree-panel
  "左侧 PBS 产品结构树与 All/1/2/3/4 层级筛选 (支持一键折叠 ⇇)."
  [nodes selected set-selected! on-collapse]
  (let [[q set-q!] (hooks/use-state "")
        [lvl set-lvl!] (hooks/use-state 0)
        shown (filter-nodes nodes q lvl)]
    [:div {:style {:border "1px solid #e4e8ee" :borderRadius 10 :padding 14 :background "#fff" :display "grid" :gap 10 :alignContent "start"}}
     [:div {:style {:fontWeight 650 :fontSize 14 :display "flex" :justifyContent "space-between" :alignItems "center" :gap 4}}
      [:span "PBS 结构树"]
      [antd/space {:size 4}
       [antd/tag {:style {:marginRight 0 :fontSize 11}} (str (count nodes))]
       (when on-collapse
         [antd/button {:size "small" :type "text" :title "折叠结构树" :style {:padding "0 4px"}
                       :on-click on-collapse} "⇇"])]]
     [antd/input {:size "small" :allowClear true :placeholder "搜索节点编号/名称"
                  :value q :onChange #(set-q! (.. % -target -value))}]
     [antd/space {:size 4 :wrap true}
      (for [[n lbl] [[0 "All"] [1 "1"] [2 "2"] [3 "3"] [4 "4"]]]
        ^{:key n}
        [antd/button {:size "small" :type (if (= lvl n) "primary" "default")
                      :on-click #(set-lvl! n)} lbl])]
     [:div {:style {:display "grid" :gap 4 :maxHeight 420 :overflowY "auto"}}
      [:div {:style {:padding "6px 8px" :borderRadius 6 :cursor "pointer" :fontSize 12.5
                     :background (if (nil? selected) "#e6f4ff" "transparent")
                     :color (if (nil? selected) "#0958d9" "#334155")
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
          (case (:node_type nd) "main" "主" "sub" "子" "machine" "机" "件")]
         (str (:name nd) " · " (:node_code nd))])]]))


(defn- scope-ids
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


(defn- bom-tree-rows
  [boms shortages ids]
  (let [short-map (into {} (map (fn [s] [[(:bom_code s) (:code s)] s]) (or shortages [])))
        scoped (filterv #(or (nil? ids) (contains? ids (:node_id %))) (or boms []))]
    (vec (mapcat (fn [b]
                   (let [items (or (:items b) [])
                         root-row {:key (str "b-" (:id b)) :level 0 :code (:code b)
                                   :name (or (:title b) (:code b)) :quantity (str (count items) " 行")
                                   :available_quantity "—" :shortage 0 :is_bom true}]
                     (into [root-row]
                           (map-indexed (fn [idx it]
                                          (let [srec (get short-map [(:code b) (:code it)])
                                                qty (or (:quantity it) 0)
                                                avail (if srec (or (:available_quantity srec) 0)
                                                          (or (:available_quantity it) (:available it) qty))
                                                sh (if srec (or (:shortage srec) 0) (max 0 (- qty avail)))]
                                            {:key (str "b-" (:id b) "-" idx) :level 1
                                             :code (:code it) :name (:name it)
                                             :quantity qty
                                             :available_quantity avail
                                             :shortage sh
                                             :is_bom false}))
                                        items))))
                 scoped))))


(defn- kitting-proc-tab
  [del selected ids]
  (let [[shortage-modal set-shortage-modal!] (hooks/use-state false)
        [work-tab set-work-tab!] (hooks/use-state "production")
        [only-delay? set-only-delay?] (hooks/use-state false)
        rollup (:kitting_rollup del)
        nd (when selected (first (filter #(= selected (:node_id %)) (:nodes rollup))))
        kit-pct (if nd (:kit_percent nd) (or (:kit_percent rollup) 0))
        req-ln (if nd (:required_lines nd) (or (:required_lines rollup) 0))
        cmp-ln (if nd (:complete_lines nd) (or (:complete_lines rollup) 0))
        bom-cnt (if nd (:bom_count nd) (or (:bom_count rollup) 0))
        shortages (filterv #(or (nil? ids) (contains? ids (:node_id %))) (:shortages rollup))
        all-procs (filterv #(or (nil? ids) (nil? (:node_id %)) (contains? ids (:node_id %))) (:procurements del))
        procs (if only-delay? (filterv :delayed all-procs) all-procs)
        bom-rows (bom-tree-rows (:boms del) (:shortages rollup) ids)]
    [:div {:style {:display "grid" :gap 12}}
     [:div {:style {:display "flex" :alignItems "center" :justifyContent "space-between" :flexWrap "wrap" :gap 8}}
      [antd/segmented {:size "small" :value work-tab :onChange set-work-tab!
                       :options [{:value "production" :label "生产工单（缺件与采购）"}
                                 {:value "planned" :label "计划工单（BOM 树）"}]}]
      [antd/space {:wrap true}
       [antd/tag {:color "blue"} (str "冻结BOM " bom-cnt)]
       [antd/tag {:color "green"} (str "齐套行 " cmp-ln " / " req-ln)]
       [antd/tag {:color (if (seq shortages) "red" "green") :style {:cursor "pointer"}
                  :on-click #(set-shortage-modal! true)}
        (str "缺件行 " (count shortages) (when (seq shortages) "（点击下钻）"))]
       [antd/tag {:color "purple"} (str "采购追踪 " (count all-procs))]]]
     [:div {:style {:display "flex" :alignItems "center" :gap 12}}
      [:span {:style {:fontSize 12.5 :color "#475569" :whiteSpace "nowrap"}} "当前节点齐套率"]
      [antd/progress {:percent kit-pct :size "small" :style {:maxWidth 320}}]]
     (if (= work-tab "planned")
       [:div {:style {:display "grid" :gap 8}}
        [:div {:style {:fontWeight 600 :fontSize 13}} "计划工单层级 BOM 结构（0 冻结BOM → 1 物料明细）"]
        [antd/table {:rowKey "key" :size "small" :pagination false :dataSource (clj->js bom-rows)
                     :columns (clj->js
                                [{:title "层级" :dataIndex "level" :width 70}
                                 {:title "BOM / 物料编码" :dataIndex "code" :width 170
                                  :render (fn [v r]
                                            (let [lv (aget r "level")]
                                              (r/as-element [:span {:style {:paddingLeft (* 16 lv)
                                                                            :fontWeight (if (zero? lv) 650 400)
                                                                            :fontFamily "monospace"}} v])))}
                                 {:title "名称" :dataIndex "name"}
                                 {:title "需求量" :dataIndex "quantity" :width 100}
                                 {:title "可用量" :dataIndex "available_quantity" :width 100}
                                 {:title "齐套状态" :dataIndex "shortage" :width 110
                                  :render (fn [v r]
                                            (if (aget r "is_bom")
                                              "—"
                                              (r/as-element (if (pos? (or v 0))
                                                              [antd/tag {:color "red"} (str "缺 " v)]
                                                              [antd/tag {:color "green"} "齐套"]))))}])}]]
       [:<>
        [:div {:style {:fontWeight 600 :fontSize 13 :display "flex" :justifyContent "space-between" :alignItems "center"}}
         [:span "缺件清单下钻（Shortage List）"]
         (when (seq shortages)
           [antd/button {:size "small" :type "link" :on-click #(set-shortage-modal! true)} "放大查看缺件明细 →"])]
        [w/record-table shortages
         [(w/text-column :bom_code "BOM") (w/text-column :code "物料编码")
          (w/text-column :name "物料名称") (w/text-column :quantity "需求量")
          (w/text-column :available_quantity "可用量")
          {:title "缺口" :dataIndex "shortage" :width 80
           :render #(r/as-element [antd/tag {:color "red"} (str %)])}] nil]
        [:div {:style {:fontWeight 600 :fontSize 13 :marginTop 4 :display "flex" :justifyContent "space-between" :alignItems "center"}}
         [:span "六类采购分类追踪"]
         [antd/checkbox {:checked only-delay? :onChange #(set-only-delay? (.. % -target -checked))} "仅看延期"]]
        [w/record-table procs
         [(w/text-column :code "采购编号") (w/text-column :title "标题")
          (w/text-column :supplier "供应商") (w/text-column :promised_date "承诺交期")
          {:title "到货率" :dataIndex "received_pct" :width 90 :render #(str (or % 0) "%")}
          {:title "延期" :dataIndex "delayed" :width 80
           :render #(r/as-element (if % [antd/tag {:color "red"} "已延期"] [antd/tag {:color "green"} "正常"]))}] nil]])
     (when shortage-modal
       [antd/modal {:title (str "缺件明细下钻（共 " (count shortages) " 项）")
                    :open true :width 820 :centered true :footer nil
                    :onCancel #(set-shortage-modal! false)}
        [w/record-table shortages
         [(w/text-column :bom_code "所属BOM") (w/text-column :code "物料编码")
          (w/text-column :name "物料名称") (w/text-column :quantity "需求数量")
          (w/text-column :available_quantity "当前可用")
          {:title "缺口数量" :dataIndex "shortage" :width 90
           :render #(r/as-element [antd/tag {:color "red"} (str "缺 " %)])}] nil]])]))


(defn- assembly-test-tab
  [del]
  (let [[active-test set-active-test!] (hooks/use-state nil)
        asms (or (:assemblies del) [])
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
     [:div {:style {:fontWeight 600 :fontSize 13 :marginTop 4}} "SIT / FAT / SAT 试验执行与整改（点击通过比下钻检查项）"]
     [w/record-table tests
      [(w/text-column :code "试验编号") (w/text-column :test_type "类型")
       (w/text-column :title "试验名称")
       {:title "必检通过" :key "reqp" :width 110
        :render (fn [_ r]
                  (let [row (js->clj r :keywordize-keys true)
                        txt (str (or (:test_required_passed row) 0) "/" (or (:test_criteria_required row) 0))]
                    (r/as-element [antd/button {:type "link" :size "small" :style {:padding 0}
                                                :on-click #(set-active-test! row)}
                                   (str txt " 明细")])))}
       {:title "整改待闭环" :key "rem" :width 110
        :render (fn [_ r]
                  (let [o (or (aget r "test_remediation_open") 0)
                        tot (or (aget r "test_remediation_total") 0)]
                    (r/as-element [antd/tag {:color (cond (pos? o) "red" (pos? tot) "green" :else "default")}
                                   (str o "/" tot)])))}
       {:title "状态" :dataIndex "status" :width 95 :render #(lbl-of %)}] nil]
     (when active-test
       (let [criteria (or (:criteria active-test) (:checks active-test) [])]
         [antd/modal {:title (str (:test_type active-test) " 检查项执行明细 · " (:code active-test))
                      :open true :width 760 :centered true :footer nil
                      :onCancel #(set-active-test! nil)}
          [:div {:style {:display "grid" :gap 10}}
           [antd/space {:wrap true}
            [antd/tag {:color "blue"} (:title active-test)]
            [antd/tag {:color "green"} (str "必检通过 " (or (:test_required_passed active-test) 0) "/" (or (:test_criteria_required active-test) 0))]
            [antd/tag {:color (if (pos? (or (:test_remediation_open active-test) 0)) "red" "green")}
             (str "整改未闭环 " (or (:test_remediation_open active-test) 0))]]
           (if (empty? criteria)
             [shared/empty-state "该试验单尚未录入逐条检查项，可前往「工程交付」页签维护" nil]
             [w/record-table criteria
              [(w/text-column :code "检查项编号")
               (w/text-column :title "检查内容")
               {:title "是否必检" :dataIndex "required" :width 90
                :render #(r/as-element (if % [antd/tag {:color "blue"} "必检"] [antd/tag "选检"]))}
               {:title "结论" :dataIndex "passed" :width 90
                :render #(r/as-element (cond (true? %) [antd/tag {:color "green"} "✓ 合格"]
                                             (false? %) [antd/tag {:color "red"} "✗ 不合格"]
                                             :else [antd/tag "待检"]))}] nil])]]))]))


(defn- ship-tab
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


(defn- default-overview-el
  [project gov del on-jump]
  (let [gates (or (:gate_progress gov) [])
        passed (count (filter :passed gates))
        kit-pct (get-in del [:kitting_rollup :kit_percent] 0)
        shortages (count (get-in del [:kitting_rollup :shortages] []))
        open-issues (count (remove #(= "closed" (:status %)) (:issues gov)))
        open-risks (count (remove #(= "closed" (:status %)) (:risks gov)))]
    [:div {:style {:display "grid" :gap 14 :paddingTop 8}}
     [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(150px, 1fr))" :gap 12}}
      (for [[lbl val color] [["关口放行" (str passed " / " (count gates)) "#1677ff"]
                             ["BOM 齐套率" (str kit-pct "%") (if (>= kit-pct 100) "#389e0d" "#d97706")]
                             ["当前缺件" shortages (if (pos? shortages) "#cf1322" "#389e0d")]
                             ["未闭环问题" open-issues (if (pos? open-issues) "#cf1322" "#389e0d")]
                             ["在跟踪风险" open-risks "#722ed1"]]]
        ^{:key lbl}
        [:div {:style {:padding "12px 16px" :borderRadius 8 :border "1px solid #e2e8f0" :background "#f8fafc"}}
         [:div {:style {:fontSize 12 :color "#64748b"}} lbl]
         [:div {:style {:fontSize 24 :fontWeight 700 :color color :marginTop 4}} val]])]
     [:div {:style {:fontSize 12.5 :color "#64748b" :lineHeight 1.7}}
      (str "项目：" (:name project) " · 点击上方 11 阶段圆点可直接切换对应专项看板，点击左侧 PBS 节点可按单元/单机过滤缺件与采购明细。")]
     (when on-jump
       [antd/space {:wrap true}
        [antd/button {:size "small" :on-click #(on-jump "planning")} "前往「计划与执行」→"]
        [antd/button {:size "small" :on-click #(on-jump "governance")} "前往「需求与治理」→"]
        [antd/button {:size "small" :on-click #(on-jump "delivery")} "前往「工程交付」→"]])]))


(defn pbs-layout
  "组合顶部 11 阶段可点击时间轴、左侧可折叠 PBS 产品结构树与右侧 5 个专项页签 (支持全屏放大)."
  [{:keys [project nodes gov del plan overview-el on-jump]}]
  (let [[selected set-selected!] (hooks/use-state nil)
        [active-stage set-active-stage!] (hooks/use-state nil)
        [tab set-tab!] (hooks/use-state "all")
        [collapsed? set-collapsed!] (hooks/use-state false)
        [fullscreen? set-fullscreen!] (hooks/use-state false)
        ids (scope-ids nodes selected)
        ov (or overview-el [default-overview-el project gov del on-jump])
        tab-content (fn [k]
                      (case k
                        "all" ov
                        "gates" [gates-dq-tab gov]
                        "proc" [kitting-proc-tab del selected ids]
                        "test" [assembly-test-tab del]
                        "ship" [ship-tab del]
                        ov))
        tab-titles {"all" "全景总览" "gates" "需求/DQ与关口" "proc" "齐套与采购"
                    "test" "装配与SIT/FAT" "ship" "发运/出口与交底"}]
    [:div {:style {:display "grid" :gap 14}}
     [milestone-strip project gov del active-stage
      (fn [st target-tab]
        (set-active-stage! st)
        (set-tab! target-tab))
      plan]
     [:div {:style {:display "grid"
                    :gridTemplateColumns (if collapsed? "46px 1fr" "260px 1fr")
                    :gap 16 :alignItems "start" :transition "grid-template-columns 0.15s"}}
      (if collapsed?
        [:div {:style {:border "1px solid #e4e8ee" :borderRadius 10 :padding "10px 4px" :background "#fff"
                       :display "flex" :flexDirection "column" :alignItems "center" :gap 8}}
         [antd/button {:size "small" :type "text" :title "展开 PBS 结构树" :on-click #(set-collapsed! false)} "⇉"]
         [:span {:style {:writingMode "vertical-rl" :fontSize 12 :color "#64748b" :letterSpacing 2}} "PBS结构树"]]
        [pbs-tree-panel nodes selected set-selected! #(set-collapsed! true)])
      [:div {:style {:minWidth 0 :background "#fff" :border "1px solid #e4e8ee" :borderRadius 10 :padding "8px 16px 16px"}}
       [antd/tabs
        {:activeKey tab
         :onChange set-tab!
         :tabBarExtraContent (r/as-element [antd/button {:size "small" :on-click #(set-fullscreen! true)} "⛶ 全屏放大"])
         :items
         [{:key "all" :label "全景总览" :children (r/as-element ov)}
          {:key "gates" :label "需求/DQ与关口" :children (r/as-element [gates-dq-tab gov])}
          {:key "proc" :label "齐套与采购" :children (r/as-element [kitting-proc-tab del selected ids])}
          {:key "test" :label "装配与SIT/FAT" :children (r/as-element [assembly-test-tab del])}
          {:key "ship" :label "发运/出口与交底" :children (r/as-element [ship-tab del])}]}]]]
     (when fullscreen?
       [antd/modal {:title (str (:name project) " · " (get tab-titles tab))
                    :open true :width "94vw" :centered true :footer nil
                    :onCancel #(set-fullscreen! false)}
        [:div {:style {:maxHeight "78vh" :overflowY "auto" :padding "4px 2px"}}
         (tab-content tab)]])]))


(defn pbs-workspace
  "项目详情一级页签「PBS全景看板」独立入口 (PPT P19)."
  [project revision on-jump]
  (let [pid (:project_id project)
        nodes-r (shared/use-resource (str "/projects/" pid "/nodes") {} [revision])
        gov-r (shared/use-resource (str "/projects/" pid "/governance") {} [revision])
        del-r (shared/use-resource (str "/projects/" pid "/delivery") {} [revision])
        plan-r (shared/use-resource (str "/projects/" pid "/planning") {} [revision])]
    (cond
      (or (:error nodes-r) (:error gov-r) (:error del-r))
      [shared/error-panel (or (:error nodes-r) (:error gov-r) (:error del-r))
       #(do ((:refresh! nodes-r)) ((:refresh! gov-r)) ((:refresh! del-r)))]
      (and (or (:loading? nodes-r) (:loading? gov-r) (:loading? del-r)) (nil? (:data gov-r)))
      [antd/spin]
      :else
      [pbs-layout {:project project
                   :nodes (get-in nodes-r [:data :rows] [])
                   :gov (:data gov-r)
                   :del (:data del-r)
                   :plan (:data plan-r)
                   :on-jump on-jump}])))
