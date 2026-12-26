(ns com.ruoyi.frontend.pages.pms.portfolio
  "项目组合看板与跨项目问题/风险总表 (G02 + PPT P59-60)."
  (:require
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.components.time-format :as time-format]
    [com.ruoyi.frontend.pages.ai.ai-chart :as ai-chart]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [com.ruoyi.frontend.pages.pms.single-overview :as single-ov]
    [com.ruoyi.frontend.pages.pms.todo :as todo]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def node-labels {"main" "主项目" "sub" "子项目" "machine" "单机"})


(defn- metric
  [label value color]
  [:div {:style {:padding "14px 18px" :borderRadius 10 :border "1px solid #e4e8ee" :minWidth 140 :background "#fff"}}
   [:div {:style {:fontSize 12 :color "#718096"}} label]
   [:div {:style {:fontSize 28 :fontWeight 650 :color (or color "#1f2937")}} value]])


(defn- node-table
  [nodes]
  [antd/table {:rowKey "node_id" :size "small" :pagination false :dataSource (clj->js nodes)
               :columns (clj->js [{:title "层级" :dataIndex "node_type" :width 90 :render (fn [v] (get node-labels v v))}
                                  {:title "节点编号" :dataIndex "node_code" :width 200} {:title "名称" :dataIndex "name"}
                                  {:title "任务数" :dataIndex "task_count" :width 90} {:title "已完成" :dataIndex "done_count" :width 90}
                                  {:title "进度" :dataIndex "percent" :width 240 :render (fn [v] (r/as-element [antd/progress {:percent (or v 0) :size "small" :style {:width 200}}]))}])}])


(defn- finance-cell
  [fin]
  (if (nil? fin) (r/as-element [:span {:style {:color "#98a2b3"}} "无财务权限"])
      (r/as-element [:div {:style {:fontSize 12 :lineHeight 1.7}}
                     [:div (str "预算 " (or (:budget fin) "—") " / 核算 " (or (:actual fin) "—"))]
                     [:div (str "收入 " (or (:revenue fin) "—") " / 毛利 " (or (:margin fin) "—") (when (:currency fin) (str " " (:currency fin))))]
                     (when (:budget_variance fin) [:div {:style {:color (if (str/starts-with? (:budget_variance fin) "-") "#389e0d" "#cf1322")}} (str "核算-预算 " (:budget_variance fin))])])))


