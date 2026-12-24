(ns com.ruoyi.frontend.pages.pms.dashboard
  "项目驾驶舱 (PPT P60): 生命周期环形图 + 风险问题柱状图 + 实时项目进度卡片流 + 最近项目."
  (:require
    ["@ant-design/icons" :refer [ArrowRightOutlined ReloadOutlined]]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.ai.ai-chart :as ai-chart]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [re-frame.core :as rf]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def metrics
  [{:key :total :label "项目总数" :caption "当前权限范围内的全部项目" :number "01"}
   {:key :active :label "进行中" :caption "已立项及正在推进的项目" :number "02"}
   {:key :overdue :label "已逾期" :caption "超过计划完成日期的未关闭项目" :number "03"}
   {:key :draft :label "待立项" :caption "仍处于草稿阶段的项目" :number "04"}])


(def ^:private status-names
  {"draft" "草稿" "initiated" "已立项" "planning" "计划中" "execution" "执行中"
   "paused" "已暂停" "closing" "收尾中" "closed" "已关闭" "cancelled" "已取消"})


(defn- metric-card
  [metric data loading?]
  (let [colors (shared/use-colors)
        overdue? (and (= :overdue (:key metric)) (pos? (get data :overdue 0)))]
    [:div {:style {:padding "20px 22px" :borderRadius 10 :background (:bg colors)
                   :border (str "1px solid " (:border colors)) :position "relative"}}
     [:div {:style {:display "flex" :justifyContent "space-between" :color (:muted colors)}}
      [:span {:style {:fontWeight 550}} (:label metric)]
      [:span {:style {:fontFamily "ui-monospace, SFMono-Regular, monospace" :fontSize 11}} (:number metric)]]
     [:div {:style {:fontSize 38 :fontWeight 650 :letterSpacing -1.5 :lineHeight 1.4 :margin "6px 0"
                    :fontVariantNumeric "tabular-nums" :color (if overdue? (:danger colors) (:text colors))}}
      (if loading? "—" (get data (:key metric) "—"))]
     [:div {:style {:fontSize 12 :color (:muted colors)}} (:caption metric)]]))


