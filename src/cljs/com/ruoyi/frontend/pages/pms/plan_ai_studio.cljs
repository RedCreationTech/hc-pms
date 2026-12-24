(ns com.ruoyi.frontend.pages.pms.plan-ai-studio
  "AI 智能制定计划工作室 (渐进式可见树状生长 + 实时思考步骤 + 人工二次确认落库) 与标杆项目复用弹窗."
  (:require
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def ^:private scenario-presets
  [{:label "新能源整线 5 级标准计划（含长周期预投）"
    :depth 5
    :prompt "基于当前项目 PBS 结构，制定新能源装备整线 5 级标准 WBS 计划：包含立项管理、费用基线、设计准备（长周期物料预投、原材料预投）、研发设计（细分到单元与核心单机机械/电气/软件）、零件齐套 G4、车间六步装配、SIT/FAT 与现场 SAT，并生成关键里程碑和前置依赖。"}
   {:label "按目标交期倒排 + 关键里程碑"
    :depth 5
    :prompt "围绕目标完工日倒排关键路径，明确 DQ 设计确认、零件齐套 G4、装配交接 G5、FAT 出厂验收、项目交底 G7 与客户终验 SAT 等关键里程碑，确保工期紧凑可控。"}
   {:label "研发样机并行加速计划（SS 搭接）"
    :depth 4
    :prompt "压缩整体交付周期，采用 SS 并行搭接机制让长周期预投、电气控制与机械出图合理并行，生成 4 级并行加速计划树。"}])


(def ^:private phase-labels
  ["① 读取项目上下文与 PBS 交付结构"
   "② 调用大模型拆解多级 WBS 树状计划"
   "③ 校验前置依赖无环与 CPM 排程试算"
   "④ 渐进式绘制计划树等待人工确认"])


(def ^:private level-names
  {1 "一级计划" 2 "二级计划" 3 "三级计划" 4 "四级计划" 5 "五级计划"})


(defn- compute-preview-layout
  "为预览树计算层级深度与跨行无缝连线信息 (仅基于已展示出来的任务子集)."
  [tasks]
  (let [by-code (into {} (map (juxt :wbs_code identity) tasks))
        children-by-p (group-by (fn [t]
                                  (let [pc (:parent_code t)]
                                    (if (and pc (contains? by-code pc)) pc "__root__")))
                                tasks)
        visit (fn rec [parent-k depth anc]
                (let [kids (vec (get children-by-p parent-k []))
                      cnt (count kids)]
                  (mapcat (fn [idx t]
                            (let [last? (= idx (dec cnt))
                                  has-kids? (pos? (count (get children-by-p (:wbs_code t) [])))
                                  next-anc (if (zero? depth) [] (conj anc last?))
                                  node (assoc t
                                              :depth depth
                                              :ancestors_last next-anc
                                              :is_last last?
                                              :has_children has-kids?)]
                              (into [node] (rec (:wbs_code t) (inc depth) next-anc))))
                          (range cnt)
                          kids)))]
    (vec (visit "__root__" 0 []))))


(defn- mini-icon
  [task-type]
  (cond
    (= "summary" task-type)
    [:span {:style {:display "inline-block" :width 8 :height 8 :borderRadius "50%" :background "#52c41a" :flexShrink 0}}]
    (= "milestone" task-type)
    [:span {:style {:display "inline-block" :width 8 :height 8 :background "#1677ff" :transform "rotate(45deg)" :flexShrink 0}}]
    :else
    [:span {:style {:display "inline-block" :width 8 :height 8 :borderRadius 2 :background "#fa8c16" :flexShrink 0}}]))


(defn- preview-row
  [row idx is-new?]
  (let [d (or (:depth row) 0)
        anc (:ancestors_last row)
        last? (:is_last row)
        has-kids? (:has_children row)
        line-color "#cbd5e1"
        slot-w 18
        tx (fn [k] (+ 38 (* k slot-w)))
        type-label (cond
                     (= "summary" (:task_type row)) (get level-names (inc d) (str (inc d) "级计划"))
                     (= "milestone" (:task_type row)) "里程碑"
                     :else "任务")]
    [:tr {:key (or (:wbs_code row) idx)
          :style {:background (if is-new? "#e6f4ff" "#ffffff")
                  :transition "background 0.45s ease"
                  :borderBottom "1px solid #f0f0f0"}}
     [:td {:style {:padding "0 8px" :position "relative" :height 36 :whiteSpace "nowrap" :maxWidth 380}}
      (for [k (range (max 0 (dec d)))
            :when (not (nth anc k true))]
        ^{:key (str "a-" k)}
        [:span {:style {:position "absolute" :left (tx k) :top 0 :bottom -1 :borderLeft (str "1px solid " line-color) :pointerEvents "none"}}])
      (when (pos? d)
        [:<>
         [:span {:style (merge {:position "absolute" :left (tx (dec d)) :top 0 :borderLeft (str "1px solid " line-color) :pointerEvents "none"}
                               (if last? {:height "50%"} {:bottom -1}))}]
         [:span {:style {:position "absolute" :left (tx (dec d)) :top "50%" :width 14 :borderTop (str "1px solid " line-color) :pointerEvents "none"}}]])
      (when has-kids?
        [:span {:style {:position "absolute" :left (tx d) :top "50%" :bottom -1 :borderLeft (str "1px solid " line-color) :pointerEvents "none"}}])
      [:div {:style {:display "flex" :alignItems "center" :height 36}}
       [:span {:style {:width 18 :fontSize 11 :color "#94a3b8" :textAlign "center" :marginRight 4 :flexShrink 0}} (inc d)]
       (when (pos? d) [:span {:style {:display "inline-block" :width (* d slot-w) :flexShrink 0}}])
       [:span {:style {:display "inline-flex" :alignItems "center" :justifyContent "center" :width slot-w :flexShrink 0 :position "relative" :zIndex 1}}
        [mini-icon (:task_type row)]]
       [:span {:title (:name row)
               :style {:marginLeft 4 :overflow "hidden" :textOverflow "ellipsis" :fontSize 13
                       :fontWeight (if (= "summary" (:task_type row)) 600 400)
                       :color (if is-new? "#0958d9" "#1e293b")}}
        (:name row)]
       (when (:critical row)
         [antd/tag {:color "red" :style {:marginLeft 6 :marginRight 0 :lineHeight "15px" :fontSize 10}} "关键"])]]
     [:td {:style {:padding "6px 8px" :fontSize 12 :color "#475569" :whiteSpace "nowrap"}} type-label]
     [:td {:style {:padding "6px 8px" :fontSize 12 :fontFamily "monospace" :color "#334155" :whiteSpace "nowrap"}} (:wbs_code row)]
     [:td {:style {:padding "6px 8px" :fontSize 12 :color "#475569" :textAlign "center" :whiteSpace "nowrap"}}
      (if (= "task" (:task_type row)) (str (:duration_days row) "天") "—")]
     [:td {:style {:padding "6px 8px" :fontSize 12 :color "#64748b" :whiteSpace "nowrap"}} (or (:planned_start row) (:start_date row) "—")]
     [:td {:style {:padding "6px 8px" :fontSize 12 :color "#64748b" :whiteSpace "nowrap"}} (or (:planned_end row) (:start_date row) "—")]]))


(defn- live-counters
  [visible-tasks total-tasks dep-count visible-dep-count]
  (let [p (count (filter #(= "summary" (:task_type %)) visible-tasks))
        t (count (filter #(= "task" (:task_type %)) visible-tasks))
        m (count (filter #(= "milestone" (:task_type %)) visible-tasks))
        pct (if (pos? total-tasks) (int (Math/round (* 100 (/ (count visible-tasks) total-tasks)))) 0)]
    [:div {:style {:display "flex" :alignItems "center" :gap 14 :flexWrap "wrap"
                   :padding "8px 12px" :background "#f8fafc" :border "1px solid #e2e8f0"
                   :borderRadius 6 :marginBottom 10}}
     [:span {:style {:fontSize 12 :color "#475569"}} "计划 " [:strong {:style {:color "#1677ff"}} (str "[" p "]")] " 条"]
     [:span {:style {:fontSize 12 :color "#475569"}} "任务 " [:strong {:style {:color "#fa8c16"}} (str "[" t "]")] " 条"]
     [:span {:style {:fontSize 12 :color "#475569"}} "里程碑 " [:strong {:style {:color "#13c2c2"}} (str "[" m "]")] " 条"]
     [:span {:style {:fontSize 12 :color "#475569"}} "依赖 " [:strong {:style {:color "#722ed1"}} (str "[" visible-dep-count "/" dep-count "]")] " 条"]
     [:div {:style {:marginLeft "auto" :display "flex" :alignItems "center" :gap 8 :minWidth 180}}
      [:div {:style {:flex 1 :height 6 :background "#e2e8f0" :borderRadius 3 :overflow "hidden"}}
       [:div {:style {:width (str pct "%") :height "100%" :background (if (>= pct 100) "#52c41a" "#1677ff") :transition "width 0.15s"}}]]
      [:span {:style {:fontSize 12 :fontWeight 600 :color (if (>= pct 100) "#389e0d" "#1677ff") :minWidth 36 :textAlign "right"}}
       (str pct "%")]]]))


(defn ai-plan-modal
  "AI 智能制定多级计划工作室 Modal."
  [{:keys [base project model on-close on-saved]}]
  (let [[prompt set-prompt!] (hooks/use-state (:prompt (first scenario-presets)))
        [depth set-depth!] (hooks/use-state 5)
        [target-end set-target-end!] (hooks/use-state (or (:end_date project) ""))
        [stage set-stage!] (hooks/use-state :input) ;; :input | :thinking | :building | :ready
        [phase set-phase!] (hooks/use-state 0)
        [draft set-draft!] (hooks/use-state nil)
        [revealed set-revealed!] (hooks/use-state 0)
        [error set-error!] (hooks/use-state nil)
        [saving? set-saving!] (hooks/use-state false)
        scroll-ref (hooks/use-ref nil)
        total-tasks (count (or (:tasks draft) []))
        visible-tasks (if draft (vec (take revealed (:tasks draft))) [])
        visible-codes (set (map :wbs_code visible-tasks))
        visible-deps (if draft
                       (filterv #(and (contains? visible-codes (:predecessor_code %))
                                      (contains? visible-codes (:successor_code %)))
                                (:dependencies draft))
                       [])
        layout-rows (when (seq visible-tasks) (compute-preview-layout visible-tasks))]
    ;; 思考阶段推进动画
    (hooks/use-effect
      (fn []
        (when (= stage :thinking)
          (let [t1 (js/setTimeout #(set-phase! 1) 450)
                t2 (js/setTimeout #(set-phase! 2) 1200)]
            (fn [] (js/clearTimeout t1) (js/clearTimeout t2)))))
      [stage])
    ;; 渐进式逐行生长动画 (每 170ms 长出一行, 清晰可见!)
    (hooks/use-effect
      (fn []
        (when (and (= stage :building) draft)
          (if (< revealed total-tasks)
            (let [timer (js/setTimeout
                          (fn []
                            (set-revealed! (inc revealed))
                            (when-let [el (.-current scroll-ref)]
                              (set! (.-scrollTop el) (.-scrollHeight el))))
                          170)]
              (fn [] (js/clearTimeout timer)))
            (do (set-phase! 4)
                (set-stage! :ready)
                nil))))
      [stage draft revealed total-tasks])
    (let [generate! (fn []
                      (set-error! nil)
                      (set-stage! :thinking)
                      (set-phase! 0)
                      (set-draft! nil)
                      (set-revealed! 0)
                      (let [body (cond-> {:prompt prompt :depth depth}
                                   (not (str/blank? target-end)) (assoc :target_end_date target-end))]
                        (shared/request! :post (str base "/planning/ai-draft") body
                                         (fn [data]
                                           (set-draft! data)
                                           (set-phase! 3)
                                           (set-revealed! 1)
                                           (set-stage! :building))
                                         (fn [msg]
                                           (set-error! msg)
                                           (set-stage! :input)))))
          commit! (fn []
                    (when (and draft (not saving?))
                      (set-saving! true)
                      (set-error! nil)
                      (let [body (cond-> {:version (:version project)
                                          :tasks (:tasks draft)
                                          :dependencies (:dependencies draft)
                                          :source_type "ai_draft"
                                          :reason (str "AI 智能制定计划 (" (:engine draft) ")")}
                                   (not (str/blank? target-end)) (assoc :target_end_date target-end))]
                        (shared/request! :post (str base "/planning/batch-create") body
                                         (fn [res]
                                           (set-saving! false)
                                           (let [r (:result res)]
                                             (antd/success! (str "已写入 " (or (:created_count r) 0) " 条计划节点与 " (or (:dependency_count r) 0) " 条前置依赖")))
                                           (on-saved))
                                         (fn [msg]
                                           (set-saving! false)
                                           (set-error! msg))))))]
      [antd/modal {:title (r/as-element
                            [:span {:style {:display "inline-flex" :alignItems "center" :gap 8}}
                             [:span {:style {:color "#1677ff" :fontSize 16}} "✦"]
                             [:span "AI 智能制定项目计划"]
                             [antd/tag {:color "blue"} (:project_no project)]])
                   :open true
                   :centered true
                   :width 1060
                   :onCancel on-close
                   :footer (r/as-element
                             [:div {:style {:display "flex" :alignItems "center" :justifyContent "space-between" :gap 8}}
                              [:span {:style {:fontSize 12 :color "#64748b"}}
                               "安全护栏：AI 仅生成只读草案，经您核对点击确认后才正式写入项目计划（防环 + 权限校验 + 审计留痕）"]
                              [antd/space {:size 8}
                               [antd/button {:on-click on-close} "关闭"]
                               (when (= stage :building)
                                 [antd/button {:on-click #(do (set-revealed! total-tasks) (set-phase! 4) (set-stage! :ready))}
                                  "立即展开全部"])
                               (when (= stage :ready)
                                 [antd/button {:on-click generate!} "重新生成"])
                               (when (= stage :ready)
                                 [antd/button {:type "primary" :loading saving? :on-click commit!}
                                  (str "确认写入项目计划 (" total-tasks " 条)")])]])
                   :destroyOnHidden true
                   :styles {:body {:maxHeight "72vh" :overflowY "auto" :paddingTop 10}}}
       ;; 项目上下文信息栏
       [:div {:style {:display "flex" :gap 8 :flexWrap "wrap" :marginBottom 12 :alignItems "center"}}
        [antd/tag {:color "default"} (str "项目：" (:name project))]
        [antd/tag {:color "cyan"} (str "PBS 节点 " (count (or (:nodes model) [])) " 个")]
        [antd/tag {:color "purple"} (str "现有任务 " (count (or (:tasks model) [])) " 条")]
        (when (:start_date project)
          [antd/tag {:color "geekblue"} (str "项目计划窗：" (:start_date project) " ~ " (or (:end_date project) "未定"))])]
       (when error [shared/error-panel error nil])
       ;; 输入区
       [:div {:style {:background "#f8fafc" :border "1px solid #e2e8f0" :borderRadius 8 :padding 12 :marginBottom 12}}
        [:div {:style {:display "flex" :gap 6 :flexWrap "wrap" :marginBottom 8 :alignItems "center"}}
         [:span {:style {:fontSize 12 :color "#64748b"}} "快捷场景："]
         (for [p scenario-presets]
           ^{:key (:label p)}
           [antd/button {:size "small" :on-click #(do (set-prompt! (:prompt p)) (set-depth! (:depth p)))}
            (:label p)])]
        [antd/text-area {:rows 2 :value prompt :disabled (= stage :thinking)
                         :placeholder "描述项目交付目标、核心设备单元、是否需要长周期预投或并行加速..."
                         :on-change #(set-prompt! (.. % -target -value))
                         :style {:marginBottom 8}}]
        [:div {:style {:display "flex" :gap 12 :alignItems "center" :flexWrap "wrap"}}
         [:span {:style {:display "inline-flex" :alignItems "center" :gap 6 :fontSize 12 :color "#475569"}}
          "计划深度"
          [antd/select {:value depth :style {:width 95 :height 34 :minHeight 34} :disabled (= stage :thinking)
                        :on-change set-depth!
                        :options [{:value 3 :label "3 级"} {:value 4 :label "4 级"} {:value 5 :label "5 级"}]}]]
         [:span {:style {:display "inline-flex" :alignItems "center" :gap 6 :fontSize 12 :color "#475569"}}
          "目标完工日（可选倒排）"
          [antd/input {:type "date" :value target-end :disabled (= stage :thinking)
                       :on-change #(set-target-end! (.. % -target -value))
                       :style {:width 165 :height 34 :minHeight 34}}]]
         [antd/button {:type "primary" :loading (= stage :thinking) :disabled (or (= stage :thinking) (= stage :building))
                       :style {:marginLeft "auto" :height 34}
                       :on-click generate!}
          (cond (= stage :thinking) "AI 正在拆解规划..."
                (= stage :building) (str "正在生长计划树 " revealed "/" total-tasks "...")
                (= stage :ready) "再次生成"
                :else "✦ 开始 AI 生成计划")]]]
       ;; 实时思考步骤
       (when (not= stage :input)
         [:div {:style {:marginBottom 12 :padding "10px 12px" :background "#f0f7ff" :border "1px solid #bae0ff" :borderRadius 8}}
          [:div {:style {:display "flex" :alignItems "center" :gap 8 :marginBottom 6 :flexWrap "wrap"}}
           [:strong {:style {:fontSize 13 :color "#0958d9"}} "AI 规划推演过程"]
           (when draft
             [antd/tag {:color (if (:fallback draft) "orange" "green")}
              (str "引擎：" (:engine draft) (when (seq (:model draft)) (str " · " (:model draft))))])
           (when (and draft (:fallback draft) (seq (:fallback_reason draft)))
             [:span {:style {:fontSize 11 :color "#d46b08"}} (str "（已自动兜底：" (:fallback_reason draft) "）")])]
          [:div {:style {:display "flex" :gap 12 :flexWrap "wrap"}}
           (for [[idx lbl] (map-indexed vector (or (seq (:thinking_steps draft)) phase-labels))]
             (let [done? (or (= stage :ready) (< idx phase))
                   active? (and (not= stage :ready) (= idx phase))]
               ^{:key idx}
               [:span {:style {:fontSize 12
                               :color (cond done? "#389e0d" active? "#1677ff" :else "#94a3b8")
                               :fontWeight (if active? 600 400)}}
                (cond done? "✓ " active? "◐ " :else "○ ")
                lbl]))]])
       ;; 思考中骨架
       (when (= stage :thinking)
         [:div {:style {:padding "44px 0" :textAlign "center" :color "#64748b"}}
          [antd/spin {:size "large"}]
          [:div {:style {:marginTop 12 :fontSize 13}} "正在结合项目 PBS 结构与大模型能力拆解多级 WBS 计划树..."]])
       ;; 渐进式生长树状预览表
       (when (and draft (seq layout-rows))
         [:div
          [live-counters visible-tasks total-tasks (count (:dependencies draft)) (count visible-deps)]
          (when-let [sp (and (= stage :ready) (:schedule_preview draft))]
            [:div {:style {:display "flex" :gap 10 :flexWrap "wrap" :marginBottom 10 :alignItems "center"}}
             [antd/tag {:color "green"} (str "✓ CPM 试算通过 · 预计开工 " (:start_date sp))]
             [antd/tag {:color "blue"} (str "预计完工 " (:end_date sp))]
             [antd/tag {:color "geekblue"} (str "总工作日 " (:working_days sp) " 天")]
             [antd/tag {:color "red"} (str "关键路径任务 " (:critical_count sp) " 条")]
             [antd/tag {:color "purple"} (str "前置依赖 " (count (:dependencies draft)) " 条（无环）")]])
          [:div {:ref scroll-ref
                 :style {:maxHeight 360 :overflowY "auto" :border "1px solid #e2e8f0" :borderRadius 6 :background "#fff"}}
           [:table {:style {:width "100%" :borderCollapse "collapse" :tableLayout "auto"}}
            [:thead {:style {:position "sticky" :top 0 :background "#f8fafc" :zIndex 2 :borderBottom "1px solid #e2e8f0"}}
             [:tr
              [:th {:style {:padding "8px" :textAlign "left" :fontSize 12 :color "#475569" :width 360}} "名称（逐行渐进生长预览）"]
              [:th {:style {:padding "8px" :textAlign "left" :fontSize 12 :color "#475569" :width 80}} "类型"]
              [:th {:style {:padding "8px" :textAlign "left" :fontSize 12 :color "#475569" :width 155}} "WBS编码"]
              [:th {:style {:padding "8px" :textAlign "center" :fontSize 12 :color "#475569" :width 64}} "工期"]
              [:th {:style {:padding "8px" :textAlign "left" :fontSize 12 :color "#475569" :width 100}} "预计开始"]
              [:th {:style {:padding "8px" :textAlign "left" :fontSize 12 :color "#475569" :width 100}} "预计完成"]]]
            [:tbody
             (let [newest-code (:wbs_code (last visible-tasks))]
               (for [[idx row] (map-indexed vector layout-rows)]
                 ^{:key (or (:wbs_code row) idx)}
                 [preview-row row idx (and (= stage :building) (= newest-code (:wbs_code row)))]))]]]])])))


(defn clone-plan-modal
  "复用标杆项目多级计划树 Modal."
  [{:keys [base project on-close on-saved]}]
  (let [list-res (shared/use-resource "/projects" {:pageNum 1 :pageSize 50} [])
        candidates (filterv #(not= (:project_id %) (:project_id project))
                            (or (get-in list-res [:data :rows]) []))
        [src-id set-src-id!] (hooks/use-state nil)
        [start-date set-start-date!] (hooks/use-state (or (:start_date project) ""))
        [target-end set-target-end!] (hooks/use-state "")
        [reason set-reason!] (hooks/use-state "复用标杆项目多级标准计划")
        [busy? set-busy!] (hooks/use-state false)
        [error set-error!] (hooks/use-state nil)]
    [antd/modal {:title "复用标杆项目计划树"
                 :open true :centered true :width 600
                 :onCancel on-close
                 :confirmLoading busy?
                 :okText "确认复制计划"
                 :cancelText "取消"
                 :onOk (fn []
                         (if (str/blank? (or src-id ""))
                           (set-error! "请先选择一个标杆项目")
                           (do (set-busy! true)
                               (set-error! nil)
                               (let [body (cond-> {:version (:version project)
                                                   :source_project_id src-id
                                                   :reason reason}
                                            (not (str/blank? start-date)) (assoc :start_date start-date)
                                            (not (str/blank? target-end)) (assoc :target_end_date target-end))]
                                 (shared/request! :post (str base "/planning/clone") body
                                                  (fn [res]
                                                    (set-busy! false)
                                                    (let [r (:result res)]
                                                      (antd/success! (str "已复制 " (or (:created_count r) 0) " 条任务与 " (or (:dependency_count r) 0) " 条依赖")))
                                                    (on-saved))
                                                  (fn [msg]
                                                    (set-busy! false)
                                                    (set-error! msg)))))))
                 :destroyOnHidden true}
     [:p {:style {:color "#64748b" :fontSize 13 :marginBottom 14}}
      "完整复制所选标杆项目的 1–5 级 WBS 层级与前置依赖，自动将编码前缀替换为当前项目编号并按开工日平移（或按目标完工日倒排）。"]
     (when error [shared/error-panel error nil])
     [:div {:style {:display "grid" :gap 12}}
      [:div
       [:div {:style {:fontSize 12 :color "#475569" :marginBottom 4}} "选择标杆源项目"]
       [antd/select {:value src-id :style {:width "100%" :height 34} :showSearch true :optionFilterProp "label"
                     :placeholder "选择已制定完整计划的项目"
                     :on-change set-src-id!
                     :options (mapv (fn [p] {:value (:project_id p)
                                             :label (str (:project_no p) " · " (:name p))})
                                    candidates)}]]
      [:div {:style {:display "grid" :gridTemplateColumns "1fr 1fr" :gap 12}}
       [:div
        [:div {:style {:fontSize 12 :color "#475569" :marginBottom 4}} "新计划开始日期"]
        [antd/input {:type "date" :value start-date :on-change #(set-start-date! (.. % -target -value)) :style {:height 34}}]]
       [:div
        [:div {:style {:fontSize 12 :color "#475569" :marginBottom 4}} "目标完工日（可选倒排）"]
        [antd/input {:type "date" :value target-end :on-change #(set-target-end! (.. % -target -value)) :style {:height 34}}]]]
      [:div
       [:div {:style {:fontSize 12 :color "#475569" :marginBottom 4}} "说明"]
       [antd/text-area {:rows 2 :value reason :on-change #(set-reason! (.. % -target -value))}]]]]))
