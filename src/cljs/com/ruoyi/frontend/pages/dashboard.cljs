(ns com.ruoyi.frontend.pages.dashboard
  "仪表盘首页 -- 统计卡片 + 快捷入口 + 系统信息."
  (:require
    ["@ant-design/icons" :refer [UserOutlined TeamOutlined MenuOutlined
                                 FileTextOutlined ScheduleOutlined
                                 DashboardOutlined SettingOutlined
                                 SafetyOutlined DatabaseOutlined
                                 CloudOutlined ProjectOutlined
                                 AppstoreOutlined SearchOutlined
                                 BellOutlined]]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.pms.shared :as pms-shared]
    [com.ruoyi.frontend.pages.pms.todo :as pms-todo]
    [com.ruoyi.frontend.permission :as permission]
    [re-frame.core :as rf]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


;; ─── 工具函数 ──────────────────────────────────────────────────────

(defn- format-number
  "格式化数字为千位分隔."
  [n]
  (if (nil? n)
    "-"
    (let [s (str n)]
      (if (<= (count s) 3)
        s
        (clojure.string/join "," (map clojure.string/join
                                      (reverse (partition-all 3 (reverse s)))))))))


(defn- relative-time
  "将时间字符串转为相对时间描述."
  [time-str]
  (if (nil? time-str)
    "-"
    (try
      (let [t (if (string? time-str)
                (js/Date. time-str)
                time-str)
            now (js/Date.)
            diff-ms (- (.getTime now) (.getTime t))
            diff-min (quot diff-ms 60000)
            diff-hour (quot diff-min 60)
            diff-day (quot diff-hour 24)]
        (cond
          (< diff-min 1) "刚刚"
          (< diff-min 60) (str diff-min "分钟前")
          (< diff-hour 24) (str diff-hour "小时前")
          (< diff-day 30) (str diff-day "天前")
          :else time-str))
      (catch js/Error _ time-str))))


;; ─── 统计卡片 ──────────────────────────────────────────────────────

(defn- stat-card
  [{:keys [title value icon color desc]}]
  [antd/card {:hoverable true
              :style {:borderRadius 8 :overflow "hidden"}
              :styles {:body {:padding "20px 24px"}}}
   [:div {:style {:display "flex" :justifyContent "space-between" :alignItems "center"}}
    [:div
     [:div {:style {:fontSize 14 :color "var(--ant-color-text-secondary)" :marginBottom 8}}
      title]
     [:div {:style {:fontSize 32 :fontWeight 700 :color color :lineHeight 1}}
      value]
     (when desc
       [:div {:style {:fontSize 12 :color "var(--ant-color-text-tertiary)" :marginTop 8}}
        desc])]
    [:div {:style {:width 56 :height 56 :borderRadius 12 :background (str color "15")
                   :display "flex" :alignItems "center" :justifyContent "center"}}
     [:> icon {:style {:fontSize 28 :color color}}]]]])


;; ─── 快捷入口 ──────────────────────────────────────────────────────

(defn- quick-link
  [{:keys [title icon color route]}]
  [antd/button {:type "text"
                :style {:height "auto" :padding "12px 16px" :display "flex" :alignItems "center" :gap 12
                        :borderRadius 8 :width "100%" :justifyContent "flex-start"
                        :transition "all 0.2s"}
                :on-click #(rf/dispatch [:navigate route])}
   [:div {:style {:width 40 :height 40 :borderRadius 10 :background (str color "15")
                  :display "flex" :alignItems "center" :justifyContent "center"}}
    [:> icon {:style {:fontSize 20 :color color}}]]
   [:span {:style {:fontSize 14 :fontWeight 500}} title]])


;; ─── 系统信息 ──────────────────────────────────────────────────────

(defn- system-info-item
  [{:keys [label value]}]
  [:div {:style {:display "flex" :justifyContent "space-between" :padding "8px 0"
                 :borderBottom "1px solid var(--ant-color-split, #f0f0f0)"}}
   [:span {:style {:color "var(--ant-color-text-secondary)"}} label]
   [:span {:style {:fontWeight 500}} (or value "-")]])


;; ─── 主页面 ──────────────────────────────────────────────────────

(defn- pms-overview-section
  "PMS 项目优先总览卡片 + 最近项目速览."
  [summary recent]
  (let [summary (or (:summary summary) summary)]
    [:div {:style {:marginBottom 16}}
     [:div {:style {:display "grid" :gridTemplateColumns "repeat(4, 1fr)" :gap 16 :marginBottom 16}}
      [:div {:style {:cursor "pointer"} :on-click #(rf/dispatch [:navigate :pms-project])}
       [stat-card {:title "项目总数" :value (format-number (or (:total summary) 0))
                   :icon ProjectOutlined :color "#1677ff" :desc "授权范围内全部项目"}]]
      [:div {:style {:cursor "pointer"} :on-click #(rf/dispatch [:navigate :pms-portfolio])}
       [stat-card {:title "推进中项目" :value (format-number (or (:active summary) 0))
                   :icon AppstoreOutlined :color "#52c41a" :desc "立项、计划与执行中"}]]
      [:div {:style {:cursor "pointer"} :on-click #(rf/dispatch [:navigate :pms-portfolio])}
       [stat-card {:title "已逾期项目" :value (format-number (or (:overdue summary) 0))
                   :icon BellOutlined :color (if (pos? (or (:overdue summary) 0)) "#f5222d" "#8c8c8c")
                   :desc "超出计划完成日期"}]]
      [:div {:style {:cursor "pointer"} :on-click #(rf/dispatch [:navigate :pms-project {:status "draft"}])}
       [stat-card {:title "待立项草稿" :value (format-number (or (:draft summary) 0))
                   :icon FileTextOutlined :color "#fa8c16" :desc "待确认立项的项目"}]]]
     [antd/card {:title "最近项目" :style {:borderRadius 8}
                 :extra (r/as-element
                          [antd/space
                           [antd/button {:type "link" :size "small" :on-click #(rf/dispatch [:navigate :pms-todo])} "项目待办"]
                           [antd/button {:type "link" :size "small" :on-click #(rf/dispatch [:navigate :pms-project])} "全部项目 →"]])
                 :styles {:body {:padding (if (seq recent) 0 16)}}}
      (if (seq recent)
        [antd/table {:rowKey "project_id" :size "small" :pagination false
                     :dataSource (clj->js (take 5 recent))
                     :columns (clj->js
                                [{:title "项目名称" :dataIndex "name"
                                  :render (fn [v row]
                                            (r/as-element [antd/button {:type "link" :size "small" :style {:padding 0 :fontWeight 600}
                                                                        :on-click #(pms-todo/open-project! (aget row "project_id"))} v]))}
                                 {:title "项目经理" :dataIndex "manager_name" :width 120}
                                 {:title "状态" :dataIndex "status" :width 100
                                  :render (fn [v] (r/as-element [pms-shared/status-tag v]))}
                                 {:title "计划完成" :dataIndex "end_date" :width 120 :render pms-shared/display-value}])}]
        [:div {:style {:display "flex" :justifyContent "space-between" :alignItems "center" :color "var(--ant-color-text-tertiary)"}}
         [:span "暂无项目，可从项目台账创建第一个工业订单项目"]
         [antd/button {:type "primary" :size "small" :on-click #(rf/dispatch [:navigate :pms-project])} "进入项目台账"]])]]))


(defn dashboard-page
  []
  (let [user @(rf/subscribe [:auth/user])
        stats @(rf/subscribe [:dashboard/stats])
        loading? @(rf/subscribe [:dashboard/loading?])
        can-pms-dash? (permission/page-allowed? user :pms-dashboard)
        can-pms-list? (permission/page-allowed? user :pms-project)
        can-pms? (or can-pms-dash? can-pms-list?)
        pms-res (pms-shared/use-resource (when can-pms-dash? "/dashboard") {} [can-pms-dash?])
        pms-recent (pms-shared/use-resource (when can-pms-list? "/projects") {:page 1 :size 5} [can-pms-list?])
        [now set-now!] (hooks/use-state (js/Date.))
        _ (hooks/use-effect
            (fn []
              (rf/dispatch [:dashboard/fetch])
              js/undefined)
            [])
        _ (hooks/use-effect
            (fn []
              (let [interval (js/setInterval #(set-now! (js/Date.)) 1000)]
                (fn [] (js/clearInterval interval))))
            [])
        hour (.getHours now)
        greeting (cond
                   (< hour 6) "夜深了"
                   (< hour 12) "上午好"
                   (< hour 14) "中午好"
                   (< hour 18) "下午好"
                   :else "晚上好")
        server (:server stats)
        os-info (:os server)
        jvm-info (:jvm server)
        recent-ops (or (:recentOps stats) [])]
    [antd/spin {:spinning loading?}
     [:div {:style {:padding "0 0 24px"}}
      ;; 欢迎区域
      [antd/card {:style {:marginBottom 16 :borderRadius 8 :overflow "hidden"
                          :background "linear-gradient(135deg, #2b5876 0%, #4e4376 100%)"
                          :border "none"}
                  :styles {:body {:padding "28px 36px"}}}
       [:div {:style {:display "flex" :justifyContent "space-between" :alignItems "center" :flexWrap "wrap" :gap 16}}
        [:div
         [:div {:style {:fontSize 24 :fontWeight 600 :color "#fff" :marginBottom 6}}
          (str greeting "，" (or (not-empty (get-in user [:user :nick_name])) (get-in user [:user :user_name]) "欢迎"))]
         [:div {:style {:fontSize 14 :color "rgba(255,255,255,0.85)"}}
          "红创PMS 订单项目全生命周期工作台 —— 掌控立项、计划、交付与四算闭环"]]
        [:div {:style {:display "flex" :alignItems "center" :gap 20}}
         (when can-pms?
           [antd/space
            [antd/button {:type "primary" :on-click #(rf/dispatch [:navigate :pms-project])} "项目台账"]
            [antd/button {:ghost true :style {:color "#fff" :borderColor "rgba(255,255,255,0.6)"}
                          :on-click #(rf/dispatch [:navigate :pms-todo])} "项目待办"]])
         [:div {:style {:textAlign "right"}}
          [:div {:style {:fontSize 12 :color "rgba(255,255,255,0.65)"}} "当前时间"]
          [:div {:style {:fontSize 26 :fontWeight 600 :color "#fff" :fontFamily "monospace"}}
           (.toLocaleTimeString now)]]]]]

      ;; PMS 项目优先总览与最近项目
      (when (and can-pms-dash? (:data pms-res))
        [pms-overview-section (:data pms-res) (:rows (:data pms-recent))])

      ;; 系统运行统计卡片
      [:div {:style {:display "grid" :gridTemplateColumns "repeat(4, 1fr)" :gap 16 :marginBottom 16}}
       [stat-card {:title "用户总量"
                   :value (format-number (:userCount stats))
                   :icon UserOutlined :color "#1677ff"}]
       [stat-card {:title "在线用户"
                   :value (format-number (:onlineCount stats))
                   :icon TeamOutlined :color "#52c41a"}]
       [stat-card {:title "操作日志"
                   :value (format-number (:operLogCount stats))
                   :icon FileTextOutlined :color "#faad14"}]
       [stat-card {:title "定时任务"
                   :value (format-number (:jobTotal stats))
                   :icon ScheduleOutlined :color "#f5222d"
                   :desc (when stats (str "运行中 " (or (:jobRunning stats) 0)))}]]

      [:div {:style {:display "grid" :gridTemplateColumns "2fr 1fr" :gap 16}}
       ;; 左侧:快捷入口 + 最近操作
       [:div
        ;; 快捷入口 (PMS 业务优先)
        [antd/card {:title "快捷操作" :style {:marginBottom 16 :borderRadius 8}
                    :styles {:body {:padding "12px 16px"}}}
         ;; 只显示当前角色有权进入的页面
         (let [links (filter #(permission/page-allowed? user (:route %))
                             [{:title "项目台账" :icon ProjectOutlined :color "#1677ff" :route :pms-project}
                              {:title "项目驾驶舱" :icon DashboardOutlined :color "#2f54eb" :route :pms-dashboard}
                              {:title "项目组合看板" :icon AppstoreOutlined :color "#13c2c2" :route :pms-portfolio}
                              {:title "项目待办" :icon BellOutlined :color "#fa8c16" :route :pms-todo}
                              {:title "模板与规则" :icon SettingOutlined :color "#722ed1" :route :pms-config}
                              {:title "全局检索" :icon SearchOutlined :color "#08979c" :route :pms-search}
                              {:title "办公待办" :icon ScheduleOutlined :color "#eb2f96" :route :bpm-todo}
                              {:title "我的流程" :icon FileTextOutlined :color "#1677ff" :route :bpm-instance}
                              {:title "用户管理" :icon UserOutlined :color "#52c41a" :route :user}
                              {:title "角色管理" :icon SafetyOutlined :color "#faad14" :route :role}
                              {:title "部门管理" :icon TeamOutlined :color "#f5222d" :route :dept}
                              {:title "参数设置" :icon CloudOutlined :color "#606266" :route :config}])]
           (if (seq links)
             (into [:div {:style {:display "grid" :gridTemplateColumns "repeat(4, 1fr)" :gap 8}}]
                   (map (fn [l] ^{:key (name (:route l))} [quick-link l]) links))
             [:div {:style {:color "var(--ant-color-text-tertiary)"}} "暂无可用的快捷入口"]))]

        ;; 最近操作
        [antd/card {:title "最近操作" :style {:borderRadius 8}
                    :styles {:body {:padding 0}}}
         (if (empty? recent-ops)
           [:div {:style {:padding "24px" :textAlign "center"
                          :color "var(--ant-color-text-tertiary)"}}
            "暂无操作记录"]
           [antd/table {:size "small" :showHeader false :pagination false
                        :dataSource (clj->js
                                      (map-indexed
                                        (fn [idx op]
                                          {:key (str idx)
                                           :content (str (or (:oper_name op) "系统")
                                                         (case (:business_type op)
                                                           0 " "
                                                           1 "新增 "
                                                           2 "修改 "
                                                           3 "删除 "
                                                           4 "授权 "
                                                           5 "导出 "
                                                           6 "导入 "
                                                           " ")
                                                         (or (:title op) ""))
                                           :time (relative-time (:oper_time op))})
                                        recent-ops))
                        :columns (clj->js
                                   [{:dataIndex "content" :key "content" :width "70%"}
                                    {:dataIndex "time" :key "time" :align "right"}])}])]]

       ;; 右侧:系统信息
       [antd/card {:title "系统信息" :style {:borderRadius 8}
                   :styles {:body {:padding "0 24px"}}}
        [system-info-item {:label "操作系统"
                           :value (when os-info
                                    (str (:osName os-info) " " (:osVersion os-info)))}]
        [system-info-item {:label "系统架构" :value (:osArch os-info)}]
        [system-info-item {:label "主机名称" :value (:computerName os-info)}]
        [system-info-item {:label "Java 版本"
                           :value (when jvm-info
                                    (str (:jvmName jvm-info) " " (:jvmVersion jvm-info)))}]
        [system-info-item {:label "JVM 内存"
                           :value (when jvm-info
                                    (str "已用 " (:used jvm-info) "MB / 最大 "
                                         (:max jvm-info) "MB"))}]
        [system-info-item {:label "运行时长" :value (:runTime jvm-info)}]
        [system-info-item {:label "前端框架" :value "Reagent 2.0"}]
        [system-info-item {:label "UI 组件" :value "Ant Design 6"}]]]]]))