(defn- visual-trio
  [portfolio-data]
  (let [projects (vec (or (:projects portfolio-data) []))
        by-status (frequencies (map :status projects))
        donut-spec {:type "donut"
                    :title "项目生命周期状态分布"
                    :subtitle (str "授权范围合计 " (count projects) " 个项目")
                    :data (mapv (fn [[k n]] {:label (get status-names k k) :value n})
                                (sort-by second > by-status))}
        risk-spec {:type "grouped-bar"
                   :title "活跃项目问题 / 风险 / 缺件对比"
                   :subtitle "按未闭环事项实时聚合"
                   :categories (mapv #(or (:project_no %) (:name %)) (take 6 projects))
                   :series [{:name "未闭环问题" :color "#f59e0b" :data (mapv #(or (:open_issues %) 0) (take 6 projects))}
                            {:name "阻断问题" :color "#ef4444" :data (mapv #(or (:blocker_issues %) 0) (take 6 projects))}
                            {:name "在跟踪风险" :color "#6366f1" :data (mapv #(or (:open_risks %) 0) (take 6 projects))}]}]
    (when (seq projects)
      [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(310px, 1fr))" :gap 16 :marginBottom 22}}
       [ai-chart/render-chart-block (js/JSON.stringify (clj->js donut-spec))]
       [ai-chart/render-chart-block (js/JSON.stringify (clj->js risk-spec))]
       [:div {:style {:margin "10px 0" :padding "14px 16px" :borderRadius 10 :border "1px solid #e2e8f0" :background "#fff"}}
        [:div {:style {:fontWeight 650 :fontSize 13.5 :marginBottom 10}} "重点项目实时进度"]
        [:div {:style {:display "grid" :gap 10 :maxHeight 245 :overflowY "auto"}}
         (for [p (take 6 projects)]
           ^{:key (:project_id p)}
           [:div {:style {:padding "8px 10px" :borderRadius 8 :background "#f8fafc" :border "1px solid #f1f5f9"}}
            [:div {:style {:display "flex" :justifyContent "space-between" :alignItems "center" :gap 6 :marginBottom 4}}
             [antd/button {:type "link" :size "small" :style {:padding 0 :fontWeight 600 :fontSize 12.5 :height "auto"}
                           :on-click #(rf/dispatch [:navigate :pms-project {:id (:project_id p)}])}
              (:name p)]
             [shared/status-tag (:status p)]]
            [:div {:style {:display "flex" :alignItems "center" :gap 8 :fontSize 11.5 :color "#64748b"}}
             [:span {:style {:fontFamily "monospace"}} (:project_no p)]
             [:div {:style {:flex 1}}
              [antd/progress {:percent (or (:overall_percent p) 0) :size "small" :style {:marginBottom 0}}]]]])]]])))


(defn- recent-projects
  [revision]
  (let [{:keys [data loading? error refresh!]} (shared/use-resource "/projects" {:page 1 :size 6} [revision])
        can-query? (shared/use-permission "pms:project:query")]
    [shared/panel "最近项目" "从项目出发,继续你的工作"
     [antd/button {:type "link" :on-click #(rf/dispatch [:navigate :pms-project])} "查看全部 →"]
     (when error [shared/error-panel error refresh!])
     [antd/table {:rowKey "project_id" :dataSource (clj->js (:rows data [])) :loading loading?
                  :pagination false :size "middle" :scroll {:x 600}
                  :locale {:emptyText (r/as-element [shared/empty-state "暂无项目,前往项目中心创建第一个项目" nil])}
                  :columns
                  (clj->js
                    [{:title "项目名称" :dataIndex "name"
                      :render (fn [name ^js record]
                                (if can-query?
                                  (r/as-element [antd/button {:type "link" :style {:padding 0 :fontWeight 550}
                                                              :on-click #(rf/dispatch [:navigate :pms-project {:id (.-project_id record)}])}
                                                 name])
                                  name))}
                     {:title "项目经理" :dataIndex "manager_name" :width 120 :render shared/display-value}
                     {:title "状态" :dataIndex "status" :width 120 :render #(r/as-element [shared/status-tag %])}
                     {:title "计划完成" :dataIndex "end_date" :width 140 :render shared/display-value}
                     {:title "客户交期" :dataIndex "customer_delivery_date" :width 140 :render shared/display-value}])}]]))


(defn- workflow-note
  []
  (let [colors (shared/use-colors)]
    [:aside {:style {:padding "20px 24px" :borderRadius 10 :background (:soft colors)
                     :border (str "1px solid " (:border colors)) :marginTop 20}}
     [:div {:style {:display "flex" :alignItems "center" :gap 12 :marginBottom 8}}
      [:span {:style {:width 4 :height 18 :background (:primary colors) :borderRadius 2}}]
      [:strong "从清晰的项目起点,走向可追踪的交付"]]
     [:p {:style {:margin "0 0 12px" :fontSize 13 :lineHeight 1.8 :color (:muted colors)}}
      "支持从模板派生、标杆复用或 AI 渐进式制定 5 级 WBS 计划, 经独立审批基线后进入 PBS 全景跟踪与四算闭环."]
     [:div {:style {:display "flex" :gap 10 :alignItems "center" :flexWrap "wrap"}}
      [antd/tag "01 创建草稿"] [:span "→"] [antd/tag {:color "blue"} "02 项目立项"]
      [:span "→"] [antd/tag {:color "cyan"} "03 计划基线"]
      [:span "→"] [antd/tag {:color "green"} "04 PBS执行与四算"]]]))


(defn- dashboard-workspace
  []
  (let [colors (shared/use-colors)
        [revision set-revision!] (hooks/use-state 0)
        {:keys [data loading? error refresh!]} (shared/use-resource "/dashboard" {} [revision])
        can-list? (shared/use-permission "pms:project:list")
        portfolio-res (shared/use-resource (when can-list? "/portfolio") {} [revision])]
    [:main {:style {:padding "26px 28px" :color (:text colors) :maxWidth 1800 :margin "0 auto"}}
     [shared/page-heading "HC / PORTFOLIO OVERVIEW" "项目驾驶舱" "掌握项目组合的当前状态、生命周期分布与风险热点."
      [antd/space
       [antd/button {:title "刷新驾驶舱" :icon (r/as-element [:> ReloadOutlined])
                     :loading loading? :on-click #(set-revision! inc)}]
       (when can-list? [antd/button {:type "primary" :icon (r/as-element [:> ArrowRightOutlined])
                                     :on-click #(rf/dispatch [:navigate :pms-project])} "进入项目中心"])]]
     (when error [shared/error-panel error refresh!])
     [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(200px, 1fr))" :gap 16 :marginBottom 16}}
      (for [metric metrics] ^{:key (:key metric)} [metric-card metric data loading?])]
     (when (:data portfolio-res) [visual-trio (:data portfolio-res)])
     (when can-list? [recent-projects revision])
     [workflow-note]]))


(defn dashboard-page
  []
  (if (shared/use-permission "pms:dashboard:query")
    [dashboard-workspace]
    [shared/empty-state "当前账号没有项目驾驶舱访问权限" nil]))
