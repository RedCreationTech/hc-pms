(ns com.ruoyi.frontend.pages.layout
  "主布局页面,包含多Tab支持."
  (:require
    ["@ant-design/icons" :refer [DashboardOutlined SettingOutlined
                                 FileTextOutlined UserOutlined
                                 SunOutlined MoonOutlined
                                 CloseOutlined HomeOutlined
                                 TeamOutlined SafetyOutlined
                                 ApartmentOutlined TagOutlined
                                 BookOutlined ToolOutlined
                                 MonitorOutlined ScheduleOutlined
                                 DatabaseOutlined CloudOutlined
                                 CodeOutlined FormOutlined
                                 ProfileOutlined BellOutlined
                                 ContainerOutlined KeyOutlined
                                 SearchOutlined GithubOutlined
                                 QuestionCircleOutlined ExpandOutlined
                                 LeftOutlined RightOutlined
                                 ReloadOutlined DownOutlined
                                 CloseCircleOutlined ArrowRightOutlined
                                 CompressOutlined LogoutOutlined
                                 MenuFoldOutlined MenuUnfoldOutlined
                                 FontSizeOutlined TranslationOutlined]]
    ["antd" :refer [Layout Menu Button Space Badge Avatar Dropdown Divider Popover Segmented]]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.api :as api]
    [com.ruoyi.frontend.components.error-boundary :as error-boundary]
    [com.ruoyi.frontend.components.icon-picker :as icon-picker]
    [com.ruoyi.frontend.components.layout-settings :as layout-settings]
    [com.ruoyi.frontend.components.theme-switcher :as theme-switcher]
    [com.ruoyi.frontend.pages.ai.mcp :as ai-mcp]
    [com.ruoyi.frontend.pages.ai.workbench :as ai-workbench]
    [com.ruoyi.frontend.pages.business.bpm-admin :as bpm-admin]
    [com.ruoyi.frontend.pages.business.bpm-copy :as bpm-copy]
    [com.ruoyi.frontend.pages.business.bpm-definition :as bpm-definition]
    [com.ruoyi.frontend.pages.business.bpm-done :as bpm-done]
    [com.ruoyi.frontend.pages.business.bpm-instance :as bpm-instance]
    [com.ruoyi.frontend.pages.business.bpm-model :as bpm-model]
    [com.ruoyi.frontend.pages.business.bpm-model-editor :as bpm-model-editor]
    [com.ruoyi.frontend.pages.business.bpm-ops :as bpm-ops]
    [com.ruoyi.frontend.pages.business.bpm-start :as bpm-start]
    [com.ruoyi.frontend.pages.business.bpm-todo :as bpm-todo]
    [com.ruoyi.frontend.pages.business.crm :as crm]
    [com.ruoyi.frontend.pages.business.hrm :as hrm]
    [com.ruoyi.frontend.pages.business.leave :as leave-page]
    [com.ruoyi.frontend.pages.business.oa-calendar :as oa-calendar]
    [com.ruoyi.frontend.pages.business.oa-meeting :as oa-meeting]
    [com.ruoyi.frontend.pages.business.reimburse :as reimburse-page]
    [com.ruoyi.frontend.pages.business.report :as report-page]
    [com.ruoyi.frontend.pages.cache :as cache]
    [com.ruoyi.frontend.pages.config :as config]
    [com.ruoyi.frontend.pages.dashboard :as dashboard]
    [com.ruoyi.frontend.pages.datasource :as datasource]
    [com.ruoyi.frontend.pages.dept :as dept]
    [com.ruoyi.frontend.pages.dict :as dict]
    [com.ruoyi.frontend.pages.integrant :as integrant]
    [com.ruoyi.frontend.pages.job :as job]
    [com.ruoyi.frontend.pages.login-log :as login-log]
    [com.ruoyi.frontend.pages.menu :as menu]
    [com.ruoyi.frontend.pages.notice :as notice]
    [com.ruoyi.frontend.pages.online :as online]
    [com.ruoyi.frontend.pages.oper-log :as oper-log]
    [com.ruoyi.frontend.pages.pms.config :as pms-config]
    [com.ruoyi.frontend.pages.pms.dashboard :as pms-dashboard]
    [com.ruoyi.frontend.pages.pms.external-interfaces :as pms-external-interfaces]
    [com.ruoyi.frontend.pages.pms.portfolio :as pms-portfolio]
    [com.ruoyi.frontend.pages.pms.project :as pms-project]
    [com.ruoyi.frontend.pages.pms.reports :as pms-reports]
    [com.ruoyi.frontend.pages.pms.platform :as pms-platform]
    [com.ruoyi.frontend.pages.pms.notifications :as pms-notifications]
    [com.ruoyi.frontend.pages.pms.presales :as pms-presales]
    [com.ruoyi.frontend.pages.pms.search :as pms-search]
    [com.ruoyi.frontend.pages.pms.targets :as pms-targets]
    [com.ruoyi.frontend.pages.pms.todo :as pms-todo]
    [com.ruoyi.frontend.pages.post :as post]
    [com.ruoyi.frontend.pages.profile :as profile]
    [com.ruoyi.frontend.pages.role :as role]
    [com.ruoyi.frontend.pages.server :as server]
    [com.ruoyi.frontend.pages.swagger :as swagger]
    [com.ruoyi.frontend.pages.user :as user]
    [com.ruoyi.frontend.permission :as permission]
    [com.ruoyi.frontend.router :as router]
    [re-frame.core :as rf]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


;; ─── Tab 组件 ──────────────────────────────────────────────────────

(defn- tab-context-menu
  "标签页右键菜单项."
  [key has-others? has-right?]
  (clj->js
    [{:key "refresh"
      :label "刷新页面"
      :icon (r/as-element [:> ReloadOutlined])}
     {:key "close-current"
      :label "关闭当前"
      :icon (r/as-element [:> CloseOutlined])
      :disabled (= key :dashboard)}
     {:key "close-others"
      :label "关闭其他"
      :icon (r/as-element [:> CloseCircleOutlined])
      :disabled (not has-others?)}
     {:key "close-right"
      :label "关闭右侧"
      :icon (r/as-element [:> ArrowRightOutlined])
      :disabled (not has-right?)}
     {:key "close-all"
      :label "全部关闭"
      :icon (r/as-element [:> CloseCircleOutlined])}]))


(defn- tab-item
  "单个Tab项组件"
  [{:keys [key label icon closable active?]}]
  (let [tabs @(rf/subscribe [:tabs/items])
        layout-settings @(rf/subscribe [:layout/settings])
        theme-mode @(rf/subscribe [:theme/mode])
        is-dark? (= theme-mode :dark)
        show-icon? (get layout-settings :show-tab-icon? true)
        card-style? (= "card" (get layout-settings :tab-style "google"))
        idx (.indexOf (clj->js (mapv :key tabs)) key)
        has-others? (> (count tabs) 1)
        has-right? (< idx (dec (count tabs)))
        tab-ref (hooks/use-ref nil)]
    [:> Dropdown {:menu {:items (tab-context-menu key has-others? has-right?)
                         :onClick (fn [e]
                                    (case (.-key e)
                                      "close-current" (rf/dispatch [:tabs/close key])
                                      "close-others" (rf/dispatch [:tabs/remove-others key])
                                      "close-right" (rf/dispatch [:tabs/remove-right key])
                                      "close-all" (rf/dispatch [:tabs/remove-all])
                                      "refresh" (.reload js/location)
                                      nil))}
                  :trigger (clj->js ["contextMenu"])}
     [:div {:ref tab-ref
            :class (str "tab-item" (when active? " tab-item-active"))
            :style {:display "inline-flex"
                    :flex "0 0 auto"
                    :alignItems "center"
                    :height (if card-style? 34 38)
                    :padding (if card-style? "0 16px" "0 18px")
                    :marginRight (if card-style? 6 2)
                    :background (if active? (if is-dark? "rgba(255,255,255,0.08)" "#e8f4ff") (if is-dark? "#141414" "#fff"))
                    :color (if active? "#409eff" (if is-dark? "rgba(255,255,255,0.65)" "#606266"))
                    :borderRadius (cond
                                    card-style? 4
                                    active? "14px 14px 0 0"
                                    :else "0")
                    :cursor "pointer"
                    :fontSize 14
                    :transition "background 0.2s, color 0.2s"
                    :border (str "1px solid " (if is-dark? "#303030" "#ebeef5"))
                    :borderBottom (str "1px solid " (if active? (if is-dark? "rgba(255,255,255,0.08)" "#e8f4ff") (if is-dark? "#303030" "#ebeef5")))
                    :boxShadow (if (and card-style? active?) "0 1px 4px rgba(64,158,255,0.18)" "none")
                    :whiteSpace "nowrap"
                    :position "relative"
                    :overflow "hidden"}
            :on-click #(do (rf/dispatch [:tabs/activate key]) (rf/dispatch [:navigate (keyword key)]))}
      ;; 图标
      (when show-icon?
        (if icon
          (when-let [icon-el (icon-picker/icon-element icon {:style {:marginRight 6 :fontSize 12}})]
            icon-el)
          (when (= key :dashboard)
            [:> HomeOutlined {:style {:marginRight 6 :fontSize 12}}])))
      [:span label]
      (when (and closable (not= key :dashboard))
        [:> CloseOutlined {:style {:marginLeft 8 :fontSize 10
                                   :opacity (if active? 0.8 0.4)
                                   :transition "opacity 0.2s"}
                           :on-click (fn [e]
                                       (.stopPropagation e)
                                       (rf/dispatch [:tabs/close key]))}])]]))


(defn- scroll-tabs
  "左右滚动标签页"
  [container-ref direction]
  (when-let [el (.-current container-ref)]
    (let [scroll-amount 200]
      (.scrollBy el #js {:left (* direction scroll-amount) :behavior "smooth"}))))


(defn- tab-scroll-side-btn
  "标签栏左/右滚动按钮. 始终挂载(无溢出时 visibility:hidden 占位), 避免按钮增删
   改变滚动容器宽度, 反过来影响溢出判断形成布局反馈回路(Safari 上表现为闪动)."
  [side show? can? border-color container-ref]
  (let [left? (= side :left)]
    [:div {:class (str "tab-scroll-btn " (if left? "tab-scroll-left" "tab-scroll-right"))
           :style {:flex "0 0 auto"
                   :cursor (if can? "pointer" "not-allowed")
                   :width 32
                   :height 40
                   :display "flex"
                   :alignItems "center"
                   :justifyContent "center"
                   :visibility (if show? "visible" "hidden")
                   :pointerEvents (if show? "auto" "none")
                   (if left? :borderRight :borderLeft) (str "1px solid " border-color)
                   :color (if can? "var(--ant-color-text-secondary, #666)" "var(--ant-color-border, #ccc)")
                   :fontSize 16
                   :userSelect "none"}
           :on-click #(when (and show? can?) (scroll-tabs container-ref (if left? -1 1)))}
     (if left?
       [:> LeftOutlined {:style {:fontSize 12}}]
       [:> RightOutlined {:style {:fontSize 12}}])]))


(defn- tab-bar
  "Tab栏组件 -- RuoYi 风格,支持左右滚动"
  []
  (let [container-ref (hooks/use-ref nil)
        tabs @(rf/subscribe [:tabs/items])
        active @(rf/subscribe [:tabs/active])
        [show-scroll set-show-scroll!] (hooks/use-state false)
        [can-left set-can-left!] (hooks/use-state false)
        [can-right set-can-right!] (hooks/use-state false)
        ;; 溢出判断加迟滞: Safari 上字体重排/亚像素会让 scrollWidth 在 clientWidth
        ;; 附近 +-1px 抖动, 没有迟滞时 show-scroll 来回翻转, 左右滚动按钮时隐时现(闪动).
        check-scroll (fn []
                       (when-let [el (.-current container-ref)]
                         (let [sw (.-scrollWidth el)
                               cw (.-clientWidth el)
                               left (.-scrollLeft el)]
                           (set-show-scroll! (fn [prev]
                                               (cond
                                                 ;; 进入阈值比退出阈值宽 4px: scrollWidth 在边界 +-1px
                                                 ;; 抖动时保持原状态, 不来回翻转
                                                 (> sw (+ cw 4)) true
                                                 (<= sw cw) false
                                                 :else prev)))
                           (set-can-left! (> left 0))
                           (set-can-right! (> (- sw cw left) 1)))))]
    ;; 监听容器尺寸变化,更新滚动状态
    (hooks/use-effect
      (fn []
        (when-let [el (.-current container-ref)]
          (check-scroll)
          (if (exists? js/ResizeObserver)
            (let [ro (js/ResizeObserver. (fn [_] (check-scroll)))]
              (.observe ro el)
              (fn [] (.disconnect ro)))
            (do (.addEventListener js/window "resize" check-scroll)
                (fn [] (.removeEventListener js/window "resize" check-scroll))))))
      [(count tabs)])
    ;; 激活标签自动滚动到可视区域
    (hooks/use-effect
      (fn []
        (when-let [el (.-current container-ref)]
          (let [active-el (.querySelector el ".tab-item-active")]
            (when active-el
              (let [el-left (.-offsetLeft active-el)
                    el-width (.-offsetWidth active-el)
                    scroll (.-scrollLeft el)
                    cw (.-clientWidth el)]
                (cond
                  (< el-left scroll)
                  (set! (.-scrollLeft el) el-left)

                  (> (+ el-left el-width) (+ scroll cw))
                  (set! (.-scrollLeft el) (- (+ el-left el-width) cw)))))))
        js/undefined)
      [active])
    (let [theme-mode @(rf/subscribe [:theme/mode])
          is-dark? (= theme-mode :dark)
          bg-base (if is-dark? "#141414" "#fff")
          border-color (if is-dark? "#303030" "#dcdfe6")]
      [:div {:class "app-tab-bar"
             :style {:borderBottom (str "1px solid " border-color)
                     :padding "0 0 0 0"
                     :display "flex"
                     :alignItems "center"
                     :height 40
                     :background bg-base
                     :boxShadow (if is-dark? "none" "0 1px 2px rgba(0,0,0,0.04)")}}
       ;; 左滚动按钮(始终挂载, 无溢出时隐藏占位)
       [tab-scroll-side-btn :left show-scroll can-left border-color container-ref]
       ;; Tab 容器
       [:div {:ref container-ref
              :class "tab-scroll-container"
              :style {:flex 1
                      :display "flex"
                      :alignItems "flex-end"
                      :height 40
                      :paddingLeft 0
                      :overflowX "auto"
                      :overflowY "hidden"
                      :whiteSpace "nowrap"
                      :scrollbarWidth "none"
                      ::WebkitOverflowScrolling "touch"
                      :msOverflowStyle "none"}
              :on-scroll check-scroll}
        (for [tab tabs]
          ^{:key (:key tab)}
          [tab-item (assoc tab :active? (= (:key tab) active))])]
       ;; 右滚动按钮(始终挂载, 无溢出时隐藏占位)
       [tab-scroll-side-btn :right show-scroll can-right border-color container-ref]
       ;; 操作按钮组
       [:div {:style {:display "flex" :alignItems "center" :marginLeft 0 :height 40 :borderLeft (str "1px solid " border-color)}}
        [antd/tooltip {:title "刷新当前页"}
         [:> ReloadOutlined {:style {:cursor "pointer" :color (if is-dark? "rgba(255,255,255,0.65)" "#909399")
                                     :fontSize 14 :padding "13px 12px"
                                     :borderRight (str "1px solid " border-color)}
                             :on-click #(.reload js/location)}]]
        [antd/dropdown {:menu {:items (let [active-idx (.indexOf (clj->js (mapv :key tabs)) active)]
                                        (tab-context-menu active
                                                          (> (count tabs) 1)
                                                          (< active-idx (dec (count tabs)))))
                               :onClick (fn [e]
                                          (case (.-key e)
                                            "refresh" (.reload js/location)
                                            "close-current" (rf/dispatch [:tabs/close active])
                                            "close-others" (rf/dispatch [:tabs/remove-others active])
                                            "close-right" (rf/dispatch [:tabs/remove-right active])
                                            "close-all" (rf/dispatch [:tabs/remove-all])
                                            nil))}}
         [:> DownOutlined {:style {:cursor "pointer" :color (if is-dark? "rgba(255,255,255,0.65)" "#909399")
                                   :fontSize 12 :padding "14px 12px"}}]]]])))


;; ─── 页面关键词到菜单路径映射 ─────────────────────────────────────────
(def page->menu-key
  "将路由关键词映射到菜单的 key(完整路径)."
  {:user "system/user"
   :role "system/role"
   :menu "system/menu"
   :dept "system/dept"
   :post "system/post"
   :dict "system/dict"
   :config "system/config"
   :notice "system/notice"
   :oper-log "system/operlog/operlog"
   :login-log "system/operlog/logininfor"
   :online "monitor/online"
   :job "monitor/job"
   :server "monitor/server"
   :cache "monitor/cache"
   :datasource "monitor/datasource"
   :integrant "monitor/integrant"
   :swagger "monitor/swagger"
   :profile "system/user/profile"
   :dashboard "dashboard"
   :pms-project "pms/project"
   :pms-dashboard "pms/dashboard"
   :pms-config "pms/config"
   :pms-portfolio "pms/portfolio"
   :pms-external-interfaces "pms/external-interfaces"
   :pms-todo "pms/todo"
   :pms-search "pms/search"
   :pms-targets "pms/targets"
   :pms-reports "pms/reports"
   :pms-platform "pms/platform"
   :pms-notifications "pms/notifications"
   :ai-workbench "ai/workbench"
   :ai-mcp "ai/mcp"
   :pms-presales "pms/presales"
   :bpm-model "office/bpm/model"
   :bpm-model-edit "office/bpm/model"
   :bpm-definition "office/bpm/definition"
   :bpm-instance "office/bpm/instance"
   :bpm-form "office/bpm/form"
   :bpm-category "office/bpm/category"
   :bpm-user-group "office/bpm/user-group"
   :bpm-listener "office/bpm/listener"
   :bpm-expression "office/bpm/expression"
   :bpm-settings "office/bpm/settings"
   :bpm-instance-manager "office/bpm/instance-manager"
   :bpm-task-manager "office/bpm/task-manager"
   :bpm-instance-ops "office/bpm/instance-ops"
   :bpm-todo "office/bpm/todo"
   :bpm-start "office/bpm/start"
   :bpm-done "office/bpm/done"
   :bpm-copy "office/bpm/copy"
   :leave "office/oa/leave"
   :reimburse "office/oa/reimburse"
   :report "office/report"
   :oa-calendar "office/oa/calendar"
   :oa-meeting "office/oa/meeting"
   :hrm-employee "office/hrm/employee"
   :crm-customer "office/crm/customer"})


(def page-breadcrumbs
  {:dashboard ["首页"]
   :pms-project ["首页" "项目管理" "项目中心"]
   :pms-dashboard ["首页" "项目管理" "项目驾驶舱"]
   :pms-config ["首页" "项目管理" "模板与规则"]
   :pms-portfolio ["首页" "项目管理" "项目组合看板"]
   :pms-external-interfaces ["首页" "项目管理" "外部接口配置"]
   :pms-todo ["首页" "项目管理" "我的待办"]
   :pms-search ["首页" "项目管理" "全局检索"]
   :pms-targets ["首页" "项目管理" "经营目标看板"]
   :pms-reports ["首页" "项目管理" "报表中心"]
   :pms-platform ["首页" "项目管理" "平台能力"]
   :pms-notifications ["首页" "项目管理" "我的通知"]
   :ai-workbench ["首页" "AI 能力" "AI 工作台"]
   :ai-mcp ["首页" "AI 能力" "MCP 与模型"]
   :pms-presales ["首页" "项目管理" "售前资料交接"]
   :bpm-model ["首页" "办公" "流程管理" "流程模型"]
   :bpm-model-edit ["首页" "办公" "流程管理" "流程模型设计"]
   :bpm-definition ["首页" "办公" "流程管理" "流程定义"]
   :bpm-instance ["首页" "办公" "流程管理" "我的流程"]
   :bpm-form ["首页" "办公" "流程管理" "流程表单"]
   :bpm-category ["首页" "办公" "流程管理" "流程分类"]
   :bpm-user-group ["首页" "办公" "流程管理" "用户分组"]
   :bpm-listener ["首页" "办公" "流程管理" "流程监听器"]
   :bpm-expression ["首页" "办公" "流程管理" "流程表达式"]
   :bpm-settings ["首页" "办公" "流程管理" "流程设置"]
   :bpm-instance-manager ["首页" "办公" "流程管理" "流程实例管理"]
   :bpm-task-manager ["首页" "办公" "流程管理" "流程任务管理"]
   :bpm-instance-ops ["首页" "办公" "流程管理" "流程实例运维"]
   :bpm-todo ["首页" "办公" "我的待办"]
   :bpm-start ["首页" "办公" "流程管理" "发起流程"]
   :bpm-done ["首页" "办公" "我的已办"]
   :bpm-copy ["首页" "办公" "抄送我的"]
   :leave ["首页" "办公" "请假申请"]
   :reimburse ["首页" "办公" "报销申请"]
   :report ["首页" "办公" "办公报表"]
   :oa-calendar ["首页" "办公" "日程管理"]
   :oa-meeting ["首页" "办公" "会议管理"]
   :hrm-employee ["首页" "办公" "员工管理"]
   :crm-customer ["首页" "办公" "客户管理"]
   :user ["首页" "系统管理" "用户管理"]
   :role ["首页" "系统管理" "角色管理"]
   :menu ["首页" "系统管理" "菜单管理"]
   :dept ["首页" "系统管理" "部门管理"]
   :post ["首页" "系统管理" "岗位管理"]
   :dict ["首页" "系统管理" "字典管理"]
   :config ["首页" "系统管理" "参数设置"]
   :notice ["首页" "系统管理" "通知公告"]
   :oper-log ["首页" "系统管理" "日志管理" "操作日志"]
   :login-log ["首页" "系统管理" "日志管理" "登录日志"]
   :online ["首页" "系统监控" "在线用户"]
   :job ["首页" "系统监控" "定时任务"]
   :server ["首页" "系统监控" "服务监控"]
   :cache ["首页" "系统监控" "缓存监控"]
   :datasource ["首页" "系统监控" "连接池监视"]
   :integrant ["首页" "系统监控" "Integrant 依赖"]
   :swagger ["首页" "系统工具" "系统接口"]
   :profile ["首页" "个人中心"]})


(def route-labels
  (into {} (map (fn [[k xs]] [k (last xs)]) page-breadcrumbs)))


(def route-icons
  {:dashboard "dashboard"
   :user "user"
   :role "peoples"
   :menu "tree-table"
   :dept "tree"
   :post "post"
   :dict "dict"
   :config "edit"
   :notice "message"
   :oper-log "form"
   :login-log "logininfor"
   :online "online"
   :job "job"
   :server "server"
   :cache "cache"
   :datasource "database"
   :swagger "swagger"
   :ai-workbench "ThunderboltOutlined"
   :ai-mcp "LinkOutlined"
   :profile "profile"})


;; ─── 动态菜单构建 ──────────────────────────────────────────────────────

(defn- filter-visible-menus
  "侧边栏只显示目录 (M) 与菜单 (C), 且不显示隐藏菜单 (visible = 1, 仍可通过地址访问)."
  [menus]
  (->> menus
       (filter #(and (contains? #{"M" "C"} (:menu_type %))
                     (not= "1" (str (:visible %)))))
       (mapv (fn [m]
               (if (seq (:children m))
                 (assoc m :children (filter-visible-menus (:children m)))
                 m)))))


(defn- menu->antd-items
  "将后端菜单树转换为 antd Menu 的 items 结构."
  ([menus] (menu->antd-items menus ""))
  ([menus parent-path]
   (clj->js
     (mapv (fn [m]
             (let [path (:path m)
                   full-path (cond
                               (not (seq path)) parent-path
                               (seq parent-path) (str parent-path "/" path)
                               :else path)
                   item-key (if (seq full-path)
                              full-path
                              (str "menu-" (:menu_id m)))
                   item {:key item-key
                         :label (:menu_name m)}
                   icon-name (or (and (seq (:icon m)) (not= (:icon m) "#") (:icon m))
                                 "ContainerOutlined")
                   icon-el (or (icon-picker/icon-element icon-name {:style {:fontSize 14}})
                               (icon-picker/icon-element "ContainerOutlined" {:style {:fontSize 14}}))]
               (cond-> item
                 icon-el
                 (assoc :icon icon-el)
                 (seq (:children m))
                 (assoc :children (menu->antd-items (:children m) full-path)))))
           menus))))


(defn- page-labels
  "从菜单树递归提取页面路径到标签的映射."
  ([menus] (page-labels menus ""))
  ([menus parent-path]
   (reduce (fn [acc m]
             (let [path (:path m)
                   full-path (cond
                               (not (seq path)) parent-path
                               (seq parent-path) (str parent-path "/" path)
                               :else path)
                   ;; 查找路由关键词,如 system/user -> :user
                   matched (when (seq full-path)
                             (router/match-route (str "/" full-path)))
                   route-key (:handler matched)
                   acc (if route-key
                         (assoc acc route-key (:menu_name m))
                         acc)]
               (if (seq (:children m))
                 (merge acc (page-labels (:children m) full-path))
                 acc)))
           {}
           menus)))


(defn- page-icons
  "从菜单树递归提取页面路径到图标的映射."
  ([menus] (page-icons menus ""))
  ([menus parent-path]
   (reduce (fn [acc m]
             (let [path (:path m)
                   full-path (cond
                               (not (seq path)) parent-path
                               (seq parent-path) (str parent-path "/" path)
                               :else path)
                   matched (when (seq full-path)
                             (router/match-route (str "/" full-path)))
                   route-key (:handler matched)
                   icon (or (and (seq (:icon m)) (not= (:icon m) "#") (:icon m))
                            "ContainerOutlined")
                   acc (if route-key
                         (assoc acc route-key icon)
                         acc)]
               (if (seq (:children m))
                 (merge acc (page-icons (:children m) full-path))
                 acc)))
           {}
           menus)))


(defn- menu-open-keys
  "从接口返回的菜单树中提取所有有子菜单的 Menu key,用于动态菜单到达后默认展开."
  ([menus] (menu-open-keys menus ""))
  ([menus parent-path]
   (->> menus
        (mapcat (fn [m]
                  (let [path (:path m)
                        full-path (cond
                                    (not (seq path)) parent-path
                                    (seq parent-path) (str parent-path "/" path)
                                    :else path)
                        item-key (if (seq full-path)
                                   full-path
                                   (str "menu-" (:menu_id m)))
                        children (:children m)]
                    (if (seq children)
                      (cons item-key (menu-open-keys children full-path))
                      []))))
        (remove empty?)
        vec)))


(defn- menu-ancestor-keys
  "给定菜单树和目标 item-key, 返回其所有祖先 submenu 的 key 向量 (顶->底).
   若目标 key 不在树中或无祖先, 返回 nil."
  ([menus target-key] (menu-ancestor-keys menus target-key "" []))
  ([menus target-key parent-path ancestors]
   (some (fn [m]
           (let [path (:path m)
                 full-path (cond
                             (not (seq path)) parent-path
                             (seq parent-path) (str parent-path "/" path)
                             :else path)
                 item-key (if (seq full-path)
                            full-path
                            (str "menu-" (:menu_id m)))
                 kids (seq (:children m))]
             (cond
               (= item-key target-key) (not-empty ancestors)
               kids (menu-ancestor-keys kids target-key full-path (conj ancestors item-key))
               :else nil)))
         menus)))


(defn- menu-key-for-page
  "在菜单树中查找与目标路由关键词对应的菜单 item-key (即 full-path).
   与 menu->antd-items 的 key 生成逻辑保持一致: 遍历每个节点计算 full-path,
   用 router/match-route 反查该路径的路由关键词, 命中 page 则返回其 item-key.
   这样 selectedKeys 高亮与自动展开对所有有菜单项的页面 (含 BPM/办公) 都统一生效,
   而不必再依赖手写的 page->menu-key 映射. 未命中返回 nil."
  ([menus page] (menu-key-for-page menus page ""))
  ([menus page parent-path]
   (some (fn [m]
           (let [path (:path m)
                 full-path (cond
                             (not (seq path)) parent-path
                             (seq parent-path) (str parent-path "/" path)
                             :else path)
                 item-key (if (seq full-path) full-path (str "menu-" (:menu_id m)))
                 route-key (when (seq full-path) (:handler (router/match-route (str "/" full-path))))]
             (cond
               (= route-key page) item-key
               (seq (:children m)) (menu-key-for-page (:children m) page full-path)
               :else nil)))
         menus)))


;; ─── 主布局 ────────────────────────────────────────────────────────

;; ─── Tab 动画样式 ──────────────────────────────────────────────────────

(defn- tab-animation-styles
  []
  [:style
   "
@keyframes tabSlideIn {
  from {
    opacity: 0;
    transform: translateX(20px);
  }
  to {
    opacity: 1;
    transform: translateX(0);
  }
}

@keyframes tabFadeIn {
  from { opacity: 0; }
  to { opacity: 1; }
}

@keyframes tabPulse {
  0% { transform: scale(1); }
  50% { transform: scale(1.08); }
  100% { transform: scale(1.05); }
}

.tab-item {
  animation: tabSlideIn 0.3s ease-out;
}

.tab-item-active {
  animation: tabPulse 0.3s ease-out;
}

.tab-content-enter {
  animation: tabFadeIn 0.3s ease-out;
}
"])


(defn- display-settings-panel
  "字号按钮弹出的显示设置面板."
  []
  (let [component-size @(rf/subscribe [:theme/component-size])
        font-size @(rf/subscribe [:theme/font-size])]
    [:div {:style {:width 220 :padding 4}}
     [:div {:style {:fontSize 14 :fontWeight 600 :color "#303133" :margin "0 0 12px"}}
      "显示设置"]
     [:div {:style {:marginBottom 14}}
      [:div {:style {:fontSize 13 :color "#606266" :marginBottom 8}} "布局密度"]
      [:> Segmented {:block true
                     :value component-size
                     :onChange #(rf/dispatch [:theme/set-density %])
                     :options #js [#js {:label "紧凑" :value "small"}
                                   #js {:label "默认" :value "middle"}
                                   #js {:label "宽松" :value "large"}]}]]
     [:div
      [:div {:style {:fontSize 13 :color "#606266" :marginBottom 8}} "字体大小"]
      [:> Segmented {:block true
                     :value font-size
                     :onChange #(rf/dispatch [:theme/set-font-size %])
                     :options #js [#js {:label "小" :value "small"}
                                   #js {:label "中" :value "middle"}
                                   #js {:label "大" :value "large"}]}]]]))


(defn- display-settings-button
  "右上角显示设置按钮."
  []
  [:> Popover {:content (r/as-element [display-settings-panel])
               :trigger "click"
               :placement "bottomRight"}
   [:> Button {:type "text"
               :style {:fontSize 18 :color "#606266"}
               :aria-label "显示设置"
               :icon (r/as-element [:> FontSizeOutlined])}]])


(defn- brand-mark
  "红创PMS 品牌标记: 红色圆角方块内显示红字."
  []
  [:div {:style {:width 24 :height 24 :borderRadius 6 :flex "none"
                 :display "flex" :alignItems "center" :justifyContent "center"
                 :background "linear-gradient(135deg,#ef5350,#b71c1c)"
                 :color "#fff" :fontSize 13 :fontWeight 700 :lineHeight 1}}
   "红"])


(defn- forbidden-page
  "路由守卫: 当前角色未授权的页面 (菜单被收回, 或直接输入地址)."
  [page]
  [:div {:style {:padding "64px 24px" :textAlign "center"}}
   [:div {:style {:fontSize 64 :fontWeight 700 :color "#faad14" :lineHeight 1}} "403"]
   [:div {:style {:marginTop 16 :fontSize 18 :fontWeight 600}} "无权访问该页面"]
   [:div {:style {:marginTop 8 :color "#8c8c8c"}}
    (str "当前角色没有 \"" (get router/page-names page (name page)) "\" 菜单的权限, 请联系管理员在角色管理中授权.")]
   [:> Button {:type "primary" :style {:marginTop 24}
               :onClick #(rf/dispatch [:navigate :dashboard])}
    "返回首页"]])


(defn main-layout
  []
  (let [[collapsed set-collapsed!] (hooks/use-state false)
        [open-keys set-open-keys!] (hooks/use-state [])
        [settings-open? set-settings-open!] (hooks/use-state false)
        embed? (let [params (try (js/URLSearchParams. (.-search js/window.location)) (catch js/Error _ nil))
                     v (when params (.get params "embed"))]
                 (or (= v "1") (= v "true")))
        user @(rf/subscribe [:auth/user])
        display-name (let [info (:user user)
                           name (or (not-empty (:nick_name info)) (not-empty (:user_name info)))]
                       (if (string? name) name "红创PMS"))
        [unread-count set-unread-count!] (hooks/use-state 0)
        page @(rf/subscribe [:page])
        layout-settings @(rf/subscribe [:layout/settings])
        sider-width 196
        collapsed-width 56
        auth-menus (vec (or (:menus user) []))
        filtered-menus (filter-visible-menus auth-menus)
        menu-items (menu->antd-items filtered-menus)
        menu-instance-key (str "permission-menu-" (hash filtered-menus))
        selected-menu-key (or (menu-key-for-page filtered-menus page) (page->menu-key page) (name page))
        labels (merge route-labels (page-labels filtered-menus))
        icons (merge route-icons (page-icons filtered-menus))
        breadcrumbs (get page-breadcrumbs page ["首页"])
        nav-mode (get layout-settings :nav-mode "side")
        top-nav? (= nav-mode "top")
        content-left (if top-nav? 0 (if collapsed collapsed-width sider-width))
        theme-mode @(rf/subscribe [:theme/mode])
        is-dark? (= theme-mode :dark)
        bg-base (if is-dark? "#141414" "#fff")
        bg-layout (if is-dark? "#000" "#f5f5f5")
        bg-content (if is-dark? "#000" "#fff")
        bg-header (if is-dark? "#141414" "#fff")
        text-primary (if is-dark? "rgba(255,255,255,0.88)" "#303133")
        text-secondary (if is-dark? "rgba(255,255,255,0.65)" "#606266")
        border-color (if is-dark? "#303030" "#e4e7ed")
        handle-menu-click (fn [e]
                            (let [k (.-key e)
                                  matched (router/match-route (str "/" k))
                                  page (or (:handler matched) (keyword k))]
                              (when (:handler matched)
                                (rf/dispatch [:navigate page])
                                (rf/dispatch [:tabs/add page (get labels page "页面") (get icons page)]))))]
    (hooks/use-effect
      (fn []
        (set! (.-title js/document)
              (if (get layout-settings :dynamic-title? true)
                (str (last breadcrumbs) " - 红创PMS")
                "红创PMS"))
        js/undefined)
      [page (get layout-settings :dynamic-title? true)])
    (hooks/use-effect
      (fn []
        (let [anc (menu-ancestor-keys filtered-menus selected-menu-key)
              default-pms (when (and (empty? open-keys) (empty? anc)
                                     (some #(= "pms" (:path %)) filtered-menus))
                            ["pms"])]
          (when-let [to-open (seq (concat anc default-pms))]
            (set-open-keys! (distinct (concat open-keys to-open)))))
        js/undefined)
      [menu-instance-key selected-menu-key])
    (hooks/use-effect
      (fn []
        (let [active? (volatile! true)]
          (when (seq user)
            (api/pms-request :get "/notifications" {}
                             (fn [resp]
                               (when (and @active? (= 200 (:code resp)))
                                 (set-unread-count! (or (get-in resp [:data :summary :unread]) 0))))
                             (fn [_] nil)))
          #(vreset! active? false)))
      [(boolean (seq user)) page])
    [:> Layout {:style {:minHeight "100vh"
                        :background bg-layout
                        :fontFamily "\"Helvetica Neue\", Helvetica, \"PingFang SC\", \"Hiragino Sans GB\", \"Microsoft YaHei\", Arial, sans-serif"
                        :fontSize 14}}
     ;; Tab 动画样式
     [tab-animation-styles]
     (when-not (or embed? top-nav?) 
       [:> Layout.Sider {:collapsible true
                         :collapsed collapsed
                         :onCollapse set-collapsed!
                         :theme "light"
                         :width sider-width
                         :collapsedWidth collapsed-width
                         :trigger nil
                         :style {:background "#ffffff"
                                 :boxShadow "2px 0 8px rgba(0,0,0,0.06)"}}
        (when (get layout-settings :show-logo? true)
          [:div {:style {:height 56 :display "flex" :alignItems "center"
                         :justifyContent "center" :gap 8 :fontSize 16 :fontWeight 700
                         :color "#303133"
                         :background "#ffffff"}}
           [brand-mark]
           (when-not collapsed [:span "红创PMS"])])
        [:> Menu {:key (str "side-" menu-instance-key)
                  :theme "light"
                  :mode "inline"
                  :inlineCollapsed collapsed
                  :style {:background "#ffffff"
                          :fontSize 14
                          :borderInlineEnd "none"}
                  :selectedKeys (clj->js [selected-menu-key])
                  :openKeys (clj->js open-keys)
                  :onOpenChange (fn [ks] (set-open-keys! (vec (js->clj ks))))
                  :items menu-items
                  :onClick handle-menu-click}]])
     ;; Main area
     [:> Layout {:style {:background bg-content}}
      (when embed?
        [:div {:style {:position "fixed" :top 10 :right 12 :zIndex 100 :display "flex" :gap 6 :opacity 0.65}}
         [antd/button {:size "small" :on-click #(.reload js/window.location)} "刷新"]
         [antd/button {:size "small" :on-click #(set! (.-href js/window.location) (.-pathname js/window.location))} "退出大屏模式"]])
      (when-not embed?
        [:> Layout.Header {:style {:padding "0 16px"
                                 :display "flex" :justifyContent "space-between"
                                 :alignItems "center" :height 56
                                 :background bg-header
                                 :borderBottom (str "1px solid " border-color)
                                 :boxShadow "0 1px 4px rgba(0,21,41,0.08)"
                                 :position (when (get layout-settings :fixed-header? true) "sticky")
                                 :top 0
                                 :zIndex 30}}
       ;; Left: navigation or breadcrumb
       [:div {:style {:display "flex" :alignItems "center" :gap 12 :flex 1 :minWidth 0}}
        (if top-nav?
          [:<>
           (when (get layout-settings :show-logo? true)
             [:div {:style {:display "flex" :alignItems "center" :gap 8
                            :height 56 :paddingRight 16 :fontSize 16 :fontWeight 700
                            :color "#303133" :whiteSpace "nowrap"}}
              [brand-mark]
              [:span "红创PMS"]])
           [:> Menu {:key (str "top-" menu-instance-key)
                     :mode "horizontal"
                     :selectedKeys (clj->js [selected-menu-key])
                     :items menu-items
                     :onClick handle-menu-click
                     :style {:flex 1 :minWidth 0 :height 56 :lineHeight "56px"
                             :borderBottom "none" :fontSize 14}}]]
          [:<>
           ;; Hamburger toggle button
           [:div {:style {:cursor "pointer" :padding "0 6px" :fontSize 21
                          :display "flex" :alignItems "center"
                          :color text-primary
                          :transition "color 0.3s"}
                  :on-click #(set-collapsed! (not collapsed))}
            (if collapsed
              [:> MenuUnfoldOutlined]
              [:> MenuFoldOutlined])]
           [:div {:style {:display "flex" :alignItems "center" :gap 10 :fontSize 14}}
            (for [[idx crumb] (map-indexed vector breadcrumbs)]
              ^{:key (str "crumb-" idx)}
              [:<>
               (when (pos? idx)
                 [:span {:style {:color text-secondary}} "/"])
               [:span {:style {:color (if (= idx (dec (count breadcrumbs))) text-secondary text-primary)
                               :fontWeight (if (= idx (dec (count breadcrumbs))) 400 500)}}
                crumb]])]])]
       [:div {:style {:display "flex" :alignItems "center" :gap 6}}
        ;; 搜索
        [antd/tooltip {:title "全局检索"}
         [:> Button {:type "text" :style {:fontSize 18 :color text-secondary} :aria-label "全局搜索" :icon (r/as-element [:> SearchOutlined])
                     :onClick #(do (rf/dispatch [:navigate :pms-search])
                                   (rf/dispatch [:tabs/add :pms-search "全局检索" "search"]))}]]
        ;; GitHub
        [:> Button {:type "text" :style {:fontSize 18 :color text-secondary} :aria-label "GitHub 仓库" :icon (r/as-element [:> GithubOutlined])
                    :onClick #(js/window.open "https://github.com/RedCreationTech/hc-pms" "_blank")}]
        ;; 文档 / 平台能力
        [antd/tooltip {:title "平台能力与运行状态"}
         [:> Button {:type "text" :style {:fontSize 18 :color text-secondary} :aria-label "文档" :icon (r/as-element [:> QuestionCircleOutlined])
                     :onClick #(do (rf/dispatch [:navigate :pms-platform])
                                   (rf/dispatch [:tabs/add :pms-platform "平台能力" "container"]))}]]
        ;; 全屏
        [:> Button {:type "text" :style {:fontSize 18 :color text-secondary} :aria-label "全屏切换" :icon (r/as-element [:> ExpandOutlined])
                    :onClick #(let [doc js/document.documentElement]
                                (if (.-fullscreenElement js/document)
                                  (.exitFullscreen js/document)
                                  (.requestFullscreen doc)))}]
        [display-settings-button]
        ;; 通知
        [antd/tooltip {:title (if (pos? unread-count) (str "有 " unread-count " 条未读通知") "我的通知")}
         [:> Badge {:count unread-count :size "small"}
          [:> Button {:type "text" :style {:fontSize 18 :color text-secondary} :aria-label "通知" :icon (r/as-element [:> BellOutlined])
                      :onClick #(do (rf/dispatch [:navigate :pms-notifications])
                                    (rf/dispatch [:tabs/add :pms-notifications "我的通知" "bell"]))}]]]
        ;; 头像 + 下拉菜单
        [:> Dropdown {:menu {:items (clj->js [{:key "profile" :label "个人中心"}
                                              {:key "layout-settings" :label "布局设置"}
                                              {:type "divider"}
                                              {:key "logout" :label "退出登录" :danger true}])
                             :onClick (fn [e]
                                        (case (.-key e)
                                          "profile" (rf/dispatch [:navigate :profile])
                                          "layout-settings" (set-settings-open! true)
                                          "logout" (rf/dispatch [:auth/logout])
                                          nil))}
                      :trigger (clj->js ["click"])}
         [:div {:className "header-user"
                :style {:display "flex" :alignItems "center" :gap 8 :cursor "pointer" :padding "0 6px"}}
          [:> Avatar {:size 32
                      :style {:background "linear-gradient(135deg,#f3a4a0,#c62828)"
                              :color "#fff"
                              :fontWeight 700}}
           (subs display-name 0 1)]
          [:span {:style {:fontSize 14 :fontWeight 600 :color text-primary}} display-name]]]]
       [layout-settings/layout-settings-drawer {:open? settings-open?
                                                :on-close #(set-settings-open! false)}]])
      ;; Tab 栏
      (when (and (not embed?) (get layout-settings :open-tags? true))
        [tab-bar])
      ;; 内容区(加 Error Boundary,避免单个页面崩溃导致整个布局白屏)
      [:> Layout.Content {:style {:margin 0
                                  :padding 0
                                  :background bg-content
                                  :minHeight (cond embed? "100vh"
                                                   (get layout-settings :open-tags? true) "calc(100vh - 96px)"
                                                   :else "calc(100vh - 56px)")
                                  :paddingBottom (if (and (not embed?) (get layout-settings :show-footer? true)) 36 0)
                                  :position "relative"}
                          :key (name page)
                          :class "tab-content-enter"}
       [error-boundary/boundary
        (if (and (seq user) (not (permission/page-allowed? user page)))
          [forbidden-page page]
          (case page
            :dashboard [dashboard/dashboard-page]
            :pms-project [pms-project/project-page]
            :pms-dashboard [pms-dashboard/dashboard-page]
            :pms-config [pms-config/config-page]
            :pms-portfolio [pms-portfolio/portfolio-page]
            :pms-external-interfaces [pms-external-interfaces/external-interfaces-page]
            :pms-todo [pms-todo/todo-page]
            :pms-search [pms-search/search-page]
            :pms-targets [pms-targets/targets-page]
            :pms-reports [pms-reports/reports-page]
            :pms-platform [pms-platform/platform-page]
            :pms-notifications [pms-notifications/notifications-page]
            :ai-workbench [ai-workbench/workbench-page]
            :ai-mcp [ai-mcp/mcp-page]
            :pms-presales [pms-presales/presales-page]
            :user [user/user-page]
            :role [role/role-page]
            :menu [menu/menu-page]
            :dept [dept/dept-page]
            :post [post/post-page]
            :notice [notice/notice-page]
            :online [online/online-page]
            :job [job/job-page]
            :profile [profile/profile-page]
            :dict [dict/dict-page]
            :config [config/config-page]
            :oper-log [oper-log/oper-log-page]
            :login-log [login-log/login-log-page]
            :server [server/server-page]
            :cache [cache/cache-page]
            :datasource [datasource/datasource-page]
            :integrant [integrant/integrant-page]
            :swagger [swagger/swagger-page]
            :bpm-todo [bpm-todo/bpm-todo-page]
            :bpm-start [bpm-start/bpm-start-page]
            :bpm-done [bpm-done/bpm-done-page]
            :bpm-copy [bpm-copy/bpm-copy-page]
            :bpm-instance [bpm-instance/bpm-instance-page]
            :leave [leave-page/leave-page]
            :reimburse [reimburse-page/reimburse-page]
            :report [report-page/report-page]
            :bpm-model [bpm-model/bpm-model-page]
            :bpm-model-edit [bpm-model-editor/bpm-model-editor-page]
            :bpm-definition [bpm-definition/bpm-definition-page]
            :bpm-form [bpm-admin/bpm-admin-page {:module "form"}]
            :bpm-category [bpm-admin/bpm-admin-page {:module "category"}]
            :bpm-user-group [bpm-admin/bpm-admin-page {:module "user-group"}]
            :bpm-listener [bpm-admin/bpm-admin-page {:module "listener"}]
            :bpm-expression [bpm-admin/bpm-admin-page {:module "expression"}]
            :bpm-settings [bpm-admin/bpm-admin-page {:module "settings"}]
            :bpm-instance-manager [bpm-ops/instance-manager-page]
            :bpm-task-manager [bpm-ops/task-manager-page]
            :bpm-instance-ops [bpm-ops/instance-ops-page]
            :hrm-employee [hrm/hrm-employee-page]
            :oa-calendar [oa-calendar/oa-calendar-page]
            :oa-meeting [oa-meeting/oa-meeting-page]
            :crm-customer [crm/crm-customer-page]
            [:div {:style {:padding 48 :textAlign "center" :color "#999" :fontSize 16}}
             "页面建设中"]))]

       (when (and (not embed?) (get layout-settings :show-footer? true))
         [:div {:class "app-layout-footer"
                :style {:position "fixed" :left content-left :right 0 :bottom 0
                        :height 36 :display "flex" :alignItems "center" :justifyContent "flex-end"
                        :padding "0 20px" :borderTop (str "1px solid " border-color)
                        :color text-secondary :fontSize 14 :background bg-header :zIndex 10}}
          "Copyright © 2026 红创PMS. All Rights Reserved."])]]]))
