(ns com.ruoyi.frontend.pages.pms.todo
  "统一任务中心 / 我的待办 (PPT P15 四分类 Tab): 项目任务 / 流程与审批 / 升级与行动项 / 全部待办."
  (:require
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.api :as api]
    [com.ruoyi.frontend.pages.pms.approval :as approval]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [com.ruoyi.frontend.pages.pms.widgets :as w]
    [re-frame.core :as rf]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def tab-label->key
  {"项目概况" "overview" "计划与执行" "planning" "PBS全景看板" "pbs" "售前资料交接" "presales"
   "取消申请" "cancellation" "需求与治理" "governance" "工程交付" "delivery"
   "过程看板" "process" "实际工时" "time" "项目费用" "finance"
   "接口运维" "integration" "结项与移交" "closure"})


(defn open-project!
  ([project-id] (open-project! project-id nil))
  ([project-id tab]
   (let [tab-key (get tab-label->key tab tab)]
     (rf/dispatch [:navigate :pms-project (cond-> {:id project-id}
                                           (seq tab-key) (assoc :tab tab-key))]))))


(defn countdown-tag
  [days overdue]
  (cond (nil? days) [:span {:style {:color "#98a2b3"}} "无到期日"]
        overdue [antd/tag {:color "red"} (str "已逾期 " (- days) " 天")]
        (<= days 3) [antd/tag {:color "gold"} (str "剩 " days " 天临期")]
        :else [antd/tag {:color "blue"} (str "剩 " days " 天")]))


(defn- item-table
  [rows]
  [w/record-table rows
   [{:title "项目" :dataIndex "project_name" :width 220
     :render (fn [v row] (r/as-element [antd/button {:type "link" :style {:padding 0} :on-click #(open-project! (aget row "project_id") (aget row "tab"))} v]))}
    (w/text-column :project_no "项目编号") {:title "事项" :dataIndex "label" :width 130 :render shared/display-value}
    (w/text-column :title "内容") (w/text-column :code "编号") (w/text-column :tab "所在页签")
    (w/text-column :due_date "到期日")
    {:title "倒计时" :key "countdown" :width 140 :render (fn [_ row] (r/as-element [countdown-tag (aget row "days") (true? (aget row "overdue"))]))}
    (w/state-column)]
   nil])


(defn- approval-table
  [rows on-decide]
  [w/record-table rows
   [{:title "项目" :dataIndex "project_name" :width 200
     :render (fn [v row] (r/as-element [antd/button {:type "link" :style {:padding 0} :on-click #(open-project! (aget row "project_id"))} v]))}
    (w/text-column :type_label "类型") (w/text-column :level_name "审批级别") (w/text-column :title "内容")
    (w/text-column :submitted_by_name "提交人") (w/text-column :amount "金额")]
   (fn [row] [antd/button {:type "primary" :size "small" :on-click #(on-decide row)} "审批"])])


(defn- office-todo
  []
  (let [[rows set-rows!] (hooks/use-state nil)]
    (hooks/use-effect
      (fn []
        (api/bpm-list-todo #(set-rows! (vec (get-in % [:data :rows] []))) (fn [_] (set-rows! [])))
        js/undefined)
      [])
    [shared/panel "办公流程待办" "请假, 报销与自定义表单流程的待办任务, 在办公 \"我的待办\" 中审批"
     [antd/button {:on-click #(rf/dispatch [:navigate :bpm-todo])} "前往办公待办"]
     (if (empty? rows)
       [:span {:style {:color "#98a2b3"}} (if (nil? rows) "加载中..." "暂无办公流程待办")]
       [w/record-table rows
        [(w/text-column :instance-name "流程") (w/text-column :name "当前节点") (w/text-column :bill-code "单号")]
        nil])]))


(defn- summary-cards
  [summary]
  (let [item-tag (fn [color label cnt]
                   [antd/tag {:color (if (pos? cnt) color "default") :style {:fontSize 13.5 :padding "4px 10px"}}
                    (str label " " cnt)])]
    [antd/space {:wrap true :style {:marginBottom 14}}
     (item-tag "geekblue" "项目任务" (:owned summary 0))
     (item-tag "volcano" "系统提醒" (:reminders summary 0))
     (item-tag "magenta" "逐级审批" (:approvals summary 0))
     (item-tag "blue" "待我审批" (:reviews summary 0))
     (item-tag "purple" "升级确认" (:escalations summary 0))
     (item-tag "red" "已逾期" (:overdue summary 0))
     (item-tag "gold" "3天内临期" (:due_soon summary 0))]))


(defn todo-page
  []
  (let [resource (shared/use-resource "/todo" {} [])
        [deciding set-deciding!] (hooks/use-state nil)]
    [:div {:style {:padding 24}}
     [shared/page-heading "PROJECT MANAGEMENT" "统一任务中心 / 我的待办"
      "按项目任务、流程与审批、升级与行动项、全部待办四大分类汇总（本地提醒，实时权限过滤）"
      [antd/button {:on-click #((:refresh! resource))} "刷新"]]
     [w/resource-view resource
      (fn [data]
        (let [s (:summary data)
              n-task (+ (:owned s 0) (:reminders s 0))
              n-flow (+ (:approvals s 0) (:reviews s 0))
              n-esc (:escalations s 0)
              n-all (+ n-task n-flow n-esc)]
          [:div {:style {:display "grid" :gap 12}}
           [summary-cards s]
           [antd/tabs
            {:items
             [{:key "tasks" :label (str "项目任务 (" n-task ")")
               :children (r/as-element [:div {:style {:display "grid" :gap 16}}
                                        [shared/panel "我负责的事项" "未关闭的问题/行动/风险复审，待完成的交底与现场任务" nil
                                         [item-table (:owned data)]]
                                        [shared/panel "系统提醒" "每日扫描登记的逾期任务/问题/行动/交底/现场任务" nil
                                         [item-table (:reminders data)]]])}
              {:key "flows" :label (str "流程与审批 (" n-flow ")")
               :children (r/as-element [:div {:style {:display "grid" :gap 16}}
                                        [shared/panel "逐级审批" "按审批策略配置的多级审批中轮到我处理的级别" nil
                                         [approval-table (:approvals data) set-deciding!]]
                                        [shared/panel "待我审批" "章程/变更/文档发布/Gate/交付/费用/基线等独立审批" nil
                                         [item-table (:reviews data)]]
                                        [office-todo]])}
              {:key "esc" :label (str "升级与行动项 (" n-esc ")")
               :children (r/as-element [shared/panel "待我确认升级" "超阈值风险与阻断/逾期追溯升级问题，须独立质量审批人确认" nil
                                        [item-table (:escalations data)]])}
              {:key "all" :label (str "全部待办 (" n-all ")")
               :children (r/as-element [:div {:style {:display "grid" :gap 16}}
                                        [shared/panel "逐级审批" nil nil [approval-table (:approvals data) set-deciding!]]
                                        [shared/panel "待我审批" nil nil [item-table (:reviews data)]]
                                        [shared/panel "升级确认" nil nil [item-table (:escalations data)]]
                                        [shared/panel "我负责与系统提醒" nil nil [item-table (concat (:owned data) (:reminders data))]]])}]}]]))]
     (when deciding
       [approval/decide-dialog {:item deciding :on-close #(set-deciding! nil)
                                :on-saved (fn [_] (set-deciding! nil) ((:refresh! resource)))}])]))
