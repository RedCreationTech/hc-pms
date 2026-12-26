(ns com.ruoyi.frontend.pages.pms.plan-tree
  "参照企业级多级项目计划树状表格 (0 项目计划 -> 一级..五级计划 -> 任务/里程碑) 的 WBS 视图."
  (:require
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.pms.plan-forms :as forms]
    [com.ruoyi.frontend.pages.pms.plan-gantt :as plan-gantt]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [com.ruoyi.frontend.pages.pms.widgets :as w]
    [re-frame.core :as rf]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def ^:private level-labels
  {0 "项目计划" 1 "一级计划" 2 "二级计划" 3 "三级计划" 4 "四级计划" 5 "五级计划"})


(defn- task-type-label
  [row]
  (cond
    (and (= 1 (or (:subplan_flag row) 0)) (zero? (or (:tree_depth row) 0))) "独立子计划"
    (:is_root row) "项目计划"
    (= "summary" (:task_type row)) (get level-labels (:tree_depth row) (str (:tree_depth row) "级计划"))
    (= "milestone" (:task_type row)) "里程碑"
    :else "任务"))


(defn- remove-dialog
  [path title]
  {:title title :path path :method :delete :fields []
   :description "确认删除这条计划记录? 此操作将记录在项目审计轨迹中."})


(defn- code-sort-key
  [row]
  [(or (:wbs_code row) "") (or (:name row) "")])


(defn- root-row
  [project model]
  (let [sched (:schedule model)
        rollup (:progress_rollup model)
        pct (or (:overall_percent rollup) 0)]
    {:tree_key "__root__"
     :is_root true
     :virtual? true
     :task_type "summary"
     :wbs_code (:project_no project)
     :name (str (:name project) " -- 整体里程碑计划")
     :owner_name (:manager_name project)
     :planned_start (or (:start_date sched) (:start_date project))
     :planned_end (or (:end_date sched) (:end_date project))
     :rollup_percent pct
     :rollup_status (or (:status project) "draft")
     :status (or (:status project) "draft")
     :tree_depth 0
     :has_children false
     :ancestors_last []
     :is_last true}))


(defn- attach-layout
  "递归赋予树节点 depth / ancestors_last / is_last / has_children / tree_key 与 children."
  [node children-map depth ancestors-last is-last]
  (let [raw-children (get children-map (:tree_key node) [])
        cnt (count raw-children)
        next-ancestors (if (zero? depth) [] (conj ancestors-last is-last))]
    (assoc node
           :tree_depth depth
           :ancestors_last next-ancestors
           :is_last is-last
           :has_children (pos? cnt)
           :children (vec (map-indexed
                            (fn [idx child]
                              (attach-layout child children-map (inc depth) next-ancestors (= idx (dec cnt))))
                            raw-children)))))


