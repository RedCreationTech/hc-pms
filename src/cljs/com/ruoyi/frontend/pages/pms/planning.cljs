(ns com.ruoyi.frontend.pages.pms.planning
  "项目计划,资源与独立基线审批工作台."
  (:require
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.components.time-format :as time-format]
    [com.ruoyi.frontend.pages.pms.approval :as approval]
    [com.ruoyi.frontend.pages.pms.plan-forms :as forms]
    [com.ruoyi.frontend.pages.pms.plan-ai-studio :as ai-studio]
    [com.ruoyi.frontend.pages.pms.plan-tree :as plan-tree]
    [com.ruoyi.frontend.pages.pms.transition-import-modal :as transition-modal]
    [com.ruoyi.frontend.pages.pms.plan-views :as views]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [com.ruoyi.frontend.pages.pms.widgets :as w]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(defn- remove-dialog
  "确认删除计划关联而不静默改变计划."
  [path title]
  {:title title :path path :method :delete :fields [] :description "确认删除这条计划记录? 此操作将记录在项目审计轨迹中."})


(defn- task-section
  "维护 WBS 分解与执行阶段进度反馈."
  [{:keys [base model options editable? can-feedback? project open!]}]
  [shared/panel "WBS 工作分解" "汇总任务组织层级,任务和里程碑参与排程"
   (when editable? [antd/button {:type "primary" :on-click #(open! (forms/task-dialog base model options nil))} "新建WBS任务"])
   [w/record-table (:tasks model)
    [(w/text-column :wbs_code "WBS编号" 120) (w/text-column :name "任务名称" 200)
     {:title "类型" :dataIndex "task_type" :width 95 :render #(get w/labels % %)}
     {:title "范围覆盖" :key "scope" :width 170
      :render (fn [_ row]
                (r/as-element
                  (if-not (aget row "scope_leaf")
                    [antd/tag {:color "default"} "汇总"]
                    (if (aget row "scope_covered")
                      [:span {:style {:display "inline-flex" :gap 4}}
                       [antd/tag {:color "green"} (str "已覆盖 设计 " (aget row "scope_satisfies_count"))]
                       (when (< 0 (or (aget row "scope_verifies_count") 0))
                         [antd/tag {:color "cyan"} (str "验证 " (aget row "scope_verifies_count"))])]
                      [antd/tag {:color "orange"} "未覆盖"]))))}
     {:title "基线偏差" :key "bvar" :width 180
      :render (fn [_ row]
                (let [st (aget row "baseline_state")
                      fv (aget row "baseline_finish_variance")]
                  (r/as-element
                    (if-not st
                      [antd/tag {:color "default"} "无基线"]
                      [:span {:style {:display "inline-flex" :gap 4}}
                       [antd/tag {:color (case st "behind" "red" "ahead" "green" "added" "orange" "blue")}
                        (get {"behind" "延后" "ahead" "提前" "added" "新增" "on_baseline" "持平"} st st)]
                       (when (and (= "behind" st) (number? fv) (pos? fv))
                         [antd/tag {:color "red"} (str "+" fv " 天")])]))))}
     {:title "节点" :dataIndex "node_id" :width 130 :render #(w/related-label (:nodes model) :node_id :node_code %)}
     {:title "阶段" :dataIndex "stage_code" :width 110 :render shared/display-value}
     (w/text-column :owner_name "责任人" 110) (w/text-column :duration_days "工作日" 95)
     (w/state-column) (w/text-column :percent_complete "进度%" 95)
     {:title "实际开始/完成" :key "actual" :width 190
      :render (fn [_ row] (let [a (aget row "actual_start") b (aget row "actual_end")] (if (or a b) (str (or a "—") " / " (or b "—")) "—")))}
     {:title "来源" :dataIndex "source_type" :width 90 :render #(get {"derived" "模板派生" "template" "模板容器" "meeting_action" "会议行动"} % (or % "手工"))}]
    (fn [task]
      [antd/space
       (when editable? [w/edit-button "编辑" #(open! (forms/task-dialog base model options task))])
       (when editable? [w/edit-button "删除" #(open! (remove-dialog (str base "/tasks/" (:task_id task)) "删除WBS任务"))])
       (when (and can-feedback? (= "execution" (:status project)) (not= "summary" (:task_type task)))
         [w/edit-button "反馈进度" #(open! (forms/feedback-dialog base task))])])]])


(defn- scope-coverage-section
  "按需求 satisfies 追踪链只读派生的范围覆盖性审查汇总, 仅作提示, 不阻断计划编制."
  [{:keys [model]}]
  (let [cov (:scope_coverage model)
        total (or (:total-leaves cov) 0)
        covered (or (:covered-leaves cov) 0)
        uncovered (or (:uncovered-leaves cov) 0)
        pct (or (:coverage-pct cov) 0)
        codes (:uncovered-codes cov)]
    [shared/panel "范围覆盖性审查" "对比非汇总任务与 URS 需求的“设计实现”追踪关系，提示尚未关联需求的工作项"
     [:div {:style {:display "flex" :gap 12 :alignItems "center" :flexWrap "wrap"}}
      [antd/tag {:color "blue"} (str "叶节点 " total)]
      [antd/tag {:color (if (and (pos? total) (zero? uncovered)) "green" "red")} (str "已覆盖 " covered " (" pct "%)")]
      [antd/tag {:color (if (pos? uncovered) "orange" "default")} (str "未覆盖 " uncovered)]
      (when (seq codes)
        [:span {:style {:color "#718096"}} (str "未覆盖 WBS: " (str/join ", " codes))])]]))


(defn- scope-statement-section
  "按已批准章程的范围排除项/验收准则逐条映射到 WBS 叶节点的只读审查, 仅作提示, 不阻断计划编制."
  [{:keys [model]}]
  (let [r (:scope_statement_review model)
        rows (fn [label items mapped-total]
               (when (seq items)
                 [:div {:style {:marginTop 6}}
                  [:span {:style {:color "#4a5568"}} (str label " " mapped-total "/" (count items) ": ")]
                  (for [item items]
                    ^{:key (str label (:statement item))}
                    [antd/tag {:color (if (:mapped item) "green" "orange")}
                     (str (:statement item)
                          (when (:mapped item)
                            (str " → " (str/join "/" (concat (:matched_codes item) (:matched_requirements item))))))])]))]
    [shared/panel "范围排除项与验收准则映射"
     "核对已批准章程中的范围排除项与验收准则是否已落实到 WBS 任务或需求中"
     (if-not (:available r)
       [antd/tag {:color "default"} "章程未声明范围排除项与验收准则"]
       [:div
        [:div {:style {:display "flex" :gap 12 :alignItems "center" :flexWrap "wrap"}}
         [antd/tag {:color "blue"} (str "逐条声明 " (+ (or (:exclusions-total r) 0) (or (:acceptance-total r) 0)))]
         [antd/tag {:color (if (zero? (or (:mapped-total r) 0)) "red" "green")}
          (str "已映射 " (or (:mapped-total r) 0) " (" (or (:mapped-pct r) 0) "%)")]
         [antd/tag {:color "purple"} (str "排除项 " (or (:exclusions-mapped r) 0) "/" (or (:exclusions-total r) 0))]
         [antd/tag {:color "cyan"} (str "验收准则 " (or (:acceptance-mapped r) 0) "/" (or (:acceptance-total r) 0))]]
        (rows "排除项" (:exclusions r) (:exclusions-mapped r))
        (rows "验收准则" (:acceptance_criteria r) (:acceptance-mapped r))])]))


(defn- skill-match-section
  "任务所需技能与承担该任务的人力资源已声明技能的只读匹配, 仅作提示, 不阻断计划编制."
  [{:keys [model]}]
  (let [m (:skill_match model)
        total (or (:total-requirements m) 0)
        matched (or (:matched m) 0)
        pct (or (:coverage-pct m) 0)
        rows (filterv (complement :matched) (:tasks m))]
    [shared/panel "任务技能匹配"
     "核对任务所需技能与已分配人力的技能清单，提示缺配岗位"
     (if-not (:available m)
       [antd/tag {:color "default"} "尚无任务声明所需技能"]
       [:div
        [:div {:style {:display "flex" :gap 12 :alignItems "center" :flexWrap "wrap"}}
         [antd/tag {:color "blue"} (str "技能要求 " total)]
         [antd/tag {:color (if (and (pos? total) (zero? (- total matched))) "green" "orange")}
          (str "已匹配 " matched " (" pct "%)")]
         [antd/tag {:color (if (seq rows) "red" "default")} (str "未匹配 " (or (:unmatched m) 0))]]
        (when (seq rows)
          [:div {:style {:marginTop 6 :display "flex" :gap 8 :flexWrap "wrap"}}
           (for [r rows]
             ^{:key (:task_id r)}
             [antd/tag {:color "red"}
              (str (:wbs_code r) " " (:name r) " 缺: " (str/join ", " (:missing r)))])])])]))


(defn- baseline-variance-section
  "与最新已批准计划基线冻结排程逐任务只读比较的进度偏差汇总, 仅提示偏移, 不门控保存与提交."
  [{:keys [model]}]
  (let [v (:baseline_variance model)
        total (or (:total v) 0)
        on (or (:on-baseline v) 0)
        behind (or (:behind v) 0)
        ahead (or (:ahead v) 0)
        added (or (:added v) 0)
        worst (or (:worst-finish-slip v) 0)]
    [shared/panel "基线进度偏差" "对比最新已批准基线与当前排程的计划完工日，自动标记延后、提前与新增任务"
     (if-not (:available v)
       [antd/tag {:color "default"} "尚无已批准计划基线"]
       [:div {:style {:display "flex" :gap 12 :alignItems "center" :flexWrap "wrap"}}
        [antd/tag {:color "blue"} (str "任务 " total)]
        [antd/tag {:color "green"} (str "持平 " on)]
        [antd/tag {:color (if (pos? behind) "red" "default")} (str "延后 " behind)]
        [antd/tag {:color (if (pos? ahead) "cyan" "default")} (str "提前 " ahead)]
        [antd/tag {:color (if (pos? added) "orange" "default")} (str "新增 " added)]
        [antd/tag {:color (if (pos? worst) "red" "default")} (str "最大完成延后 " worst " 天")]
        (when-let [rev (:baseline_revision v)]
          [:span {:style {:color "#718096"}} (str "基线修订 " rev)])])]))


(defn- dependency-section
  "展示四类任务依赖与工作日间隔."
  [{:keys [base model editable? open!]}]
  [shared/panel "任务依赖" "支持 FS / SS / FF / SF,循环关系由服务器拒绝"
   (when editable? [antd/button {:on-click #(open! (forms/dependency-dialog base model))} "添加任务依赖"])
   [w/record-table (:dependencies model)
    [{:title "前置任务" :dataIndex "predecessor_id" :render #(w/related-label (:tasks model) :task_id :name %)}
     {:title "后续任务" :dataIndex "successor_id" :render #(w/related-label (:tasks model) :task_id :name %)}
     (w/text-column :dependency_type "依赖关系") (w/text-column :lag_days "间隔工作日")]
    (when editable? (fn [row] [w/edit-button "移除" #(open! (remove-dialog (str base "/dependencies/" (:dependency_id row)) "移除任务依赖"))]))]])


(defn- resource-section
  "维护资源容量,日历例外与每日任务分配."
  [{:keys [base model options editable? open!]}]
  [shared/panel "项目资源" "人员和设备共用可用容量规则"
   (when editable? [antd/button {:on-click #(open! (forms/resource-dialog base options nil))} "新增项目资源"])
   [w/record-table (:resources model)
    [(w/text-column :name "资源名称") {:title "类型" :dataIndex "resource_type" :render #(get w/labels % %)}
     (w/text-column :daily_capacity "每日可用工时")]
    (when editable?
      (fn [resource]
        [antd/space
         [w/edit-button "编辑" #(open! (forms/resource-dialog base options resource))]
         [w/edit-button "日历例外" #(open! (forms/capacity-dialog base resource))]
         [w/edit-button "删除" #(open! (remove-dialog (str base "/resources/" (:resource_id resource)) "删除项目资源"))]]))]])


(defn- allocation-section
  "展示资源任务分配并允许移除关联."
  [{:keys [base model editable? open!]}]
  [shared/panel "任务资源分配" "任务每日计划负荷用于资源超载计算"
   (when editable? [antd/button {:on-click #(open! (forms/allocation-dialog base model))} "分配任务资源"])
   [w/record-table (:allocations model)
    [{:title "任务" :dataIndex "task_id" :render #(w/related-label (:tasks model) :task_id :name %)}
     {:title "资源" :dataIndex "resource_id" :render #(w/related-label (:resources model) :resource_id :name %)}
     (w/text-column :hours_per_day "每日计划工时")]
    (when editable? (fn [row] [w/edit-button "移除" #(open! (remove-dialog (str base "/allocations/" (:allocation_id row)) "移除资源分配"))]))]])


(defn- calendar-section
  "显示项目工作日历以及容量例外."
  [{:keys [base model editable? open!]}]
  (let [calendar (:calendar model)]
    [shared/panel "项目工作日历" "CPM 计算跳过休息日,优先应用调休工作日"
     (when editable? [antd/button {:on-click #(open! (forms/calendar-dialog base calendar))} "编辑工作日历"])
     [:div {:style {:display "flex" :gap 12 :flexWrap "wrap" :marginBottom 16}}
      [antd/tag (str "每周工作日: " (clojure.string/join ", " (:working_days calendar)))]
      [antd/tag (str "每日 " (:hours_per_day calendar) " 小时")]
      [antd/tag (str "休息日 " (count (:holidays calendar)) " 天")]
      [antd/tag (str "调休 " (count (:extra_workdays calendar)) " 天")]]
     [w/record-table (:capacities model)
      [{:title "资源" :dataIndex "resource_id" :render #(w/related-label (:resources model) :resource_id :name %)}
       (w/text-column :date "例外日期") (w/text-column :capacity_hours "当日可用工时")] nil]]))


(defn- submit-dialog
  "执行期基线修订必须关联已独立批准的变更."
  [base model project]
  {:title "提交计划审批" :path (str base "/planning/submit")
   :fields (cond-> [{:key :comment :label "提交说明" :type :textarea}]
             (= "execution" (:status project))
             (conj {:key :change_id :label "已批准变更" :type :select :required? true
                    :options (w/options (:approved_changes model) :id :title)
                    :hint "执行期调整须先完成独立变更评审,再形成新计划基线."}))})


(defn- baseline-section
  "展示不可变基线并要求提交者以外的审批人决策 (已发布 \"计划基线\" 审批策略时按策略逐级审批)."
  [{:keys [base model project editable? can-approve? open! compare!]}]
  (let [{:keys [flows]} (approval/use-project-flows (str "/projects/" (:project_id project)) "plan-baseline"
                                                    (hash (map (juxt :baseline_id :status) (:baselines model))))
        chained (approval/pending-ids flows)]
    [shared/panel "计划提交与基线" "提交时冻结当前计划,独立审批后成为正式基线"
     (when (and editable? (contains? #{"planning" "execution"} (:status project)))
       [antd/button {:type "primary" :on-click #(open! (submit-dialog base model project))} "提交计划审批"])
     [w/record-table (:baselines model)
      [(w/text-column :plan_revision "计划修订") (w/state-column) (w/text-column :submitted_name "提交人")
       {:title "提交时间" :dataIndex "submitted_at" :width 170 :render #(shared/display-value (time-format/fmt-time %))} (w/text-column :reviewed_name "审批人") (w/text-column :review_comment "审批意见")]
      (fn [baseline]
        [antd/space
         [w/edit-button "查看差异" #(compare! baseline)]
         (when (and can-approve? (= "submitted" (:status baseline)) (not (contains? chained (:baseline_id baseline)))
                    (not= (:current_user_id model) (:submitted_by baseline)))
           [:<>
            [w/edit-button "批准" #(open! (forms/approval-dialog base baseline "approved"))]
            [w/edit-button "驳回" #(open! (forms/approval-dialog base baseline "rejected"))]])])]
     [approval/latest-flow-panel flows "计划基线审批进度"]]))


(defn- feedback-section
  "保留每次实际执行反馈及责任人."
  [{:keys [model]}]
  [shared/panel "执行反馈记录" "工时单在费用页签单独申报和审批" nil
   [w/record-table (:feedback model)
    [{:title "任务" :dataIndex "task_id" :render #(w/related-label (:tasks model) :task_id :name %)}
     (w/text-column :user_name "反馈人") (w/state-column) (w/text-column :percent_complete "进度%")
     (w/text-column :remaining_days "剩余天数") (w/text-column :actual_start "实际开始") (w/text-column :actual_end "实际完成")
     (w/text-column :comment "说明") {:title "时间" :dataIndex "created_at" :width 170 :render #(shared/display-value (time-format/fmt-time %))}] nil]])


(defn- rollup-tab
  "进度汇总 + 挣值预测 + 主子冲突 + 绩效偏差纠正措施 + 趋势快照 + 重排记录 (增量6)."
  [{:keys [base model editable? can-feedback? project open! options]}]
  (let [actions [antd/space {:wrap true}
                 (when (and editable? (seq (:stages model)))
                   [antd/button {:size "small" :on-click #(open! (forms/derive-dialog base))} "派生主/子/单机计划"])
                 (when (and editable? (seq (:stages model)))
                   [antd/button {:size "small" :on-click #(open! (forms/stage-weights-dialog base (:stages model)))} "覆盖阶段权重"])
                 (when (and can-feedback? (= "execution" (:status project)))
                   [antd/button {:size "small" :on-click #(open! (forms/snapshot-dialog base))} "生成进度快照"])]
        node-action (when editable?
                      (fn [node]
                        (when (not= "main" (:node_type node))
                          [w/edit-button "重排" #(open! (forms/reschedule-dialog base node))])))
        register-variance (when editable?
                            (fn [row] [w/edit-button "登记纠正措施" #(open! (forms/variance-action-dialog base options row))]))]
    [:div {:style {:display "grid" :gap 20}}
     [views/progress-rollup model actions node-action]
     [views/conflicts-panel model]
     [views/earned-value-panel model]
     [views/variance-closure-panel model]
     [views/variance-panel model register-variance]
     [views/history-panel model]
     [views/reschedules-panel model]]))


(defn- planning-content
  "按计划编制,资源,基线和反馈组织工作台."
  [context]
  (let [model (:model context)]
    [:div
     [:div {:style {:display "flex" :gap 12 :alignItems "center" :marginBottom 16}}
      [:strong (str "计划修订 " (:plan_revision model))] [w/badge (:plan_status model)]
      (when (= "submitted" (:plan_status model)) [:span {:style {:color "#718096"}} "计划已冻结,等待独立审批."])
      (when (seq (:plan_conflicts model)) [antd/tag {:color "red"} (str "主子约束冲突 " (count (:plan_conflicts model)))])
      (when-let [spi (get-in model [:earned_value :spi])] [antd/tag {:color (if (< spi 0.9) "red" "blue")} (str "SPI " spi)])]
     [antd/tabs {:items
                 [{:key "wbs" :label "WBS与排程" :children (r/as-element [:div {:style {:display "grid" :gap 20}}
                                                                       [plan-tree/wbs-tree-section (assoc-in context [:project :on-refresh] (:on-change context))] [dependency-section context] [views/gantt model]
                                                                       [baseline-variance-section context] [scope-coverage-section context] [skill-match-section context] [scope-statement-section context]])}
                  {:key "resources" :label "资源与日历" :children (r/as-element [:div {:style {:display "grid" :gap 20}}
                                                                            [resource-section context] [allocation-section context]
                                                                            [calendar-section context] [views/allocation-coverage model] [views/critical-path-staffing model] [views/schedule-sensitivity model] [views/schedule-tightness model] [views/schedule-connectivity model] [views/dependency-type-mix model] [views/duration-granularity model] [views/wbs-hierarchy model] [views/resource-load-leveling model] [views/capacity-utilization model] [views/resource-type-mix model] [views/overloads model]])}
                  {:key "rollup" :label "进度汇总" :children (r/as-element [rollup-tab context])}
                  {:key "baselines" :label "审批与基线" :children (r/as-element [baseline-section context])}
                  {:key "feedback" :label "执行反馈" :children (r/as-element [feedback-section context])}]}]]))


(defn planning-workspace
  "加载计划读模型并统一携带当前项目版本写入."
  [project revision options changed!]
  (let [base (str "/projects/" (:project_id project))
        resource (shared/use-resource (str base "/planning") {} [revision])
        [dialog set-dialog!] (hooks/use-state nil)
        [comparing set-comparing!] (hooks/use-state nil)
        [ai-open? set-ai-open!] (hooks/use-state false)
        [clone-open? set-clone-open!] (hooks/use-state false)
        [transition-tab set-transition-tab!] (hooks/use-state nil)
        can-edit? (shared/use-permission "pms:project:edit")
        can-delivery-edit? (shared/use-permission "pms:delivery:edit")
        can-finance-edit? (shared/use-permission "pms:finance:edit")
        can-approve? (and (shared/use-permission "pms:plan:approve") (not (contains? #{"closed" "cancelled" "paused"} (:status project))))
        plan-open? (and (not (contains? #{"closed" "cancelled" "paused" "closing"} (:status project)))
                        (not= "submitted" (get-in resource [:data :plan_status])))
        subplans-data (get-in resource [:data :subplans])
        tasks-data (get-in resource [:data :tasks])
        has-subplan-manage? (boolean (some :can_manage subplans-data))
        managed-sp-ids (set (keep #(when (:can_manage %) (:task_id %)) subplans-data))
        has-wo-subplan? (boolean
                          (and (seq managed-sp-ids)
                               (let [by-id (into {} (map (juxt :task_id identity) tasks-data))
                                     in-managed? (fn [t]
                                                   (loop [cur t depth 0]
                                                     (cond
                                                       (or (nil? cur) (> depth 20)) false
                                                       (contains? managed-sp-ids (:task_id cur)) true
                                                       :else (recur (get by-id (:parent_id cur)) (inc depth)))))]
                                 (some #(and (= "erp_wo_receipt" (:data_source_mode %))
                                             (in-managed? %))
                                       tasks-data))))
        allowed-import-tabs (cond-> []
                              (or can-edit? can-delivery-edit?) (conj "kitting")
                              (or can-edit? can-delivery-edit? has-wo-subplan?) (conj "work-orders")
                              (or can-edit? can-finance-edit?) (conj "expenses"))
        editable? (and can-edit? plan-open?)
        can-feedback? (or can-edit? has-subplan-manage?
                          (boolean (some :can_feedback tasks-data)))
        context {:base base :model (:data resource) :project project :options options :editable? editable?
                 :plan-open? plan-open? :has-subplan-manage? has-subplan-manage?
                 :allowed-import-tabs allowed-import-tabs
                 :can-approve? can-approve? :can-feedback? can-feedback? :open! set-dialog! :compare! set-comparing!
                 :open-ai! #(set-ai-open! true) :open-clone! #(set-clone-open! true)
                 :open-transition! (when (and plan-open? (seq allowed-import-tabs))
                                     #(set-transition-tab! (if (some #{%} allowed-import-tabs) % (first allowed-import-tabs))))}]
    [:div
     [w/resource-view resource (fn [_] [planning-content context])]
     (when dialog [w/mutation-dialog (merge dialog {:project project :on-close #(set-dialog! nil)
                                                    :on-saved (fn [_] (set-dialog! nil) (changed!))})])
     (when comparing [views/baseline-diff base comparing #(set-comparing! nil)])
     (when ai-open? [ai-studio/ai-plan-modal {:base base :project project :model (:data resource)
                                              :on-close #(set-ai-open! false)
                                              :on-saved (fn [] (set-ai-open! false) (changed!))}])
     (when clone-open? [ai-studio/clone-plan-modal {:base base :project project
                                                    :on-close #(set-clone-open! false)
                                                    :on-saved (fn [] (set-clone-open! false) (changed!))}])
     (when (and transition-tab (seq allowed-import-tabs))
       [transition-modal/transition-import-modal
        {:base base :project project :initial-tab transition-tab
         :allowed-tabs allowed-import-tabs
         :on-close #(set-transition-tab! nil)
         :on-saved (fn [_] (changed!))}])]))
