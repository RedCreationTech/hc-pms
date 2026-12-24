(ns com.ruoyi.frontend.pages.pms.single-overview
  "单项目执行效能总览 (PPT P60): 计划统计堆叠柱图 + 成员任务堆叠柱图 + 成员工时对比柱图 + 6 KPI 卡 + 明细表."
  (:require
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.ai.ai-chart :as ai-chart]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def ^:private ps-meta
  {"done" ["已完成" "green"]
   "overdue_done" ["逾期完成" "cyan"]
   "overdue_incomplete" ["逾期未完成" "red"]
   "due_today" ["今日到期" "orange"]
   "normal" ["正常进行" "blue"]
   "not_started" ["未开始" "default"]
   "cancelled" ["已取消" "default"]})


(defn- kpi-tile
  [label val color]
  [:div {:style {:padding "12px 16px" :borderRadius 10 :border "1px solid #e2e8f0" :background "#fff"}}
   [:div {:style {:fontSize 12 :color "#64748b"}} label]
   [:div {:style {:fontSize 26 :fontWeight 700 :color (or color "#0f172a") :marginTop 2 :fontVariantNumeric "tabular-nums"}}
    (or val 0)]])


(defn single-project-overview
  [project-id revision]
  (let [res (shared/use-resource (str "/projects/" project-id "/overview") {} [project-id revision])
        [ps-filter set-ps-filter!] (hooks/use-state "all")]
    (cond
      (nil? project-id) [shared/empty-state "请先选择一个项目查看单项目执行效能总览" nil]
      (:error res) [shared/error-panel (:error res) (:refresh! res)]
      (and (:loading? res) (nil? (:data res))) [antd/spin]
      :else
      (let [data (:data res)
            s (:summary data)
            wp (or (:weekly_plan data) [])
            mt (or (:by_member_tasks data) [])
            mh (or (:by_member_hours data) [])
            plan-chart {:type "stacked-bar"
                        :title "计划统计（按月度 / 阶段）"
                        :subtitle "已完成 / 未完成 / 逾期未完成分布"
                        :categories (mapv :label wp)
                        :series [{:name "已完成" :color "#22c55e" :data (mapv :done wp)}
                                 {:name "未完成" :color "#f59e0b" :data (mapv :incomplete wp)}
                                 {:name "逾期" :color "#ef4444" :data (mapv :overdue wp)}]}
            member-chart {:type "stacked-bar"
                          :title "成员任务完成情况"
                          :subtitle "正常进行 / 已完成 / 逾期未完成 / 今日到期"
                          :categories (mapv :name mt)
                          :series [{:name "已完成" :color "#22c55e" :data (mapv :done mt)}
                                   {:name "正常进行" :color "#3b82f6" :data (mapv :normal mt)}
                                   {:name "今日到期" :color "#f59e0b" :data (mapv :due_today mt)}
                                   {:name "逾期未完成" :color "#ef4444" :data (mapv :overdue mt)}]}
            hours-chart {:type "grouped-bar"
                         :title "成员工时统计 (h)"
                         :subtitle "计划工时（8h/人日） vs 实际报工工时"
                         :unit "h"
                         :categories (mapv :name mh)
                         :series [{:name "计划工时" :color "#2563eb" :data (mapv :planned_hours mh)}
                                  {:name "实际工时" :color "#60a5fa" :data (mapv :actual_hours mh)}]}
            shown-tasks (filterv #(or (= ps-filter "all") (= ps-filter (:progress_status %)))
                                 (or (:tasks data) []))]
        [:div {:style {:display "grid" :gap 16}}
         [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(330px, 1fr))" :gap 14}}
          [ai-chart/render-chart-block (js/JSON.stringify (clj->js plan-chart))]
          [ai-chart/render-chart-block (js/JSON.stringify (clj->js member-chart))]
          [ai-chart/render-chart-block (js/JSON.stringify (clj->js hours-chart))]]
         [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(140px, 1fr))" :gap 12}}
          [kpi-tile "任务总数" (:total s) nil]
          [kpi-tile "未完成" (:incomplete s) "#d97706"]
          [kpi-tile "逾期未完成" (:overdue_incomplete s) (when (pos? (:overdue_incomplete s 0)) "#cf1322")]
          [kpi-tile "未开始" (:not_started s) "#64748b"]
          [kpi-tile "今日到期" (:due_today s) "#ea580c"]
          [kpi-tile "逾期完成" (:overdue_done s) "#0891b2"]]
         [shared/panel "任务进展明细" "按任务进度状态筛选追踪责任人与完成率" nil
          [:div {:style {:marginBottom 12}}
           [antd/segmented {:size "small" :value ps-filter :onChange set-ps-filter!
                            :options [{:value "all" :label "全部"}
                                      {:value "overdue_incomplete" :label "逾期未完成"}
                                      {:value "due_today" :label "今日到期"}
                                      {:value "normal" :label "正常进行"}
                                      {:value "not_started" :label "未开始"}
                                      {:value "done" :label "已完成"}]}]]
          [antd/table {:rowKey "task_id" :size "small" :pagination {:pageSize 12}
                       :dataSource (clj->js shown-tasks)
                       :columns (clj->js
                                  [{:title "任务名称" :dataIndex "name"}
                                   {:title "编码" :dataIndex "wbs_code" :width 175}
                                   {:title "进度状态" :dataIndex "progress_status" :width 115
                                    :render (fn [v]
                                              (let [[lbl col] (get ps-meta v [v "default"])]
                                                (r/as-element [antd/tag {:color col} lbl])))}
                                   {:title "执行人" :dataIndex "owner_label" :width 130}
                                   {:title "计划完成" :dataIndex "planned_end" :width 120 :render shared/display-value}
                                   {:title "工期(天)" :dataIndex "duration_days" :width 90}
                                   {:title "实际进度" :dataIndex "percent_complete" :width 170
                                    :render (fn [v] (r/as-element [antd/progress {:percent (or v 0) :size "small" :style {:marginBottom 0}}]))}])}]]]))))