(defn- build-default-tree
  "严格依据 parent_id 构造真实 WBS 树, 根为项目级虚拟节点 (0 级)."
  [project model]
  (let [tasks (vec (or (:tasks model) []))
        by-id (into {} (map (juxt :task_id identity) tasks))
        items (mapv #(assoc % :tree_key (:task_id %)) tasks)
        grouped (group-by (fn [t]
                            (let [pid (:parent_id t)]
                              (if (and pid (contains? by-id pid)) pid "__root__")))
                          items)
        sorted-map (into {} (map (fn [[k vs]] [k (vec (sort-by code-sort-key vs))]) grouped))]
    (attach-layout (root-row project model) sorted-map 0 [] true)))


(defn- roll-group-metrics
  "为阶段×结构视图中的分组汇总节点聚合起止时间与进度."
  [node]
  (if-not (seq (:children node))
    node
    (let [kids (mapv roll-group-metrics (:children node))
          starts (keep :planned_start kids)
          ends (keep :planned_end kids)
          leaf-pcts (map (fn [c]
                           (let [d (max 1 (or (:duration_days c) 1))]
                             [d (or (:rollup_percent c) (:percent_complete c) 0)]))
                         kids)
          wsum (reduce + 0 (map first leaf-pcts))
          pct (if (pos? wsum) (int (Math/round (/ (reduce + 0 (map #(* (first %) (second %)) leaf-pcts)) wsum))) 0)
          statuses (map #(or (:rollup_status %) (:status %) "todo") kids)
          st (cond
               (every? #(= "done" %) statuses) "done"
               (some #(= "blocked" %) statuses) "blocked"
               (or (some #(#{"in_progress" "done"} %) statuses) (pos? pct)) "in_progress"
               :else "todo")]
      (if (:virtual? node)
        (assoc node
               :children kids
               :planned_start (or (:planned_start node) (when (seq starts) (first (sort starts))))
               :planned_end (or (:planned_end node) (when (seq ends) (last (sort ends))))
               :rollup_percent (if (:is_root node) (:rollup_percent node) pct)
               :rollup_status (if (:is_root node) (:rollup_status node) st))
        (assoc node :children kids)))))


(defn- build-stage-structure-tree
  "阶段×结构视图: 一级为阶段 (S1..S8), 下层按 主计划任务 + 子项目(sub) -> 单机(machine) -> 阶段任务 展示."
  [project model]
  (let [tasks (vec (or (:tasks model) []))
        nodes (vec (or (:nodes model) []))
        stages (vec (or (:stages model) []))
        node-by-id (into {} (map (juxt :node_id identity) nodes))
        task-by-id (into {} (map (juxt :task_id identity) tasks))
        leaves (filterv #(not= "summary" (:task_type %)) tasks)
        stage-summaries (->> tasks
                             (filter #(and (= "summary" (:task_type %)) (some? (:stage_code %)) (nil? (:node_id %))))
                             (into {} (map (juxt :stage_code identity))))
        node-summaries (->> tasks
                            (filter #(and (= "summary" (:task_type %)) (some? (:node_id %))))
                            (into {} (map (juxt :node_id identity))))
        inherit-stage (fn [t]
                        (loop [cur t depth 0]
                          (cond (nil? cur) nil
                                (some? (:stage_code cur)) (:stage_code cur)
                                (> depth 30) nil
                                :else (recur (get task-by-id (:parent_id cur)) (inc depth)))))
        inherit-node (fn [t]
                       (loop [cur t depth 0]
                         (cond (nil? cur) nil
                               (some? (:node_id cur)) (:node_id cur)
                               (> depth 30) nil
                               :else (recur (get task-by-id (:parent_id cur)) (inc depth)))))
        stage-codes (let [known (mapv :code stages)
                          extra (distinct (keep inherit-stage leaves))]
                      (vec (distinct (concat known extra))))
        stage-name (into {} (map (juxt :code :name) stages))
        make-children-for-stage
        (fn [scode]
          (let [stg-leaves (filterv #(= scode (inherit-stage %)) leaves)
                main-leaves (->> stg-leaves
                                 (filter #(nil? (inherit-node %)))
                                 (sort-by code-sort-key)
                                 (mapv #(assoc % :tree_key (str scode "::" (:task_id %)))))
                leaves-by-node (group-by inherit-node (filter #(some? (inherit-node %)) stg-leaves))
                relevant-nodes (let [direct (set (keys leaves-by-node))
                                     with-anc (reduce (fn [acc nid]
                                                        (loop [cur (get node-by-id nid) s acc d 0]
                                                          (if (or (nil? cur) (= "main" (:node_type cur)) (> d 15))
                                                            s
                                                            (recur (get node-by-id (:parent_id cur)) (conj s (:node_id cur)) (inc d)))))
                                                      direct direct)]
                                 (filterv #(contains? with-anc (:node_id %)) nodes))
                node-parent-key (fn [n]
                                  (let [pid (:parent_id n)
                                        pn (get node-by-id pid)]
                                    (if (and pn (not= "main" (:node_type pn)))
                                      (str scode "::node::" pid)
                                      (str scode "::root"))))
                sub-items (for [n (sort-by :node_code relevant-nodes)]
                            (let [summary (get node-summaries (:node_id n))]
                              {:tree_key (str scode "::node::" (:node_id n))
                               :parent_group (node-parent-key n)
                               :virtual? true
                               :node_group? true
                               :task_type "summary"
                               :wbs_code (or (:node_code summary) (:node_code n))
                               :name (:name n)
                               :node_id (:node_id n)
                               :stage_code scode
                               :owner_name (:owner_name summary)
                               :status "todo"
                               :rollup_status "todo"
                               :rollup_percent 0}))
                node-leaf-items (for [[nid ls] leaves-by-node
                                      t (sort-by code-sort-key ls)]
                                  (assoc t :tree_key (str scode "::" (:task_id t))
                                         :parent_group (str scode "::node::" nid)))
                by-parent (group-by :parent_group (concat sub-items node-leaf-items))
                build-sub (fn rec [parent-k]
                            (vec (for [c (get by-parent parent-k [])]
                                   (assoc c :children (rec (:tree_key c))))))]
            (vec (concat (mapv #(assoc % :children []) main-leaves)
                         (build-sub (str scode "::root"))))))
        stage-nodes (vec (for [scode stage-codes
                               :let [stg-summary (get stage-summaries scode)
                                     kids (make-children-for-stage scode)]
                               :when (or stg-summary (seq kids))]
                           (if stg-summary
                             (assoc stg-summary :tree_key (str "stg::" scode) :children kids)
                             {:tree_key (str "stg::" scode)
                              :virtual? true
                              :task_type "summary"
                              :wbs_code scode
                              :name (or (stage-name scode) scode)
                              :stage_code scode
                              :status "todo"
                              :rollup_status "todo"
                              :rollup_percent 0
                              :children kids})))
        unassigned (->> leaves
                        (filter #(nil? (inherit-stage %)))
                        (sort-by code-sort-key)
                        (mapv #(assoc % :tree_key (str "un::" (:task_id %)) :children [])))
        root-kids (cond-> stage-nodes
                    (seq unassigned) (conj {:tree_key "stg::__unassigned__"
                                            :virtual? true
                                            :task_type "summary"
                                            :wbs_code "MISC"
                                            :name "未归属阶段任务"
                                            :status "todo"
                                            :rollup_status "todo"
                                            :rollup_percent 0
                                            :children unassigned}))
        raw-root (assoc (root-row project model) :children root-kids)
        rolled (roll-group-metrics raw-root)
        index-children (fn rec [node cmap]
                         (let [kids (or (:children node) [])
                               m (assoc cmap (:tree_key node) (mapv #(dissoc % :children) kids))]
                           (reduce #(rec %2 %1) m kids)))]
    (attach-layout (dissoc rolled :children) (index-children rolled {}) 0 [] true)))


(defn- collect-expandable-keys
  ([node] (collect-expandable-keys node 99))
  ([node max-depth]
   (loop [stack [node] acc #{}]
     (if (empty? stack)
       acc
       (let [cur (peek stack)
             rest-s (pop stack)
             kids (:children cur)
             add? (and (seq kids) (< (:tree_depth cur) max-depth))]
         (recur (if add? (into rest-s kids) rest-s)
                (if add? (conj acc (:tree_key cur)) acc)))))))


(defn- matches-query?
  [node q]
  (let [lq (str/lower-case (str/trim (or q "")))]
    (or (str/blank? lq)
        (str/includes? (str/lower-case (or (:name node) "")) lq)
        (str/includes? (str/lower-case (or (:wbs_code node) "")) lq)
        (str/includes? (str/lower-case (or (:owner_name node) "")) lq))))


(defn- filter-tree
  [node q]
  (let [lq (str/trim (or q ""))]
    (if (str/blank? lq)
      node
      (let [kids (vec (keep #(filter-tree % lq) (:children node)))]
        (when (or (:is_root node) (matches-query? node lq) (seq kids))
          (let [cnt (count kids)
                re-layout (fn rec [n depth anc last?]
                            (let [cs (or (:children n) [])
                                  nc (count cs)
                                  nanc (if (zero? depth) [] (conj anc last?))]
                              (assoc n :tree_depth depth :ancestors_last nanc :is_last last?
                                     :has_children (pos? nc)
                                     :children (vec (map-indexed #(rec %2 (inc depth) nanc (= %1 (dec nc))) cs)))))]
            (re-layout (assoc node :children kids) 0 [] true)))))))


(defn- flatten-visible
  [node expanded-keys searching?]
  (when node
    (let [open? (or searching? (contains? expanded-keys (:tree_key node)))]
      (into [(dissoc node :children)]
            (when open?
              (mapcat #(flatten-visible % expanded-keys searching?) (:children node)))))))


(defn- avatar-color
  [name-str]
  (let [palette ["#1677ff" "#13c2c2" "#52c41a" "#722ed1" "#fa8c16" "#eb2f96"]
        h (reduce #(+ (* 31 %1) (.charCodeAt (str %2) 0)) 0 (or name-str "U"))]
    (nth palette (mod (Math/abs h) (count palette)))))


(defn- gate-node?
  [row]
  (or (= "gate" (:task_type row))
      (boolean (re-find #"关口|Gate|DQ确认|需求确认|交底|SAT确认" (str (:name row))))))


(defn- node-icon
  "PPT P12/P13/P20 四类语义节点图标: 绿计划 / 红旗里程碑 / 橙关口 / 蓝会议行动 / 橙任务."
  ([row] (node-icon row 6))
  ([row mr]
   (cond
     (or (:is_root row) (= "summary" (:task_type row)))
     [:span {:title "计划" :style {:display "inline-flex" :alignItems "center" :justifyContent "center"
                                   :width 12 :height 12 :borderRadius 3 :background "#dcfce7"
                                   :border "1px solid #22c55e" :flexShrink 0 :marginRight mr}}
      [:span {:style {:width 6 :height 6 :borderRadius "50%" :background "#16a34a"}}]]
     (= "milestone" (:task_type row))
     [:svg {:width 12 :height 12 :viewBox "0 0 16 16" :title "里程碑" :style {:flexShrink 0 :marginRight mr}}
      [:line {:x1 3 :y1 2 :x2 3 :y2 14 :stroke "#dc2626" :strokeWidth 1.6 :strokeLinecap "round"}]
      [:path {:d "M 3 2 L 13 5.5 L 3 9 Z" :fill "#ef4444"}]]
     (gate-node? row)
     [:svg {:width 12 :height 12 :viewBox "0 0 16 16" :title "关口" :style {:flexShrink 0 :marginRight mr}}
      [:polygon {:points "8,1 15,8 8,15 1,8" :fill "#ffedd5" :stroke "#ea580c" :strokeWidth 1.5}]
      [:circle {:cx 8 :cy 8 :r 2.2 :fill "#ea580c"}]]
     (= "meeting_action" (:source_type row))
     [:span {:title "会议行动项" :style {:display "inline-block" :width 10 :height 10 :borderRadius 2
                                       :background "#2563eb" :flexShrink 0 :marginRight mr}}]
     :else
     [:span {:title "任务" :style {:display "inline-block" :width 10 :height 10 :borderRadius 2
                                   :background "#f59e0b" :border "1px solid #d97706" :flexShrink 0 :marginRight mr}}])))


(defn- tree-name-cell
  [row expanded? toggle!]
  (let [depth (or (:tree_depth row) 0)
        anc (:ancestors_last row)
        is-last (:is_last row)
        has-kids (:has_children row)
        line-color "#cbd5e1"
        slot-w 20
        trunk-x (fn [k] (+ 41 (* k slot-w)))]
    ;; 注意: 外层 div 保持 position: static 且不设 overflow: hidden,
    ;; 使绝对定位连线直接锚定到零纵向 padding 的 <td> 上, 跨行 100% 无缝贯通.
    [:div {:style {:display "flex" :alignItems "center" :minHeight 40 :whiteSpace "nowrap"}}
     ;; 1. 祖先层级持续竖线
     (for [k (range (max 0 (dec depth)))
           :when (not (nth anc k true))]
       ^{:key (str "anc-" k)}
       [:span {:style {:position "absolute" :left (trunk-x k) :top 0 :bottom -1
                       :borderLeft (str "1px solid " line-color) :pointerEvents "none" :zIndex 0}}])
     ;; 2. 当前层级来自父级的竖线 + 横向折线 (├ or └)
     (when (pos? depth)
       [:<>
        [:span {:style (merge {:position "absolute" :left (trunk-x (dec depth)) :top 0
                               :borderLeft (str "1px solid " line-color) :pointerEvents "none" :zIndex 0}
                              (if is-last {:height "50%"} {:bottom -1}))}]
        [:span {:style {:position "absolute" :left (trunk-x (dec depth)) :top "50%"
                        :width (if has-kids 14 17)
                        :borderTop (str "1px solid " line-color) :pointerEvents "none" :zIndex 0}}]])
     ;; 3. 已展开父节点的向下引出主干线 (从 [−] 正中心连到首条子项)
     (when (and has-kids expanded?)
       [:span {:style {:position "absolute" :left (trunk-x depth) :top "50%" :bottom -1
                       :borderLeft (str "1px solid " line-color) :pointerEvents "none" :zIndex 0}}])
     ;; 层级号 (0 / 1 / 2 / 3 / 4 / 5)
     [:span {:style {:width 20 :fontSize 11 :color "#8c8c8c" :textAlign "center"
                     :fontVariantNumeric "tabular-nums" :flexShrink 0 :marginRight 4
                     :position "relative" :zIndex 1}}
      depth]
     ;; 层级缩进占位
     (when (pos? depth)
       [:span {:style {:display "inline-block" :width (* depth slot-w) :flexShrink 0}}])
     ;; 当前节点槽位: 有子项放 [−]/[+], 叶节点直接放图标让折线无缝衔接
     [:span {:style {:display "inline-flex" :alignItems "center" :justifyContent "center"
                     :width slot-w :flexShrink 0 :position "relative" :zIndex 1}}
      (if has-kids
        [:button {:type "button"
                  :aria-label (if expanded? "折叠" "展开")
                  :on-click (fn [e] (.stopPropagation e) (toggle! (:tree_key row)))
                  :style {:width 14 :height 14 :lineHeight "11px" :fontSize 11 :padding 0
                          :border "1px solid #91caff" :borderRadius 2 :background "#e6f4ff"
                          :color "#1677ff" :cursor "pointer" :textAlign "center" :fontWeight 600}}
         (if expanded? "−" "+")]
        [node-icon row 0])]
     ;; 有子项时图标紧跟在折叠按钮右侧
     (if has-kids
       [:span {:style {:display "inline-flex" :alignItems "center" :marginLeft 2 :marginRight 6 :flexShrink 0}}
        [node-icon row 0]]
       [:span {:style {:display "inline-block" :width 4 :flexShrink 0}}])
     [:span {:title (:name row)
             :style {:overflow "hidden" :textOverflow "ellipsis" :minWidth 0 :flex "0 1 auto"
                     :color (cond (:is_root row) "#1677ff"
                                  (= "summary" (:task_type row)) "#1f2328"
                                  :else "#334155")
                     :fontWeight (if (or (:is_root row) (= "summary" (:task_type row))) 600 400)}}
      (:name row)]
     (when (:critical row)
       [antd/tag {:color "red" :style {:marginLeft 6 :marginRight 0 :lineHeight "16px" :fontSize 11 :flexShrink 0}} "关键"])
     (when (= 1 (or (:subplan_flag row) 0))
       [antd/tag {:color "purple"
                  :title (str "独立子计划" (when (seq (:subplan_owner_name row)) (str " · 责任PM: " (:subplan_owner_name row))))
                  :style {:marginLeft 6 :marginRight 0 :lineHeight "16px" :fontSize 10.5 :padding "0 5px" :flexShrink 0}}
        "子计划"])
     (when (or (:node_paused row) (= "paused" (:status row)))
       [antd/tag {:color "orange" :style {:marginLeft 6 :marginRight 0 :lineHeight "16px" :fontSize 11 :flexShrink 0}} "暂停"])
     (when (= "cancelled" (:status row))
       [antd/tag {:color "default" :style {:marginLeft 6 :marginRight 0 :lineHeight "16px" :fontSize 11 :flexShrink 0}} "已取消"])
     (when (and (not (:is_root row)) (not= "summary" (:task_type row)) (nil? (:owner_id row)))
       [:span {:title "未指派负责人" :style {:marginLeft 5 :color "#fa8c16" :fontWeight 700 :fontSize 12}} "(!)"])]))


(defn- progress-bar-cell
  [pct status]
  (let [p (max 0 (min 100 (or pct 0)))
        bar-color (cond (= status "blocked") "#ff4d4f"
                        (>= p 100) "#52c41a"
                        (pos? p) "#1677ff"
                        :else "#d9d9d9")]
    [:div {:style {:display "flex" :alignItems "center" :gap 8}}
     [:div {:style {:flex 1 :height 6 :background "#f0f0f0" :borderRadius 3 :overflow "hidden" :minWidth 60}}
      [:div {:style {:width (str p "%") :height "100%" :background bar-color :borderRadius 3 :transition "width 0.2s"}}]]
     [:span {:style {:fontSize 12 :color "#595959" :minWidth 32 :textAlign "right" :fontVariantNumeric "tabular-nums"}}
      (str p "%")]]))


(def ^:private data-source-meta
  {"manual_report" {:label "手工报工" :color "blue"}
   "plm_release" {:label "PLM发布" :color "purple"}
   "erp_kitting" {:label "ERP齐套(只读)" :color "cyan"}
   "erp_wo_receipt" {:label "ERP工单入库" :color "orange"}})


(defn- data-source-badge
  [mode wo-no]
  (let [m (get data-source-meta (or (not-empty mode) "manual_report") {:label "手工报工" :color "blue"})]
    [:span {:style {:display "inline-flex" :alignItems "center" :gap 4 :flexWrap "wrap"}}
     [antd/tag {:color (:color m) :style {:marginRight 0 :fontSize 11}} (:label m)]
     (when (seq (or wo-no ""))
       [:span {:style {:fontSize 10.5 :color "#64748b" :fontFamily "monospace"}} wo-no])]))


(defn- build-subplan-tree
  "以指定独立子计划容器为根构造聚焦下钻子树."
  [model subplan-id]
  (let [tasks (vec (or (:tasks model) []))
        by-id (into {} (map (juxt :task_id identity) tasks))
        sp (get by-id subplan-id)]
    (when sp
      (let [items (mapv #(assoc % :tree_key (:task_id %)) tasks)
            grouped (group-by (fn [t] (:parent_id t)) items)
            sorted-map (into {} (map (fn [[k vs]] [k (vec (sort-by code-sort-key vs))]) grouped))]
        (attach-layout (assoc sp :tree_key (:task_id sp)) sorted-map 0 [] true)))))


(defn- collect-tree-nodes
  [node]
  (when node
    (cons (dissoc node :children)
          (mapcat collect-tree-nodes (:children node)))))


(defn- compute-scoped-summary
  [focused-sp raw-tree]
  (let [nodes (filterv #(not (:virtual? %)) (collect-tree-nodes raw-tree))
        summaries (filterv #(= "summary" (:task_type %)) nodes)
        tasks-only (filterv #(= "task" (:task_type %)) nodes)
        gates (filterv gate-node? nodes)
        milestones (filterv #(= "milestone" (:task_type %)) nodes)
        unpublished (filterv #(= "todo" (:status %)) summaries)]
    {:plan_count (count summaries)
     :task_count (count tasks-only)
     :gate_count (count gates)
     :milestone_count (count milestones)
     :unpublished_count (count unpublished)
     :overall_percent (or (:rollup_percent focused-sp) 0)}))


(defn- plan-hierarchy-rail
  "左侧可折叠『主计划 / 独立子计划层级树』导航栏 (风格对齐 PBS 结构树与 WBS 连线)."
  [{:keys [project main-pct total-count subplans focused-id on-select collapsed? on-toggle-collapse]}]
  (let [sorted-sp (vec (sort-by code-sort-key subplans))
        cnt (count sorted-sp)]
    (if collapsed?
      [:div {:style {:width 34 :flexShrink 0 :border "1px solid #e2e8f0" :borderRadius 8
                     :background "#f8fafc" :display "flex" :flexDirection "column"
                     :alignItems "center" :padding "10px 0" :gap 8}}
       [antd/button {:size "small" :type "text" :title "展开计划层级树" :style {:padding "0 4px"}
                     :on-click on-toggle-collapse} "⇉"]
       [:span {:style {:writingMode "vertical-rl" :fontSize 11.5 :color "#64748b" :letterSpacing 2 :userSelect "none"}}
        "计划层级"]]
      [:div {:style {:width 252 :flexShrink 0 :border "1px solid #e2e8f0" :borderRadius 8
                     :background "#fff" :padding "10px 10px 12px" :display "grid" :gap 8 :alignContent "start"}}
       [:div {:style {:display "flex" :justifyContent "space-between" :alignItems "center"
                      :paddingBottom 6 :borderBottom "1px solid #f1f5f9"}}
        [:span {:style {:fontWeight 650 :fontSize 13 :color "#1e293b"}} "计划层级树"]
        [antd/space {:size 2}
         [antd/tag {:style {:marginRight 0 :fontSize 10.5 :lineHeight "16px"}} (str (inc cnt))]
         [antd/button {:size "small" :type "text" :title "折叠计划层级树" :style {:padding "0 4px"}
                       :on-click on-toggle-collapse} "⇇"]]]
       ;; 0 级根节点: 整项目主计划
       [:div {:style {:position "relative"}}
        [:div {:role "button"
               :on-click #(on-select nil)
               :style {:padding "7px 9px" :borderRadius 6 :cursor "pointer"
                       :background (if (nil? focused-id) "#e6f4ff" "#f8fafc")
                       :border (if (nil? focused-id) "1px solid #91caff" "1px solid #e2e8f0")
                       :borderLeft (if (nil? focused-id) "3px solid #1677ff" "1px solid #e2e8f0")
                       :display "grid" :gap 2}}
         [:div {:style {:display "flex" :alignItems "center" :justifyContent "space-between" :gap 6}}
          [:span {:style {:fontSize 12.5 :fontWeight 650 :color (if (nil? focused-id) "#0958d9" "#1e293b")
                          :display "inline-flex" :alignItems "center" :gap 6 :minWidth 0}}
           [:span {:style {:width 7 :height 7 :borderRadius "50%" :background "#1677ff" :flexShrink 0}}]
           [:span {:style {:overflow "hidden" :textOverflow "ellipsis" :whiteSpace "nowrap"}} "整项目主计划"]]
          [antd/tag {:color "blue" :style {:marginRight 0 :fontSize 10.5 :lineHeight "16px" :padding "0 5px"}}
           (str (or main-pct 0) "%")]]
         [:div {:style {:fontSize 11 :color "#64748b" :paddingLeft 13 :overflow "hidden" :textOverflow "ellipsis" :whiteSpace "nowrap"}}
          (str (:project_no project) " · 共 " total-count " 项")]]
        ;; 1 级子节点: 独立子计划树枝 (连续竖线 + L型折线)
        [:div {:style {:marginTop 4 :position "relative"}}
         (doall
           (for [[idx sp] (map-indexed vector sorted-sp)
                 :let [active? (= focused-id (:task_id sp))
                       last? (= idx (dec cnt))
                       pct (or (:rollup_percent sp) 0)
                       conflict? (pos? (or (:conflict_count sp) 0))
                       dot-c (cond conflict? "#ef4444"
                                   (>= pct 100) "#22c55e"
                                   (pos? pct) "#1677ff"
                                   :else "#94a3b8")]]
             ^{:key (:task_id sp)}
             [:div {:style {:position "relative" :paddingLeft 20 :paddingTop 4}}
              ;; 纵向主干线
              [:span {:style (merge {:position "absolute" :left 9 :top 0
                                     :borderLeft "1px solid #cbd5e1" :pointerEvents "none"}
                                    (if last? {:height 22} {:bottom 0}))}]
              ;; 横向折线
              [:span {:style {:position "absolute" :left 9 :top 22 :width 11
                              :borderTop "1px solid #cbd5e1" :pointerEvents "none"}}]
              [:div {:role "button"
                     :on-click #(on-select (if active? nil (:task_id sp)))
                     :style {:padding "6px 8px" :borderRadius 6 :cursor "pointer"
                             :background (cond active? "#e6f4ff" conflict? "#fff2f0" :else "#ffffff")
                             :border (cond active? "1px solid #91caff"
                                           conflict? "1px solid #ffa39e"
                                           :else "1px solid #e2e8f0")
                             :borderLeft (cond active? "3px solid #1677ff"
                                               conflict? "3px solid #ef4444"
                                               :else "1px solid #e2e8f0")
                             :display "grid" :gap 3 :transition "all 0.12s"}}
               [:div {:style {:display "flex" :alignItems "flex-start" :justifyContent "space-between" :gap 5}}
                [:span {:style {:fontSize 12 :fontWeight (if active? 650 500) :lineHeight 1.35
                                :color (if active? "#0958d9" "#1e293b")
                                :display "inline-flex" :alignItems "flex-start" :gap 5 :minWidth 0}}
                 [:span {:style {:width 7 :height 7 :borderRadius "50%" :background dot-c
                                 :flexShrink 0 :marginTop 5}}]
                 [:span (:name sp)]]
                [antd/tag {:color (cond conflict? "red" (>= pct 100) "green" (pos? pct) "blue" :else "default")
                           :style {:marginRight 0 :fontSize 10 :lineHeight "15px" :padding "0 4px" :flexShrink 0}}
                 (str pct "%")]]
               [:div {:style {:fontSize 10.5 :color "#64748b" :paddingLeft 12 :display "flex"
                              :alignItems "center" :gap 6 :flexWrap "wrap"}}
                [:span (or (not-empty (first (str/split (str (or (:subplan_owner_name sp) "未委派")) #"[(（]")))
                           "未委派")]
                (when (seq (:window_end_date sp))
                  [:span {:style {:color (if conflict? "#cf1322" "#94a3b8") :fontFamily "monospace"}}
                   (subs (:window_end_date sp) 0 (min 10 (count (:window_end_date sp))))])
                (when conflict?
                  [antd/tag {:color "red" :style {:marginRight 0 :fontSize 9.5 :lineHeight "14px" :padding "0 4px"}}
                   (str "超窗 " (:conflict_count sp))])]]]))]]])))


(defn- owner-cell
  [owner-name]
  (if (str/blank? (or owner-name ""))
    [:span {:style {:color "#bfbfbf"}} "—"]
    [:span {:style {:display "inline-flex" :alignItems "center" :gap 6 :whiteSpace "nowrap"}}
     [:span {:style {:display "inline-flex" :alignItems "center" :justifyContent "center"
                     :width 20 :height 20 :borderRadius "50%" :fontSize 11 :color "#fff"
                     :background (avatar-color owner-name) :flexShrink 0}}
      (subs owner-name 0 1)]
     [:span {:style {:fontSize 12 :color "#334155"}} owner-name]]))


(defn- kpi-strip
  [summary & [progress-label]]
  (let [item (fn [label val color]
               [:span {:style {:display "inline-flex" :alignItems "center" :gap 3 :fontSize 12.5 :color "#475569"}}
                label
                [:strong {:style {:color (or color "#1f2328") :fontVariantNumeric "tabular-nums"}}
                 (str "[" (or val 0) "]")]
                "条"])]
    [:div {:style {:display "flex" :gap 14 :alignItems "center" :flexWrap "wrap"
                   :padding "7px 12px" :background "#f8fafc" :border "1px solid #e2e8f0"
                   :borderRadius 6 :marginBottom 10}}
     (item "计划" (:plan_count summary) "#1677ff")
     (item "任务" (:task_count summary) "#fa8c16")
     (item "关口" (:gate_count summary) "#722ed1")
     (item "里程碑" (:milestone_count summary) "#13c2c2")
     (item "未发布计划" (:unpublished_count summary) (if (pos? (or (:unpublished_count summary) 0)) "#cf1322" "#389e0d"))
     (when (some? (:overall_percent summary))
       [:span {:style {:marginLeft "auto" :fontSize 12 :color "#64748b"}}
        (or progress-label "整体进度：") [:strong {:style {:color "#1677ff"}} (str (:overall_percent summary) "%")]])]))


(defn wbs-tree-section
  "企业级多级树状项目计划工作台 (支持独立子计划分权、一键下钻聚焦、数据源标识与过渡导入)."
  [{:keys [base model options editable? plan-open? has-subplan-manage? allowed-import-tabs can-feedback? project open! open-ai! open-clone! open-transition!]}]
  (let [[view-mode set-view-mode!] (hooks/use-state "default")
        [query set-query!] (hooks/use-state "")
        [depth-limit set-depth-limit!] (hooks/use-state 99)
        [expanded set-expanded!] (hooks/use-state nil)
        [display-mode set-display-mode!] (hooks/use-state "table")
        [show-col-cfg? set-show-col-cfg!] (hooks/use-state false)
        [hidden-cols set-hidden-cols!] (hooks/use-state #{"actual" "source_type" "scope_base"})
        [selected-ids set-selected-ids!] (hooks/use-state [])
        [batch-busy? set-batch-busy!] (hooks/use-state false)
        [focused-subplan-id set-focused-subplan-id!] (hooks/use-state nil)
        [rail-collapsed? set-rail-collapsed!] (hooks/use-state false)
        subplans (vec (or (:subplans model) []))
        focused-sp (when focused-subplan-id
                     (first (filter #(= focused-subplan-id (:task_id %)) subplans)))
        main-editor? (not= false (:is_main_plan_editor model))
        can-write-any? (or editable? (and (not= false plan-open?) has-subplan-manage?))
        toggle-col! (fn [k]
                      (set-hidden-cols! (fn [s] (if (contains? s k) (disj s k) (conj s k)))))
        run-batch! (fn [action label]
                     (when (and (seq selected-ids) (not batch-busy?))
                       (set-batch-busy! true)
                       (shared/request! :post (str base "/planning/batch-action")
                                        {:version (:version project)
                                         :action action
                                         :task_ids (vec selected-ids)
                                         :reason (str "WBS 树批量" label)}
                                        (fn [_]
                                          (set-batch-busy! false)
                                          (set-selected-ids! [])
                                          (antd/success! (str "已批量" label " " (count selected-ids) " 条任务"))
                                          (when-let [cb (:on-refresh project)] (cb))
                                          (js/window.dispatchEvent (js/CustomEvent. "pms-plan-refresh")))
                                        (fn [msg]
                                          (set-batch-busy! false)
                                          (antd/error! (str "批量操作失败：" msg))))))
        tasks (or (:tasks model) [])
        raw-tree (cond
                   focused-sp (or (build-subplan-tree model (:task_id focused-sp))
                                  (build-default-tree project model))
                   (= view-mode "stage") (build-stage-structure-tree project model)
                   :else (build-default-tree project model))
        all-keys (collect-expandable-keys raw-tree 99)
        active-expanded (if (nil? expanded) all-keys expanded)
        filtered (filter-tree raw-tree query)
        searching? (not (str/blank? (str/trim (or query ""))))
        rows (or (flatten-visible filtered active-expanded searching?) [])
        apply-depth! (fn [d]
                       (set-depth-limit! d)
                       (set-expanded! (collect-expandable-keys raw-tree d)))
        toggle! (fn [k]
                  (set-expanded! (let [cur (if (nil? expanded) all-keys expanded)]
                                   (if (contains? cur k) (disj cur k) (conj cur k)))))
        base-summary (or (:plan_summary model)
                         {:plan_count (count (filter #(= "summary" (:task_type %)) tasks))
                          :task_count (count (filter #(= "task" (:task_type %)) tasks))
                          :milestone_count (count (filter #(= "milestone" (:task_type %)) tasks))
                          :gate_count 0
                          :unpublished_count (count tasks)
                          :overall_percent (get-in model [:progress_rollup :overall_percent] 0)})
        summary (if focused-sp
                  (compute-scoped-summary focused-sp raw-tree)
                  base-summary)
        can-import? (boolean (and open-transition! (seq allowed-import-tabs)))
        can-import-kitting? (boolean (and can-import? (some #{"kitting"} allowed-import-tabs)))
        more-menu-items (cond-> []
                          (and editable? (seq (:stages model)))
                          (conj {:key "derive" :label "模板派生计划"
                                 :onClick #(open! (forms/derive-dialog base))})
                          (and editable? open-clone!)
                          (conj {:key "clone" :label "复用标杆计划"
                                 :onClick open-clone!})
                          editable?
                          (conj {:key "new-l1" :label "新建一级计划"
                                 :onClick #(open! (forms/task-dialog base model options nil
                                                                     {:task_type "summary" :duration_days 0
                                                                      :wbs_code (forms/next-child-code "" tasks)}))}))
        columns
        [{:title "名称" :key "name" :width 340
          :onCell (fn [_ _] #js {:style #js {:padding "0 8px" :position "relative"}})
          :render (fn [_ js-row]
                    (let [row (js->clj js-row :keywordize-keys true)]
                      (r/as-element [tree-name-cell row (or searching? (contains? active-expanded (:tree_key row))) toggle!])))}
         {:title "类型" :key "plan_level_label" :width 96
          :render (fn [_ js-row]
                    (let [row (js->clj js-row :keywordize-keys true)]
                      (r/as-element [:span {:style {:color (if (= "summary" (:task_type row)) "#1f2328" "#475569")
                                                    :fontSize 12}}
                                     (task-type-label row)])))}
         {:title "状态" :key "status" :width 96
          :render (fn [_ js-row]
                    (let [row (js->clj js-row :keywordize-keys true)
                          st (if (or (:is_root row) (= "summary" (:task_type row)))
                               (or (:rollup_status row) (:status row))
                               (:status row))]
                      (r/as-element [w/badge st])))}
         {:title "编码" :dataIndex "wbs_code" :width 180 :ellipsis true
          :render (fn [v] (r/as-element [:span {:style {:fontFamily "monospace" :fontSize 12 :color "#334155"}} (shared/display-value v)]))}
         {:title "前置任务" :key "predecessors" :width 210
          :render (fn [_ js-row]
                    (let [preds (js->clj (aget js-row "predecessors") :keywordize-keys true)]
                      (if (seq preds)
                        (r/as-element [:div {:style {:display "flex" :gap 4 :flexWrap "wrap" :overflow "hidden" :maxWidth "100%"}}
                                       (for [p preds]
                                         (let [lbl (str (or (:wbs_code p) "?") "(" (:dependency_type p) ")")]
                                           ^{:key (:dependency_id p)}
                                           [antd/tag {:title lbl
                                                      :style {:marginRight 0 :fontSize 11 :maxWidth "100%"
                                                              :overflow "hidden" :textOverflow "ellipsis" :whiteSpace "nowrap"}}
                                            lbl]))])
                        "—")))}
         {:title "执行人" :key "owner_name" :width 155
          :render (fn [_ js-row]
                    (r/as-element [owner-cell (aget js-row "owner_name")]))}
         {:title "计划开始时间" :dataIndex "planned_start" :width 115 :render shared/display-value}
         {:title "计划完成时间" :dataIndex "planned_end" :width 115 :render shared/display-value}
         {:title "实际进度" :key "progress" :width 145
          :render (fn [_ js-row]
                    (let [row (js->clj js-row :keywordize-keys true)
                          pct (if (or (:is_root row) (= "summary" (:task_type row)))
                                (or (:rollup_percent row) 0)
                                (or (:percent_complete row) 0))
                          st (if (or (:is_root row) (= "summary" (:task_type row)))
                               (or (:rollup_status row) (:status row))
                               (:status row))]
                      (r/as-element [progress-bar-cell pct st])))}
         {:title "数据驱动" :key "data_source_mode" :width 155
          :render (fn [_ js-row]
                    (let [row (js->clj js-row :keywordize-keys true)]
                      (if (or (:is_root row) (:virtual? row))
                        "—"
                        (r/as-element [data-source-badge (:data_source_mode row) (:external_work_order row)]))))}
         {:title "进度偏差" :key "variance" :width 95
          :render (fn [_ js-row]
                    (let [fv (aget js-row "baseline_finish_variance")]
                      (if (and (number? fv) (not (zero? fv)))
                        (r/as-element [antd/tag {:color (if (pos? fv) "red" "green") :style {:marginRight 0 :fontSize 11}}
                                       (str (when (pos? fv) "+") fv "天")])
                        "—")))}
         {:title "实际开始/完成" :key "actual" :width 185
          :render (fn [_ js-row]
                    (let [a (aget js-row "actual_start") b (aget js-row "actual_end")]
                      (if (or a b) (str (or a "—") " / " (or b "—")) "—")))}
         {:title "来源" :dataIndex "source_type" :width 90
          :render #(get {"derived" "模板派生" "template" "模板容器" "meeting_action" "会议行动"} % (or % "手工"))}
         {:title "范围/基线" :key "scope_base" :width 185
          :render (fn [_ js-row]
                    (let [leaf? (aget js-row "scope_leaf")
                          cov? (aget js-row "scope_covered")
                          st (aget js-row "baseline_state")
                          fv (aget js-row "baseline_finish_variance")
                          virt? (aget js-row "virtual?")]
                      (r/as-element
                        (if virt?
                          [:span {:style {:color "#bfbfbf"}} "—"]
                          [:span {:style {:display "inline-flex" :gap 4 :flexWrap "wrap"}}
                           (when leaf?
                             [antd/tag {:color (if cov? "green" "orange") :style {:marginRight 0 :fontSize 11}}
                              (if cov? "已覆盖" "未覆盖")])
                           (when st
                             [antd/tag {:color (case st "behind" "red" "ahead" "green" "added" "orange" "blue")
                                        :style {:marginRight 0 :fontSize 11}}
                              (str (get {"behind" "延后" "ahead" "提前" "added" "新增" "on_baseline" "持平"} st st)
                                   (when (and (= "behind" st) (number? fv) (pos? fv)) (str "+" fv "天")))])]))))}
         {:title "操作" :key "actions" :width 275 :fixed "right"
          :render (fn [_ js-row]
                    (let [row (js->clj js-row :keywordize-keys true)
                          is-sp? (= 1 (or (:subplan_flag row) 0))
                          mode (or (not-empty (:data_source_mode row)) "manual_report")
                          row-edit? (and (not= false plan-open?) (if (contains? row :can_edit) (boolean (:can_edit row)) editable?))
                          row-add? (and (not= false plan-open?) (if (contains? row :can_add_child) (boolean (:can_add_child row)) (and editable? (= "summary" (:task_type row)))))
                          row-fb? (and (not= "summary" (:task_type row))
                                       (not= "erp_kitting" mode)
                                       (= "execution" (:status project))
                                       (if (contains? row :can_feedback) (boolean (:can_feedback row)) can-feedback?))]
                      (r/as-element
                        [:div {:style {:display "flex" :alignItems "center" :gap 2 :whiteSpace "nowrap"}}
                         (cond
                           (:is_root row)
                           (when editable?
                             [w/edit-button "+ 一级计划"
                              #(open! (forms/task-dialog base model options nil
                                                         {:task_type "summary" :duration_days 0
                                                          :wbs_code (forms/next-child-code "" tasks)}))])

                           (:virtual? row)
                           [:span {:style {:color "#bfbfbf" :fontSize 12}} "分组视图"]

                           :else
                           [:<>
                            (when (and is-sp? (not= focused-subplan-id (:task_id row)))
                              [antd/button {:type "link" :size "small" :style {:padding "0 4px" :fontWeight 650 :color "#722ed1"}
                                            :on-click #(do (set-focused-subplan-id! (:task_id row)) (set-expanded! nil))}
                               "下钻子计划 →"])
                            (when (and is-sp? (= focused-subplan-id (:task_id row)))
                              [antd/button {:type "link" :size "small" :style {:padding "0 4px"}
                                            :on-click #(do (set-focused-subplan-id! nil) (set-expanded! nil))}
                               "← 返回主计划"])
                            (when (and row-add? (= "summary" (:task_type row)))
                              [w/edit-button "+ 子项"
                               #(open! (forms/task-dialog base model options nil
                                                          {:parent_id (:task_id row)
                                                           :wbs_code (forms/next-child-code (:wbs_code row) tasks)
                                                           :stage_code (:stage_code row)
                                                           :node_id (:node_id row)
                                                           :task_type "task" :duration_days 1}))])
                            (when row-edit?
                              [w/edit-button "编辑" #(open! (forms/task-dialog base model options row))])
                            (when row-edit?
                              [w/edit-button "删除" #(open! (remove-dialog (str base "/tasks/" (:task_id row)) "删除WBS任务"))])
                            (when (and (= "erp_kitting" mode) (not= "summary" (:task_type row)) can-import-kitting?)
                              [antd/button {:type "link" :size "small" :style {:padding "0 4px" :color "#0891b2" :fontWeight 600}
                                            :on-click #(open-transition! "kitting")} "ERP导入"])
                            (when row-fb?
                              [w/edit-button "反馈进度" #(open! (forms/feedback-dialog base row))])
                            (when (and (not row-edit?) (not row-add?) (not row-fb?) (not is-sp?) (not= "erp_kitting" mode))
                              [:span {:style {:color "#94a3b8" :fontSize 11 :padding "0 4px"}} "只读"])
                            (when (and (not= "summary" (:task_type row))
                                       (re-find #"预投|包材|直发|交货|出口|物料匹配" (str (:name row))))
                              [w/edit-button "业务单据→" #(rf/dispatch [:navigate :pms-project {:id (:project_id project) :tab "delivery"}])])])])))}]
        visible-columns (filterv #(not (contains? hidden-cols (:key % (name (or (:dataIndex %) ""))))) columns)
        scroll-x (reduce (fn [acc c] (+ acc (or (:width c) 120))) 0 visible-columns)]
        [shared/panel (if focused-sp (str "独立子计划：" (:name focused-sp)) "项目计划与 WBS 树")
     (if focused-sp
       "当前子计划工作区，进度自动向上汇总"
       "多级 WBS 分解与逐级自动汇总")
     (when (or can-write-any? can-import?)
       [antd/space {:size 8 :wrap false :style {:flexShrink 0}}
        (when can-import?
          [antd/button {:style {:borderColor "#0891b2" :color "#0891b2" :background "#ecfeff" :fontWeight 600}
                        :on-click #(open-transition! (first allowed-import-tabs))}
           "外部过渡导入"])
        (when (and editable? open-ai!)
          [antd/button {:style {:borderColor "#1677ff" :color "#1677ff" :background "#f0f7ff" :fontWeight 600}
                        :on-click open-ai!}
           "✦ AI 制定计划"])
        (when (seq more-menu-items)
          [antd/dropdown {:menu {:items (clj->js more-menu-items)} :trigger ["click"]}
           [antd/button "更多编制 ▾"]])
        (when editable?
          [antd/button {:type "primary" :on-click #(open! (forms/task-dialog base model options nil))}
           "+ 新建WBS任务"])
        (when (and (not editable?) focused-sp (:can_manage focused-sp))
          [antd/button {:type "primary" :on-click #(open! (forms/task-dialog base model options nil
                                                                             {:parent_id (:task_id focused-sp)
                                                                              :wbs_code (forms/next-child-code (:wbs_code focused-sp) tasks)
                                                                              :task_type "task" :duration_days 1}))}
           "+ 拆解本子计划任务"])])
     [:div {:style {:display "flex" :gap 12 :alignItems "flex-start" :minWidth 0}}
      (when (seq subplans)
        [plan-hierarchy-rail
         {:project project
          :main-pct (:overall_percent base-summary)
          :total-count (count (filter #(not (:virtual? %)) tasks))
          :subplans subplans
          :focused-id focused-subplan-id
          :collapsed? rail-collapsed?
          :on-toggle-collapse #(set-rail-collapsed! not)
          :on-select #(do (set-focused-subplan-id! %) (set-expanded! nil))}])
      [:div {:style {:flex 1 :minWidth 0}}
       (when focused-sp
         [:div {:style {:display "flex" :alignItems "center" :gap 10 :flexWrap "wrap"
                        :padding "8px 12px" :marginBottom 10 :borderRadius 6
                        :background "#eff6ff" :border "1px solid #bfdbfe"}}
          [antd/button {:size "small" :on-click #(do (set-focused-subplan-id! nil) (set-expanded! nil))}
           "← 返回主计划"]
          [:span {:style {:fontSize 13 :color "#1e3a8a" :fontWeight 650}}
           (str "整项目主计划 / " (:name focused-sp))]
          [antd/tag {:color "purple" :style {:marginRight 0}}
           (str "责任PM: " (or (not-empty (:subplan_owner_name focused-sp)) "未委派"))]
          (when (seq (:window_end_date focused-sp))
            [antd/tag {:color (if (pos? (or (:conflict_count focused-sp) 0)) "red" "blue") :style {:marginRight 0}}
             (str "主计划红线: " (:window_end_date focused-sp))])
          [antd/tag {:color (if (>= (or (:rollup_percent focused-sp) 0) 100) "green" "blue") :style {:marginRight 0}}
           (str "汇总进度: " (or (:rollup_percent focused-sp) 0) "%")]
          (when (pos? (or (:conflict_count focused-sp) 0))
            [antd/tag {:color "red" :style {:marginRight 0}} (str "超窗冲突 " (:conflict_count focused-sp) " 项")])
          (when-not main-editor?
            [antd/tag {:color "gold" :style {:marginRight 0}} "子计划分权模式：仅可维护所辖子计划"])])
       [kpi-strip summary (if focused-sp "子计划进度：" "整体进度：")]
      [:div {:style {:display "flex" :gap 10 :alignItems "center" :flexWrap "wrap" :marginBottom 12}}
       [antd/input {:allowClear true :value query :placeholder "请输入搜索关键字 (编码 / 名称 / 执行人)"
                    :on-change #(set-query! (.. % -target -value))
                    :style {:width 260 :height 34 :minHeight 34}}]
       [antd/select {:value view-mode :style {:width 155 :height 34 :minHeight 34}
                     :on-change (fn [v] (set-view-mode! v) (set-expanded! nil))
                     :options [{:value "default" :label "默认树状视图"}
                               {:value "stage" :label "阶段×结构视图"}]}]
       [antd/select {:value depth-limit :style {:width 125 :height 34 :minHeight 34}
                     :on-change apply-depth!
                     :options [{:value 99 :label "全部展开"}
                               {:value 1 :label "展开到 1 级"}
                               {:value 2 :label "展开到 2 级"}
                               {:value 3 :label "展开到 3 级"}
                               {:value 4 :label "展开到 4 级"}
                               {:value 0 :label "全部折叠"}]}]
       [antd/segmented {:value display-mode :onChange set-display-mode!
                        :options [{:value "table" :label "表格视图"}
                                  {:value "gantt" :label "甘特图"}]}]
       (when (= display-mode "table")
         [antd/button {:size "small" :type (if show-col-cfg? "primary" "default")
                       :on-click #(set-show-col-cfg! not)} "列设置"])
       (when (and can-write-any? (seq selected-ids))
         [antd/space {:size 6}
          [antd/tag {:color "blue" :style {:marginRight 0}} (str "已选 " (count selected-ids) " 条")]
          [antd/button {:size "small" :loading batch-busy? :on-click #(run-batch! "pause" "暂停")} "批量暂停"]
          [antd/button {:size "small" :loading batch-busy? :on-click #(run-batch! "resume" "重启")} "批量重启"]
          [antd/button {:size "small" :danger true :loading batch-busy? :on-click #(run-batch! "cancel" "取消")} "批量取消"]])
       [:span {:style {:marginLeft "auto" :fontSize 12 :color "#8c8c8c"}}
        (str "当前显示 " (count rows) " 行"
             (when (= view-mode "stage") " · 阶段×结构视图为只读分组, 真实任务行可直接编辑/反馈"))]]
      (when (and show-col-cfg? (= display-mode "table"))
        [:div {:style {:display "flex" :flexWrap "wrap" :gap 12 :padding "8px 12px" :marginBottom 10
                       :background "#f8fafc" :border "1px solid #e2e8f0" :borderRadius 6 :fontSize 12}}
         [:strong {:style {:color "#475569"}} "显示列："]
         (for [[k lbl] [["wbs_code" "编码"] ["predecessors" "前置任务"] ["owner_name" "执行人"]
                        ["planned_start" "计划开始"] ["planned_end" "计划完成"]
                        ["progress" "实际进度"] ["data_source_mode" "数据驱动"] ["variance" "进度偏差"]
                        ["actual" "实际起止"] ["source_type" "来源"] ["scope_base" "范围/基线"]]]
           ^{:key k}
           [antd/checkbox {:checked (not (contains? hidden-cols k))
                           :onChange #(toggle-col! k)} lbl])])
      (if (= display-mode "gantt")
        [plan-gantt/gantt-view
         {:rows rows
          :dependencies (:dependencies model)
          :project project
          :expanded active-expanded
          :toggle! toggle!
          :on-edit (when editable? #(open! (forms/task-dialog base model options %)))}]
        [antd/table {:rowKey (fn [^js r _] (or (.-tree_key r) (.-task_id r)))
                     :rowSelection (when (and editable? (not focused-sp))
                                     {:selectedRowKeys (clj->js selected-ids)
                                      :onChange (fn [ks] (set-selected-ids! (vec (js->clj ks))))
                                      :getCheckboxProps (fn [^js r]
                                                          #js {:disabled (or (true? (.-virtual r)) (nil? (.-task_id r)))})})
                     :size "small"
                     :dataSource (clj->js rows)
                     :pagination false
                     :scroll {:x scroll-x}
                     :locale {:emptyText "暂无计划记录"}
                     :columns (clj->js visible-columns)}])]]]))