(defn- columns
  []
  [{:title "项目" :dataIndex "name" :width 240
    :render (fn [v row]
              (r/as-element [:div [antd/button {:type "link" :style {:padding 0 :fontWeight 600} :on-click #(todo/open-project! (aget row "project_id"))} v]
                             [:div {:style {:fontSize 11 :color "#8793a3"}} (aget row "project_no")]]))}
   {:title "状态" :dataIndex "status" :width 100 :render #(r/as-element [shared/status-tag %])}
   {:title "类别" :dataIndex "project_type" :width 100 :render #(shared/project-type-label %)}
   {:title "进度" :dataIndex "overall_percent" :width 180 :render (fn [v] (r/as-element [antd/progress {:percent (or v 0) :size "small" :style {:width 140}}]))}
   {:title "SPI / CPI" :key "evm" :width 150
    :render (fn [_ row]
              (let [spi (aget row "spi") cpi (aget row "cpi")]
                (r/as-element (if (and (nil? spi) (nil? cpi))
                                [:span {:style {:color "#98a2b3" :fontSize 12}} "无快照"]
                                [antd/space
                                 [antd/tag {:color (cond (nil? spi) "default" (< spi 0.9) "red" (> spi 1.1) "blue" :else "green")} (str "SPI " (if (nil? spi) "—" spi))]
                                 [antd/tag {:color (cond (nil? cpi) "default" (< cpi 0.9) "red" :else "green")} (str "CPI " (if (nil? cpi) "—" cpi))]]))))}
   {:title "阶段" :dataIndex "stages" :width 260
    :render (fn [v] (r/as-element (into [antd/space {:wrap true}] (map (fn [s] [antd/tag {:color (cond (>= (:percent s) 100) "green" (pos? (:percent s)) "blue" :else "default")} (str (:name s) " " (:percent s) "%")]) (js->clj v :keywordize-keys true)))))}
   {:title "齐套" :dataIndex "kit_percent" :width 110 :render (fn [v row] (r/as-element [:span (str v "% " (when (pos? (aget row "shortage_count")) (str "缺 " (aget row "shortage_count"))))]))}
   {:title "问题/风险" :key "issues" :width 140
    :render (fn [_ row]
              (r/as-element [antd/space {:size 4}
                             [antd/tag {:color (if (pos? (aget row "blocker_issues")) "red" "default")} (str "阻断 " (aget row "blocker_issues"))]
                             [antd/tag (str "问题 " (aget row "open_issues"))]]))}
   {:title "Gate" :key "gates" :width 80 :render (fn [_ row] (str (aget row "gates_passed") "/" (aget row "gates_total")))}
   {:title "计划完成" :dataIndex "end_date" :width 130
    :render (fn [v row] (let [d (aget row "days_to_end")] (r/as-element [:div v (when (and (some? d) (neg? d) (not (#{"closed" "cancelled"} (aget row "status")))) [antd/tag {:color "red" :style {:marginLeft 6}} "逾期"])])))}
   {:title "客户认可交期" :dataIndex "customer_delivery_date" :width 140
    :render (fn [v row]
              (let [end (aget row "end_date")
                    slip? (and v end (pos? (compare end v)))]
                (r/as-element (if (seq v)
                                [:div v (when slip? [antd/tag {:color "red" :style {:marginLeft 4 :fontSize 10.5}} "超交期"])]
                                "—"))))}
   {:title "四算" :dataIndex "finance" :width 220 :render (fn [v] (finance-cell (js->clj v :keywordize-keys true)))}])


(defn- micro-cell
  [label val color]
  [:div {:style {:padding "6px 8px" :borderRadius 6 :background "#f8fafc" :border "1px solid #f1f5f9" :textAlign "center"}}
   [:div {:style {:fontSize 11 :color "#64748b"}} label]
   [:div {:style {:fontSize 16 :fontWeight 700 :color (or color "#0f172a") :fontVariantNumeric "tabular-nums"}} (or val 0)]])


(defn- project-micro-card
  [p on-open-single]
  [:div {:style {:padding "12px 14px" :borderRadius 10 :border "1px solid #e2e8f0" :background "#fff" :display "grid" :gap 8}}
   [:div {:style {:display "flex" :justifyContent "space-between" :alignItems "center" :gap 6}}
    [:div {:style {:minWidth 0}}
     [antd/button {:type "link" :size "small" :style {:padding 0 :fontWeight 650 :height "auto"}
                   :on-click #(todo/open-project! (:project_id p))} (:name p)]
     [:div {:style {:fontSize 11 :color "#94a3b8" :fontFamily "monospace"}} (:project_no p)]]
    [shared/status-tag (:status p)]]
   [:div {:style {:display "flex" :alignItems "center" :gap 8}}
    [antd/progress {:percent (or (:overall_percent p) 0) :size "small" :style {:flex 1 :marginBottom 0}}]
    [antd/button {:type "link" :size "small" :style {:padding 0 :fontSize 11.5}
                  :on-click #(on-open-single (:project_id p))} "总览→"]]
   [:div {:style {:display "grid" :gridTemplateColumns "repeat(3, 1fr)" :gap 6}}
    [micro-cell "待处理" (:tasks_pending p) "#2563eb"]
    [micro-cell "逾期" (:tasks_overdue p) (when (pos? (:tasks_overdue p 0)) "#cf1322")]
    [micro-cell "已完成" (:tasks_done p) "#16a34a"]]
   [:div {:style {:display "grid" :gridTemplateColumns "repeat(3, 1fr)" :gap 6}}
    [micro-cell "高风险" (:risks_high p) (when (pos? (:risks_high p 0)) "#dc2626")]
    [micro-cell "中风险" (:risks_medium p) (when (pos? (:risks_medium p 0)) "#d97706")]
    [micro-cell "低风险" (:risks_low p) "#64748b"]]])


(defn- program-tree-name-cell
  [row expanded? toggle!]
  (let [depth (or (:tree_depth row) 0)
        is-prog? (boolean (:is_program row))
        has-kids? (boolean (:has_children row))
        is-last? (boolean (:is_last row))
        line-color "#cbd5e1"]
    [:div {:style {:display "flex" :alignItems "center" :minHeight 40 :whiteSpace "nowrap"}}
     (when (pos? depth)
       [:<>
        [:span {:style (merge {:position "absolute" :left 41 :top 0
                               :borderLeft (str "1px solid " line-color) :pointerEvents "none" :zIndex 0}
                              (if is-last? {:height "50%"} {:bottom -1}))}]
        [:span {:style {:position "absolute" :left 41 :top "50%" :width 16
                        :borderTop (str "1px solid " line-color) :pointerEvents "none" :zIndex 0}}]])
     (when (and is-prog? has-kids? expanded?)
       [:span {:style {:position "absolute" :left 41 :top "50%" :bottom -1
                       :borderLeft (str "1px solid " line-color) :pointerEvents "none" :zIndex 0}}])
     [:span {:style {:width 20 :fontSize 11 :color "#8c8c8c" :textAlign "center"
                     :fontVariantNumeric "tabular-nums" :flexShrink 0 :marginRight 4
                     :position "relative" :zIndex 1}}
      depth]
     (when (pos? depth)
       [:span {:style {:display "inline-block" :width 20 :flexShrink 0}}])
     [:span {:style {:display "inline-flex" :alignItems "center" :justifyContent "center"
                     :width 20 :flexShrink 0 :position "relative" :zIndex 1}}
      (if (and is-prog? has-kids?)
        [:button {:type "button"
                  :aria-label (if expanded? "折叠" "展开")
                  :on-click (fn [e] (.stopPropagation e) (toggle! (:project_id row)))
                  :style {:width 14 :height 14 :lineHeight "11px" :fontSize 11 :padding 0
                          :border "1px solid #91caff" :borderRadius 2 :background "#e6f4ff"
                          :color "#1677ff" :cursor "pointer" :textAlign "center" :fontWeight 600}}
         (if expanded? "−" "+")]
        [:span {:style {:width 8 :height 8 :borderRadius "50%" :background "#1677ff" :display "inline-block"}}])]
     [antd/tag {:color (if is-prog? "purple" "blue")
                :style {:marginLeft 6 :marginRight 6 :fontSize 10.5 :lineHeight "16px" :padding "0 5px" :flexShrink 0}}
      (if is-prog? "项目群" "订单")]
     [antd/button {:type "link" :size "small"
                   :style {:padding 0 :fontWeight (if is-prog? 650 500)
                           :color (if is-prog? "#1f2328" "#0958d9")
                           :overflow "hidden" :textOverflow "ellipsis"}
                   :on-click #(if is-prog?
                                (todo/open-project! (:project_id row))
                                (todo/open-project! (:project_id row) "planning"))}
      (:name row)]
     (when (and is-prog? (pos? (or (:child_count row) 0)))
       [:span {:style {:marginLeft 6 :fontSize 11 :color "#94a3b8" :flexShrink 0}}
        (str "(" (:child_count row) " 个订单)")])]))


(defn- flatten-program-tree
  [programs expanded-set]
  (vec
    (mapcat (fn [p]
              (let [kids (vec (or (:children p) []))
                    pid (:project_id p)
                    open? (contains? expanded-set pid)
                    prog-row (-> p (dissoc :children)
                                 (assoc :tree_key (str "prog::" pid)
                                        :tree_depth 0
                                        :is_program true
                                        :has_children (boolean (seq kids))
                                        :is_last true))
                    cnt (count kids)
                    kid-rows (when open?
                               (map-indexed (fn [idx k]
                                              (-> k (dissoc :children)
                                                  (assoc :tree_key (str "ord::" pid "::" (:project_id k))
                                                         :tree_depth 1
                                                         :is_program false
                                                         :has_children false
                                                         :is_last (= idx (dec cnt)))))
                                            kids))]
                (cons prog-row kid-rows)))
            programs)))


(defn- program-rollup-section
  "大项目群（Program）-> 订单项目统一树状汇总视图 (与 WBS 树连线语言一致)."
  [programs]
  (let [[expanded set-expanded!] (hooks/use-state nil)
        all-ids (set (map :project_id programs))
        active-expanded (if (nil? expanded) all-ids expanded)
        toggle! (fn [pid]
                  (set-expanded! (let [cur (if (nil? expanded) all-ids expanded)]
                                   (if (contains? cur pid) (disj cur pid) (conj cur pid)))))
        rows (when (seq programs) (flatten-program-tree programs active-expanded))]
    (when (seq programs)
      [shared/panel "大项目群层级汇总（Program → 订单项目）" "统一树状展示项目群与订单进度、齐套率及风险，点击订单直达计划" nil
       [antd/table {:rowKey "tree_key" :size "small" :pagination false :scroll {:x 1280}
                    :dataSource (clj->js rows)
                    :columns (clj->js
                               [{:title "项目群 / 订单项目" :key "name" :width 330
                                 :onCell (fn [_ _] #js {:style #js {:padding "0 8px" :position "relative"}})
                                 :render (fn [_ js-row]
                                           (let [row (js->clj js-row :keywordize-keys true)]
                                             (r/as-element [program-tree-name-cell row (contains? active-expanded (:project_id row)) toggle!])))}
                                {:title "编号" :dataIndex "project_no" :width 155
                                 :render (fn [v] (r/as-element [:span {:style {:fontFamily "monospace" :fontSize 12 :color "#475569"}} v]))}
                                {:title "状态" :dataIndex "status" :width 95
                                 :render (fn [v js-row]
                                           (if (aget js-row "is_program")
                                             (r/as-element [antd/tag {:color "purple" :style {:marginRight 0}} "汇总中"])
                                             (r/as-element [shared/status-tag v])))}
                                {:title "汇总进度" :dataIndex "overall_percent" :width 175
                                 :render (fn [v] (r/as-element [antd/progress {:percent (or v 0) :size "small" :style {:width 135}}]))}
                                {:title "齐套率" :dataIndex "kit_percent" :width 90 :render #(str (or % 0) "%")}
                                {:title "缺件" :dataIndex "shortage_count" :width 75
                                 :render (fn [v] (r/as-element [:span {:style {:color (if (pos? (or v 0)) "#cf1322" "#475569") :fontWeight (if (pos? (or v 0)) 600 400)}} (or v 0)]))}
                                {:title "阻断 / 问题" :key "issues" :width 140
                                 :render (fn [_ js-row]
                                           (if (aget js-row "is_program")
                                             (r/as-element [antd/space {:size 4}
                                                            [antd/tag {:color (if (pos? (aget js-row "blocker_issues")) "red" "default") :style {:marginRight 0}} (str "阻断 " (aget js-row "blocker_issues"))]
                                                            [antd/tag {:style {:marginRight 0}} (str "开放 " (aget js-row "open_issues"))]])
                                             (r/as-element [:span {:style {:fontSize 12 :color "#64748b"}}
                                                            (if (pos? (or (aget js-row "blocker_issues") 0))
                                                              (str "阻断 " (aget js-row "blocker_issues"))
                                                              "正常")])))}
                                {:title "风险 (高/中/低)" :key "risks" :width 135
                                 :render (fn [_ js-row]
                                           (if (aget js-row "is_program")
                                             (r/as-element [antd/space {:size 3}
                                                            [antd/tag {:color (if (pos? (aget js-row "risks_high")) "red" "default") :style {:marginRight 0 :fontSize 11 :padding "0 5px"}} (str "高" (aget js-row "risks_high"))]
                                                            [antd/tag {:color "orange" :style {:marginRight 0 :fontSize 11 :padding "0 5px"}} (str "中" (aget js-row "risks_medium"))]
                                                            [antd/tag {:style {:marginRight 0 :fontSize 11 :padding "0 5px"}} (str "低" (aget js-row "risks_low"))]])
                                             (r/as-element [:span {:style {:fontSize 12 :color "#94a3b8"}} "—"])))}
                                {:title "项目经理" :dataIndex "manager_name" :width 100
                                 :render (fn [v] (or (not-empty v) "—"))}])}]])))


(defn- portfolio-overview-tab
  [data on-open-single]
  (let [all-projects (vec (or (:projects data) []))
        [picked set-picked!] (hooks/use-state [])
        projects (if (seq picked)
                   (filterv #(contains? (set picked) (:project_id %)) all-projects)
                   all-projects)
        by-status (frequencies (map :status projects))
        status-lbl {"draft" "草稿" "initiated" "立项" "planning" "计划" "execution" "执行" "paused" "暂停" "closing" "收尾" "closed" "关闭" "cancelled" "取消"}
        donut {:type "donut" :title "项目生命周期分布" :subtitle (str "共 " (count projects) " 个项目")
               :data (mapv (fn [[k n]] {:label (get status-lbl k k) :value n}) by-status)}
        hbar {:type "hbar" :title "项目整体进度对比 (%)" :unit "%"
              :data (mapv (fn [p] {:label (:project_no p) :value (or (:overall_percent p) 0)}) (take 8 projects))}
        summary {:total (count projects)
                 :active (count (filter #(contains? #{"initiated" "planning" "execution" "paused" "closing"} (:status %)) projects))
                 :overdue (count (filter #(and (some? (:days_to_end %)) (neg? (:days_to_end %)) (not (contains? #{"closed" "cancelled"} (:status %)))) projects))
                 :blocker_issues (reduce + 0 (map #(or (:blocker_issues %) 0) projects))
                 :escalations (reduce + 0 (map #(or (:escalations %) 0) projects))
                 :average_percent (if (seq projects) (int (Math/round (/ (reduce + 0 (map #(or (:overall_percent %) 0) projects)) (count projects)))) 0)}]
    [:div {:style {:display "grid" :gap 16}}
     [:div {:style {:display "flex" :alignItems "center" :gap 10 :flexWrap "wrap"}}
      [:span {:style {:fontSize 12.5 :color "#475569" :fontWeight 600}} "对比筛选："]
      [antd/select {:mode "multiple" :allowClear true :value picked :onChange #(set-picked! (vec (js->clj %)))
                    :placeholder "按项目多选对比（留空显示全部项目）"
                    :style {:minWidth 360 :maxWidth 720 :flex 1}
                    :options (mapv #(hash-map :value (:project_id %) :label (str (:project_no %) " · " (:name %))) all-projects)}]]
     [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(145px, 1fr))" :gap 12}}
      [metric "项目总数" (:total summary) nil] [metric "进行中" (:active summary) "#1d4ed8"]
      [metric "已逾期" (:overdue summary) (when (pos? (:overdue summary 0)) "#cf1322")]
      [metric "阻断问题" (:blocker_issues summary) (when (pos? (:blocker_issues summary 0)) "#cf1322")]
      [metric "待确认升级" (:escalations summary) "#722ed1"] [metric "平均进度" (str (:average_percent summary) "%") nil]]
     [program-rollup-section (:programs data)]
     (when (seq projects)
       [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(360px, 1fr))" :gap 14}}
        [ai-chart/render-chart-block (js/JSON.stringify (clj->js donut))]
        [ai-chart/render-chart-block (js/JSON.stringify (clj->js hbar))]])
     (when (seq projects)
       [shared/panel "项目进度与任务风险微矩阵" "单卡聚合待处理/逾期/已完成任务及高/中/低风险分布" nil
        [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(290px, 1fr))" :gap 12}}
         (for [p (take 6 projects)]
           ^{:key (:project_id p)}
           [project-micro-card p on-open-single])]])
     [shared/panel "多项目渗透跟踪" (str "数据时点 " (time-format/fmt-time (:generated_at data)) " · 展开行查看结构节点进度") nil
      [antd/table {:rowKey "project_id" :size "small" :pagination false :scroll {:x 1860}
                   :dataSource (clj->js projects) :columns (clj->js (columns))
                   :expandable {:expandedRowRender (fn [row] (r/as-element [node-table (js->clj (aget row "nodes") :keywordize-keys true)]))
                                :rowExpandable (fn [row] (pos? (count (aget row "nodes"))))}}]]]))


(defn- issues-board-tab
  [revision]
  (let [res (shared/use-resource "/issues-board" {} [revision])
        [sev set-sev!] (hooks/use-state "all")
        [q set-q!] (hooks/use-state "")]
    (cond
      (:error res) [shared/error-panel (:error res) (:refresh! res)]
      (and (:loading? res) (nil? (:data res))) [antd/spin]
      :else
      (let [data (:data res)
            s (:summary data)
            ql (str/lower-case (str/trim (or q "")))
            rows (filterv (fn [r]
                            (and (or (= sev "all") (= sev (:severity r)))
                                 (or (empty? ql) (str/includes? (str/lower-case (str (:code r) " " (:title r) " " (:project_no r) " " (:project_name r))) ql))))
                          (:rows data))]
        [:div {:style {:display "grid" :gap 14}}
         [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(140px, 1fr))" :gap 12}}
          [metric "问题总数" (:total s 0) nil]
          [metric "未关闭" (:open s 0) "#d97706"]
          [metric "阻断级" (:blocker s 0) (when (pos? (:blocker s 0)) "#cf1322")]
          [metric "已逾期" (:overdue s 0) (when (pos? (:overdue s 0)) "#cf1322")]
          [metric "已关闭" (:closed s 0) "#389e0d"]]
         [shared/panel "跨项目问题管理总表" "集中检索与追踪所有授权项目的问题状态、严重度与责任人" nil
          [:div {:style {:display "flex" :gap 8 :marginBottom 12 :flexWrap "wrap"}}
           [antd/input {:size "small" :allowClear true :placeholder "搜索编号 / 标题 / 项目"
                        :value q :onChange #(set-q! (.. % -target -value)) :style {:width 240 :height 32}}]
           [antd/select {:value sev :style {:width 140 :height 32} :onChange set-sev!
                         :options [{:value "all" :label "全部严重度"} {:value "blocker" :label "阻断 (Blocker)"}
                                   {:value "major" :label "严重 (Major)"} {:value "minor" :label "一般 (Minor)"}]}]]
          [antd/table {:rowKey "id" :size "small" :dataSource (clj->js rows) :pagination {:pageSize 15}
                       :columns (clj->js
                                  [{:title "编号" :dataIndex "code" :width 115}
                                   {:title "问题标题" :dataIndex "title"}
                                   {:title "所属项目" :dataIndex "project_name" :width 210
                                    :render (fn [v r] (r/as-element [antd/button {:type "link" :size "small" :style {:padding 0}
                                                                                  :on-click #(todo/open-project! (aget r "project_id") "governance")} v]))}
                                   {:title "严重度" :dataIndex "severity" :width 100
                                    :render #(r/as-element [antd/tag {:color (case % "blocker" "red" "major" "orange" "default")} %])}
                                   {:title "负责人" :dataIndex "owner_name" :width 110}
                                   {:title "到期日" :dataIndex "due_date" :width 115 :render shared/display-value}
                                   {:title "状态" :dataIndex "status" :width 95
                                    :render #(r/as-element [antd/tag {:color (if (= "closed" %) "green" "blue")} %])}])}]]]))))


(defn- risks-board-tab
  [revision]
  (let [res (shared/use-resource "/risks-board" {} [revision])]
    (cond
      (:error res) [shared/error-panel (:error res) (:refresh! res)]
      (and (:loading? res) (nil? (:data res))) [antd/spin]
      :else
      (let [data (:data res) s (:summary data)]
        [:div {:style {:display "grid" :gap 14}}
         [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(140px, 1fr))" :gap 12}}
          [metric "风险总数" (:total s 0) nil]
          [metric "高分风险(>=15)" (:high s 0) (when (pos? (:high s 0)) "#cf1322")]
          [metric "已升级" (:escalated s 0) "#722ed1"]
          [metric "跟踪中" (:open s 0) "#d97706"]
          [metric "已关闭" (:closed s 0) "#389e0d"]]
         [shared/panel "跨项目风险总览" "按风险评分降序排列，高分与升级风险一目了然" nil
          [antd/table {:rowKey "id" :size "small" :dataSource (clj->js (:rows data)) :pagination {:pageSize 15}
                       :columns (clj->js
                                  [{:title "编号" :dataIndex "code" :width 115}
                                   {:title "风险标题" :dataIndex "title"}
                                   {:title "所属项目" :dataIndex "project_name" :width 210
                                    :render (fn [v r] (r/as-element [antd/button {:type "link" :size "small" :style {:padding 0}
                                                                                  :on-click #(todo/open-project! (aget r "project_id") "governance")} v]))}
                                   {:title "类别" :dataIndex "category" :width 100}
                                   {:title "评分" :dataIndex "score" :width 80
                                    :render #(r/as-element [antd/tag {:color (cond (>= % 15) "red" (>= % 9) "orange" :else "blue")} (str %)])}
                                   {:title "负责人" :dataIndex "owner_name" :width 110}
                                   {:title "状态" :dataIndex "status" :width 95}])}]]]))))


(defn- single-overview-tab
  [projects rev selected-pid set-selected-pid!]
  (let [default-pid (or selected-pid
                        (:project_id (first (filter #(= "HC-2026-EP08" (:project_no %)) projects)))
                        (:project_id (first projects)))]
    [:div {:style {:display "grid" :gap 14}}
     [:div {:style {:display "flex" :alignItems "center" :gap 10 :flexWrap "wrap"}}
      [:span {:style {:fontSize 13 :fontWeight 600 :color "#334155"}} "选择项目："]
      [antd/select {:value default-pid :onChange set-selected-pid! :style {:minWidth 340}
                    :options (mapv #(hash-map :value (:project_id %) :label (str (:project_no %) " · " (:name %))) projects)}]]
     [single-ov/single-project-overview default-pid rev]]))


(defn portfolio-page
  []
  (let [[rev set-rev!] (hooks/use-state 0)
        [tab set-tab!] (hooks/use-state "overview")
        [selected-pid set-selected-pid!] (hooks/use-state nil)
        resource (shared/use-resource "/portfolio" {} [rev])]
    [:div {:style {:padding 24}}
     [shared/page-heading "PROJECT MANAGEMENT" "项目组合与风险问题中心"
      "多项目进度/四算/交期总览、单项目执行效能三图，联动跨项目问题管理总表与风险监控"
      [antd/button {:on-click #(set-rev! inc)} "刷新"]]
     (cond
       (:error resource) [shared/error-panel (:error resource) (:refresh! resource)]
       (and (:loading? resource) (nil? (:data resource))) [antd/spin]
       :else
       (let [projects (vec (get-in resource [:data :projects] []))]
         [antd/tabs
          {:activeKey tab :onChange set-tab!
           :items [{:key "overview" :label "多项目总览"
                    :children (r/as-element [portfolio-overview-tab (:data resource)
                                             (fn [pid] (set-selected-pid! pid) (set-tab! "single"))])}
                   {:key "single" :label "单项目总览"
                    :children (r/as-element [single-overview-tab projects rev selected-pid set-selected-pid!])}
                   {:key "issues" :label "跨项目问题管理" :children (r/as-element [issues-board-tab rev])}
                   {:key "risks" :label "跨项目风险总览" :children (r/as-element [risks-board-tab rev])}]}]))]))
