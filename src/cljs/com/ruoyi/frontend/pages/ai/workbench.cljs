(ns com.ruoyi.frontend.pages.ai.workbench
  "AI 自然语言工作台页面 (会话管理、GFM 表格回复、工具透明轨迹与写操作二次确认)."
  (:require
    ["@ant-design/icons" :refer [RobotOutlined SendOutlined SettingOutlined ToolOutlined]]
    ["antd" :refer [Button Card Input Space Switch Tag Tooltip]]
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.api :as api]
    [com.ruoyi.frontend.pages.ai.workbench-components :as comp]
    [com.ruoyi.frontend.pages.ai.workbench-logic :as logic]
    [com.ruoyi.frontend.permission :as permission]
    [re-frame.core :as rf]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(defn- empty-welcome
  [{:keys [on-pick]}]
  [:div {:style {:maxWidth 700 :margin "32px auto" :textAlign "center"}}
   [:div {:style {:width 56 :height 56 :borderRadius 16 :margin "0 auto 14px"
                  :background "var(--ant-color-primary-bg, #e6f4ff)"
                  :color "var(--ant-color-primary, #1677ff)"
                  :display "flex" :alignItems "center" :justifyContent "center" :fontSize 28}}
    [:> RobotOutlined]]
   [:h2 {:style {:margin "0 0 8px" :color "var(--ant-color-text, #1f2937)"}} "HC-PMS AI 智能工作台"]
   [:p {:style {:color "var(--ant-color-text-secondary, #64748b)" :marginBottom 22 :fontSize 13.5}}
    "用自然语言完成项目驾驶舱巡检、治理风险与问题穿透、受控登记及全局检索，严格遵循当前账号实时 RBAC 与项目成员权限。"]
   (let [render-cards (fn [items color]
                        [:div {:style {:display "grid" :gridTemplateColumns "repeat(2, 1fr)" :gap 10 :textAlign "left"}}
                         (for [{:keys [label prompt tag]} items]
                           ^{:key label}
                           [:div {:onClick #(on-pick prompt)
                                  :style {:padding "12px 14px" :borderRadius 10 :cursor "pointer"
                                          :border "1px solid var(--ant-color-border-secondary, #e8e8e8)"
                                          :background "var(--ant-color-bg-container, #ffffff)"
                                          :boxShadow "0 1px 2px rgba(0,0,0,0.04)"}}
                            [:div {:style {:display "flex" :justifyContent "space-between" :alignItems "center" :marginBottom 4}}
                             [:strong {:style {:fontSize 13 :color "var(--ant-color-text, #1f2937)"}} label]
                             [:> Tag {:color color :style {:margin 0}} tag]]
                            [:div {:style {:fontSize 12 :color "var(--ant-color-text-secondary, #64748b)"}} prompt]])])]
     [:div {:style {:display "grid" :gap 14 :textAlign "left"}}
      [:div
       [:div {:style {:fontSize 12 :fontWeight 600 :color "#2563eb" :marginBottom 8}} "管理层经营洞察（可视化图表）"]
       (render-cards (filterv #(= "executive" (:group %)) logic/quick-prompts) "blue")]
      [:div
       [:div {:style {:fontSize 12 :fontWeight 600 :color "#475569" :marginBottom 8}} "项目穿透与受控操作"]
       (render-cards (take 4 (remove #(= "executive" (:group %)) logic/quick-prompts)) "default")]])])


(defn- workbench-header
  [{:keys [provider confirm-write? set-confirm-write! tool-count on-open-tools]}]
  [:div {:style {:padding "12px 18px"
                 :borderBottom "1px solid var(--ant-color-border-secondary, #e8e8e8)"
                 :display "flex" :alignItems "center" :justifyContent "space-between"
                 :background "var(--ant-color-bg-container, #ffffff)"}}
   [:> Space {:size 10}
    [:strong {:style {:fontSize 15 :color "var(--ant-color-text, #1f2937)"}} "AI 自然语言工作台"]
    [:> Tag {:color (if (= "openai" (:provider_type provider)) "green" "blue")}
     (or (:provider_name provider) "内置自然语言引擎")]]
   [:> Space {:size 12}
    [:> Tooltip {:title "开启后，登记风险/问题或填报工时等写操作在落库前会弹出确认卡片"}
     [:> Space {:size 6}
      [:span {:style {:fontSize 12.5 :color "var(--ant-color-text-secondary, #64748b)"}} "写操作二次确认"]
      [:> Switch {:size "small" :checked confirm-write? :onChange set-confirm-write!}]]]
    [:> Button {:size "small" :icon (r/as-element [:> ToolOutlined]) :onClick on-open-tools}
     (str "可用能力 (" tool-count ")")]
    (when (permission/permitted? "ai:mcp:list")
      [:> Button {:size "small" :icon (r/as-element [:> SettingOutlined])
                  :onClick #(do (rf/dispatch [:navigate :ai-mcp])
                                (rf/dispatch [:tabs/add :ai-mcp "MCP 与模型" "LinkOutlined"]))}
       "MCP 与模型"])]])


(defn- composer-bar
  [{:keys [draft set-draft! sending? on-send]}]
  (let [TextArea (.-TextArea Input)]
    [:div {:style {:padding "12px 18px"
                   :borderTop "1px solid var(--ant-color-border-secondary, #e8e8e8)"
                   :background "var(--ant-color-bg-container, #ffffff)"}}
     [:div {:style {:display "flex" :gap 10 :alignItems "flex-end"}}
      [:> TextArea {:value draft
                    :autoSize #js {:minRows 2 :maxRows 5}
                    :placeholder "输入自然语言指令，如：查看项目驾驶舱概览 / 为 DEMO-SEED-04 登记风险：...（Enter 发送，Shift+Enter 换行）"
                    :disabled sending?
                    :onChange #(set-draft! (.. % -target -value))
                    :onKeyDown (fn [^js e]
                                 (when (and (= "Enter" (.-key e))
                                            (not (.-shiftKey e))
                                            (not (.. e -nativeEvent -isComposing)))
                                   (.preventDefault e)
                                   (on-send)))}]
      [:> Button {:type "primary" :loading sending? :style {:height 54 :padding "0 20px"}
                  :icon (r/as-element [:> SendOutlined]) :onClick on-send}
       "发送"]]]))


(defn- fetch-session-messages!
  [sid set-active-sid! set-messages!]
  (set-active-sid! sid)
  (api/ai-list-messages
    sid
    (fn [res] (when (= 200 (:code res)) (set-messages! (or (:data res) []))))
    (fn [err] (antd/error! (or (:msg err) "加载历史消息失败")))))


(defn- handle-action!
  [api-fn ok-msg mid set-busy! set-messages!]
  (set-busy! true)
  (api-fn
    mid
    (fn [res]
      (set-busy! false)
      (if (= 200 (:code res))
        (let [updated (:data res)]
          (antd/success! ok-msg)
          (set-messages! (fn [prev] (mapv #(if (= (:message_id %) (:message_id updated)) updated %) prev))))
        (antd/error! (or (:msg res) "操作失败"))))
    (fn [err]
      (set-busy! false)
      (antd/error! (or (:msg err) "操作失败")))))


(defn- send-chat-turn!
  [{:keys [text active-sid confirm-write? sending? set-sending! set-draft!
           set-active-sid! set-provider! set-messages! reload-sessions!]}]
  (let [q (str/trim (str (or text "")))]
    (when (and (seq q) (not sending?))
      (set-sending! true)
      (set-draft! "")
      (api/ai-send-chat
        {:session_id active-sid :message q :confirm_write confirm-write?}
        (fn [res]
          (set-sending! false)
          (if (= 200 (:code res))
            (let [{:keys [session user_message assistant_message provider]} (:data res)]
              (set-active-sid! (:session_id session))
              (when provider (set-provider! provider))
              (set-messages! (fn [prev] (conj (vec prev) user_message assistant_message)))
              (reload-sessions! false))
            (antd/error! (or (:msg res) "发送失败"))))
        (fn [err]
          (set-sending! false)
          (antd/error! (or (:msg err) "发送失败")))))))


(defn- use-workbench-state
  []
  (let [[sessions set-sessions!] (hooks/use-state [])
        [active-sid set-active-sid!] (hooks/use-state nil)
        [messages set-messages!] (hooks/use-state [])
        [provider set-provider!] (hooks/use-state nil)
        [tools-info set-tools-info!] (hooks/use-state {:tools [] :read_only_count 0})
        reload-sessions! (fn [select-first?]
                           (api/ai-list-sessions
                             (fn [res]
                               (when (= 200 (:code res))
                                 (let [rows (or (:data res) [])]
                                   (set-sessions! rows)
                                   (when (and select-first? (seq rows))
                                     (fetch-session-messages! (:session_id (first rows)) set-active-sid! set-messages!)))))
                             (fn [_] nil)))]
    (hooks/use-effect
      (fn []
        (reload-sessions! true)
        (api/ai-active-provider (fn [res] (when (= 200 (:code res)) (set-provider! (:data res)))) (fn [_] nil))
        (api/ai-workbench-tools (fn [res] (when (= 200 (:code res)) (set-tools-info! (:data res)))) (fn [_] nil))
        js/undefined)
      [])
    {:sessions sessions :active-sid active-sid :set-active-sid! set-active-sid!
     :messages messages :set-messages! set-messages! :provider provider :set-provider! set-provider!
     :tools-info tools-info :reload-sessions! reload-sessions!}))


(defn- delete-session!
  [st sid]
  (api/ai-delete-session sid
    (fn [res]
      (when (= 200 (:code res))
        (antd/success! "已删除对话")
        (when (= sid (:active-sid st)) ((:set-active-sid! st) nil) ((:set-messages! st) []))
        ((:reload-sessions! st) false)))
    (fn [err] (antd/error! (or (:msg err) "删除失败")))))


(defn- message-pane
  [{:keys [messages action-busy? set-action-busy! set-messages! on-pick end-ref]}]
  [:div {:style {:flex 1 :overflowY "auto" :padding "18px 22px"}}
   (if (seq messages)
     [:div
      (for [m messages]
        ^{:key (:message_id m)}
        [comp/message-bubble
         {:msg m :busy? action-busy? :on-pick on-pick
          :on-confirm #(handle-action! api/ai-confirm-action "操作已确认并真实执行" % set-action-busy! set-messages!)
          :on-reject #(handle-action! api/ai-reject-action "已取消该操作" % set-action-busy! set-messages!)}])
      [:div {:ref end-ref}]]
     [empty-welcome {:on-pick on-pick}])])


(defn workbench-page
  "AI 工作台主页面."
  []
  (let [st (use-workbench-state)
        [draft set-draft!] (hooks/use-state "")
        [sending? set-sending!] (hooks/use-state false)
        [action-busy? set-action-busy!] (hooks/use-state false)
        [confirm-write? set-confirm-write!] (hooks/use-state true)
        [drawer-open? set-drawer-open!] (hooks/use-state false)
        end-ref (hooks/use-ref nil)
        send! (fn [t]
                (send-chat-turn! (assoc st :text t :confirm-write? confirm-write?
                                        :sending? sending? :set-sending! set-sending! :set-draft! set-draft!)))]
    (hooks/use-effect
      (fn [] (when-let [el (.-current end-ref)] (.scrollIntoView el #js {:behavior "smooth"})) js/undefined)
      [(count (:messages st))])
    [:div {:style {:padding 12}}
     [:> Card {:styles {:body {:padding 0 :height "calc(100vh - 160px)" :display "flex" :overflow "hidden"}}}
      [comp/session-sidebar
       {:sessions (:sessions st) :active-id (:active-sid st)
        :on-select #(fetch-session-messages! % (:set-active-sid! st) (:set-messages! st))
        :on-new (fn [] ((:set-active-sid! st) nil) ((:set-messages! st) []))
        :on-delete #(delete-session! st %) :on-quick-prompt send!}]
      [:div {:style {:flex 1 :display "flex" :flexDirection "column" :minWidth 0
                     :background "var(--ant-color-fill-quaternary, #fafafa)"}}
       [workbench-header {:provider (:provider st) :confirm-write? confirm-write? :set-confirm-write! set-confirm-write!
                          :tool-count (count (get-in st [:tools-info :tools])) :on-open-tools #(set-drawer-open! true)}]
       [message-pane {:messages (:messages st) :action-busy? action-busy? :set-action-busy! set-action-busy!
                      :set-messages! (:set-messages! st) :on-pick send! :end-ref end-ref}]
       [composer-bar {:draft draft :set-draft! set-draft! :sending? sending? :on-send #(send! draft)}]]
      [comp/tools-drawer {:open? drawer-open? :tools (get-in st [:tools-info :tools])
                          :read-only-count (get-in st [:tools-info :read_only_count])
                          :on-close #(set-drawer-open! false) :on-pick set-draft!}]]]))
