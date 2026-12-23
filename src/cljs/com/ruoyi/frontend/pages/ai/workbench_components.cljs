(ns com.ruoyi.frontend.pages.ai.workbench-components
  "AI 工作台子组件: 会话侧栏、消息气泡、工具调用轨迹、写操作二次确认卡片与能力抽屉."
  (:require
    ["@ant-design/icons" :refer [CheckCircleOutlined CloseCircleOutlined DeleteOutlined
                                 PlusOutlined RobotOutlined ThunderboltOutlined ToolOutlined
                                 UserOutlined]]
    ["antd" :refer [Button Drawer Empty Input Popconfirm Space Tag Tooltip]]
    [com.ruoyi.frontend.pages.ai.markdown-view :as md-view]
    [com.ruoyi.frontend.pages.ai.workbench-logic :as logic]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(defn- session-row
  [s active-id on-select on-delete]
  (let [sid (:session_id s)
        active? (= sid active-id)]
    [:div {:onClick #(on-select sid)
           :style {:display "flex" :alignItems "center" :justifyContent "space-between"
                   :padding "8px 10px" :borderRadius 8 :cursor "pointer" :marginBottom 4
                   :background (if active? "var(--ant-color-primary-bg, #e6f4ff)" "transparent")
                   :color (if active? "var(--ant-color-primary, #1677ff)" "var(--ant-color-text, #1f2937)")}}
     [:span {:style {:flex 1 :overflow "hidden" :textOverflow "ellipsis" :whiteSpace "nowrap"
                     :fontSize 13 :fontWeight (if active? 600 400)}}
      (:title s)]
     [:span {:onClick #(.stopPropagation %)}
      [:> Popconfirm {:title "确定删除该对话？" :onConfirm #(on-delete sid)}
       [:> Button {:type "text" :size "small" :danger true
                   :icon (r/as-element [:> DeleteOutlined])}]]]]))


(defn- quick-prompts-panel
  [on-quick-prompt]
  (let [[grp set-grp!] (hooks/use-state "executive")
        shown (filterv #(= grp (:group %)) logic/quick-prompts)]
    [:div {:style {:borderTop "1px solid var(--ant-color-border-secondary, #e8e8e8)" :padding "10px 12px"}}
     [:div {:style {:display "flex" :justifyContent "space-between" :alignItems "center" :marginBottom 8}}
      [:span {:style {:fontSize 11 :fontWeight 600 :color "var(--ant-color-text-secondary, #64748b)"}} "快捷指令"]
      [:> Space {:size 4}
       (for [[k lbl] [["executive" "管理层"] ["project" "穿透"] ["write" "写入"]]]
         ^{:key k}
         [:> Tag {:color (when (= grp k) "blue") :style {:margin 0 :cursor "pointer" :fontSize 11}
                  :onClick #(set-grp! k)} lbl])]]
     [:div {:style {:display "flex" :flexDirection "column" :gap 6}}
      (for [{:keys [label prompt tag]} shown]
        ^{:key label}
        [:div {:onClick #(on-quick-prompt prompt)
               :style {:padding "6px 8px" :borderRadius 6 :cursor "pointer" :fontSize 12
                       :border "1px solid var(--ant-color-border-secondary, #e8e8e8)"
                       :background "var(--ant-color-fill-quaternary, #fafafa)"
                       :color "var(--ant-color-text-tertiary, #475569)"
                       :display "flex" :justifyContent "space-between" :alignItems "center"}}
         [:span {:style {:overflow "hidden" :textOverflow "ellipsis" :whiteSpace "nowrap"}} label]
         [:> Tag {:style {:margin 0 :fontSize 11}} tag]])]]))


(defn session-sidebar
  "左侧会话列表与 HC-PMS 分组快捷指令栏."
  [{:keys [sessions active-id on-select on-new on-delete on-quick-prompt]}]
  [:div {:style {:width 256 :flexShrink 0
                 :borderRight "1px solid var(--ant-color-border-secondary, #e8e8e8)"
                 :display "flex" :flexDirection "column"
                 :background "var(--ant-color-bg-container, #ffffff)"}}
   [:div {:style {:padding "14px 14px 10px"
                  :borderBottom "1px solid var(--ant-color-border-secondary, #e8e8e8)"}}
    [:> Button {:type "primary" :block true :icon (r/as-element [:> PlusOutlined]) :onClick on-new} "新建对话"]]
   [:div {:style {:flex 1 :overflowY "auto" :padding "8px 10px"}}
    [:div {:style {:fontSize 11 :fontWeight 600 :color "var(--ant-color-text-secondary, #64748b)" :padding "4px 6px"}} "历史会话"]
    (if (seq sessions)
      (for [s sessions] ^{:key (:session_id s)} [session-row s active-id on-select on-delete])
      [:div {:style {:padding "12px 6px" :fontSize 12 :color "var(--ant-color-text-secondary, #64748b)"}} "暂无历史对话"])]
   [quick-prompts-panel on-quick-prompt]])


(defn- tool-trace-item
  [{:keys [tool risk ok? cost_ms arguments data msg]}]
  (let [[expanded? set-expanded!] (hooks/use-state false)
        badge (logic/risk-badge risk)]
    [:div {:style {:marginTop 8 :borderRadius 8 :padding "8px 10px" :fontSize 12
                   :border "1px solid var(--ant-color-border-secondary, #e8e8e8)"
                   :background "var(--ant-color-fill-quaternary, #fafafa)"}}
     [:div {:onClick #(set-expanded! (not expanded?))
            :style {:display "flex" :alignItems "center" :justifyContent "space-between" :cursor "pointer"}}
      [:> Space {:size 6}
       [:> ToolOutlined {:style {:color "var(--ant-color-primary, #1677ff)"}}]
       [:code {:style {:fontWeight 600}} tool]
       [:> Tag {:color (:color badge) :style {:margin 0}} (:label badge)]
       [:> Tag {:color (if ok? "success" "error") :style {:margin 0}} (if ok? "成功" "失败")]]
      [:span {:style {:color "var(--ant-color-text-secondary, #64748b)"}}
       (str (or cost_ms 0) "ms · " (if expanded? "收起" "详情"))]]
     (when expanded?
       [:div {:style {:marginTop 8 :paddingTop 8
                      :borderTop "1px solid var(--ant-color-border-secondary, #e8e8e8)"}}
        (when (seq arguments)
          [:div {:style {:marginBottom 6}}
           [:div {:style {:color "var(--ant-color-text-secondary, #64748b)" :marginBottom 2}} "调用参数："]
           [:pre {:style {:margin 0 :padding 8 :borderRadius 6 :overflowX "auto" :maxHeight 160 :fontSize 11
                          :background "var(--ant-color-bg-container, #ffffff)"}}
            (logic/pretty-json arguments)]])
        [:div {:style {:color "var(--ant-color-text-secondary, #64748b)" :marginBottom 2}} "返回结果："]
        [:pre {:style {:margin 0 :padding 8 :borderRadius 6 :overflowX "auto" :maxHeight 220 :fontSize 11
                       :background "var(--ant-color-bg-container, #ffffff)"}}
         (if ok? (logic/pretty-json data) (or msg "调用失败"))]])]))


(defn- pending-action-card
  [{:keys [message-id action busy? on-confirm on-reject]}]
  (let [risk (logic/risk-badge (:risk action))
        st (logic/action-status-badge (:status action))
        pending? (= "pending" (:status action))]
    [:div {:style {:marginTop 10 :padding 12 :borderRadius 10
                   :border "1px solid var(--ant-color-primary-border, #91caff)"
                   :background "var(--ant-color-primary-bg, #e6f4ff)"}}
     [:div {:style {:display "flex" :alignItems "center" :justifyContent "space-between" :marginBottom 8}}
      [:> Space {:size 6}
       [:> ThunderboltOutlined {:style {:color "var(--ant-color-primary, #1677ff)"}}]
       [:strong {:style {:color "var(--ant-color-text, #1f2937)"}} (or (:title action) (:tool action))]
       [:> Tag {:color (:color risk)} (:label risk)]]
      [:> Tag {:color (:color st)} (:label st)]]
     [:div {:style {:fontSize 12.5 :color "var(--ant-color-text-tertiary, #475569)" :marginBottom 8}}
      (str "目标工具：" (:tool action) " — " (or (:summary action) ""))]
     [:pre {:style {:margin "0 0 10px" :padding 8 :borderRadius 6 :fontSize 11.5
                    :overflowX "auto" :maxHeight 180
                    :background "var(--ant-color-bg-container, #ffffff)"}}
      (logic/pretty-json (:arguments action))]
     (when pending?
       [:> Space
        [:> Button {:type "primary" :size "small" :loading busy?
                    :icon (r/as-element [:> CheckCircleOutlined])
                    :onClick #(on-confirm message-id)}
         "确认执行"]
        [:> Button {:size "small" :disabled busy?
                    :icon (r/as-element [:> CloseCircleOutlined])
                    :onClick #(on-reject message-id)}
         "取消操作"]])]))


(defn- avatar-badge
  [user?]
  [:div {:style {:width 32 :height 32 :borderRadius "50%" :flexShrink 0
                 :background (if user? "var(--ant-color-fill-tertiary, #f5f7fa)" "var(--ant-color-primary-bg, #e6f4ff)")
                 :color (if user? "var(--ant-color-text-tertiary, #475569)" "var(--ant-color-primary, #1677ff)")
                 :display "flex" :alignItems "center" :justifyContent "center"}}
   (if user? [:> UserOutlined] [:> RobotOutlined])])


(defn message-bubble
  "单条对话消息渲染 (含矢量图表、追问胶囊、Markdown 表格、工具轨迹与待确认卡片)."
  [{:keys [msg busy? on-confirm on-reject on-pick]}]
  (let [user? (= "user" (:role msg))
        traces (:tool_calls msg)
        pending (:pending_action msg)
        box-style (if user?
                    {:padding "10px 14px" :borderRadius 12 :whiteSpace "pre-wrap"
                     :lineHeight 1.65 :fontSize 13.5 :wordBreak "break-word"
                     :background "var(--ant-color-primary, #1677ff)" :color "#ffffff"
                     :boxShadow "0 1px 2px rgba(0,0,0,0.06)"}
                    {:padding "12px 16px" :borderRadius 12
                     :background "var(--ant-color-bg-container, #ffffff)"
                     :color "var(--ant-color-text, #1f2937)"
                     :border "1px solid var(--ant-color-border-secondary, #e8e8e8)"
                     :boxShadow "0 1px 3px rgba(15,23,42,0.05)"})]
    [:div {:style {:display "flex" :justifyContent (if user? "flex-end" "flex-start")
                   :marginBottom 16 :gap 10}}
     (when-not user? [avatar-badge false])
     [:div {:style {:maxWidth (if user? "75%" "90%") :minWidth (if user? 120 320) :width (when-not user? "90%")}}
      [:div {:style box-style}
       (if user?
         (:content msg)
         [md-view/render-markdown (:content msg) {:on-pick on-pick}])]
      (when (seq traces)
        [:div (for [[idx tr] (map-indexed vector traces)]
                ^{:key (str (:message_id msg) "-" idx)} [tool-trace-item tr])])
      (when pending
        [pending-action-card {:message-id (:message_id msg) :action pending :busy? busy?
                              :on-confirm on-confirm :on-reject on-reject}])]
     (when user? [avatar-badge true])]))


(defn- drawer-tool-card
  [t on-pick on-close]
  (let [risk (logic/risk-badge (:risk t))]
    [:div {:style {:padding "10px 12px" :borderRadius 8
                   :border "1px solid var(--ant-color-border-secondary, #e8e8e8)"
                   :background "var(--ant-color-fill-quaternary, #fafafa)"}}
     [:div {:style {:display "flex" :justifyContent "space-between" :alignItems "center" :marginBottom 4}}
      [:strong {:style {:fontSize 13 :color "var(--ant-color-text, #1f2937)"}} (:title t)]
      [:> Space {:size 4}
       [:> Tag {:color (:color risk) :style {:margin 0}} (:label risk)]
       [:> Tag {:style {:margin 0}} (:module t)]]]
     [:div {:style {:fontSize 11.5 :color "var(--ant-color-text-secondary, #64748b)" :marginBottom 4}}
      [:code (:name t)]]
     [:div {:style {:fontSize 12 :color "var(--ant-color-text-tertiary, #475569)"}} (:description t)]
     (when on-pick
       [:div {:style {:marginTop 6 :textAlign "right"}}
        [:> Tooltip {:title "填入输入框试用"}
         [:> Button {:type "link" :size "small" :style {:padding 0}
                     :onClick #(do (on-pick (str "请调用 " (:name t) "：" (:title t))) (on-close))}
          "在工作台试用"]]])]))


(defn tools-drawer
  "右侧可折叠 MCP 工具能力目录抽屉."
  [{:keys [open? tools read-only-count on-close on-pick]}]
  (let [[kw set-kw!] (hooks/use-state "")
        filtered (logic/filter-tools tools kw "all")]
    [:> Drawer {:title (str "可用 MCP 工具能力（" (count tools) " 项 · 只读 " (or read-only-count 0) " 项）")
                :open open?
                :width 420
                :destroyOnHidden true
                :onClose on-close}
     [:> Input {:placeholder "搜索工具名称或说明..." :allowClear true :style {:marginBottom 12}
                :onChange #(set-kw! (.. % -target -value))}]
     (if (seq filtered)
       [:div {:style {:display "flex" :flexDirection "column" :gap 8}}
        (for [t filtered]
          ^{:key (:name t)} [drawer-tool-card t on-pick on-close])]
       [:> Empty {:description "未找到匹配工具"}])]))
