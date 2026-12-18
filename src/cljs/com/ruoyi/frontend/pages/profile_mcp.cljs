(ns com.ruoyi.frontend.pages.profile-mcp
  "个人中心 — MCP / API 个人访问令牌管理与客户端接入指南."
  (:require
    ["@ant-design/icons" :refer [CopyOutlined DeleteOutlined KeyOutlined PlusOutlined ReloadOutlined]]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.api :as api]
    [com.ruoyi.frontend.components.time-format :as tf]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(defn- copy-text!
  [text label]
  (if (and js/navigator (.-clipboard js/navigator))
    (-> (.writeText (.-clipboard js/navigator) text)
        (.then #(antd/success! (str "已复制" label)))
        (.catch #(antd/error! "复制失败，请手动选中复制")))
    (antd/warning! "当前浏览器不支持自动剪贴板，请手动复制")))


(defn- mcp-url
  [endpoint]
  (let [origin (if (and js/window (.-location js/window))
                 (.-origin (.-location js/window))
                 "http://localhost:3000")]
    (str origin (or endpoint "/api/mcp"))))


(defn- mcp-config-snippet
  [endpoint raw-token]
  (js/JSON.stringify
    (clj->js {:mcpServers {:hc-pms {:url     (mcp-url endpoint)
                                    :headers {:Authorization (str "Bearer " (or raw-token "<你的个人令牌>"))}}}})
    nil 2))


(defn- scope-tag
  [scope]
  (if (= "read_write" scope)
    [antd/tag {:color "blue"} "可读写"]
    [antd/tag {:color "green"} "仅只读"]))


(defn- status-tag
  [status]
  (case status
    "active"  [antd/tag {:color "success"} "生效中"]
    "revoked" [antd/tag {:color "default"} "已吊销"]
    "expired" [antd/tag {:color "warning"} "已过期"]
    [antd/tag (or status "-")]))


(defn- created-token-banner
  [created endpoint on-close]
  (let [raw (:token created)
        snippet (mcp-config-snippet endpoint raw)]
    [antd/alert
     {:type        "success"
      :showIcon    true
      :closable    true
      :onClose     on-close
      :style       {:marginBottom 16}
      :message     (r/as-element [:span {:style {:fontWeight 600}} "新令牌已生成（仅此一次显示明文，请立即复制保存）"])
      :description (r/as-element
                     [:div {:style {:marginTop 8}}
                      [:div {:style {:display "flex" :alignItems "center" :gap 8 :marginBottom 10 :flexWrap "wrap"}}
                       [:code {:style {:padding "4px 10px" :background "#f5f5f5" :borderRadius 4 :fontSize 13 :wordBreak "break-all"}}
                        raw]
                       [antd/button {:size "small" :type "primary" :icon (r/as-element [:> CopyOutlined])
                                     :on-click #(copy-text! raw "个人令牌")}
                        "复制令牌"]
                       [antd/button {:size "small" :icon (r/as-element [:> CopyOutlined])
                                     :on-click #(copy-text! snippet " MCP 客户端配置")}
                        "复制 MCP 配置 JSON"]]
                      [:pre {:style {:margin 0 :padding "10px 12px" :background "#0f172a" :color "#e2e8f0"
                                     :borderRadius 6 :fontSize 12 :overflowX "auto"}}
                       snippet]])}]))


(defn- create-token-modal
  [open? on-cancel on-created]
  (let [[form] (antd/form-use-form)
        [saving? set-saving!] (hooks/use-state false)]
    [antd/modal
     {:title       "创建 MCP / API 个人令牌"
      :open        open?
      :confirmLoading saving?
      :destroyOnHidden true
      :onCancel    on-cancel
      :onOk        #(.submit form)
      :okText      "创建"
      :cancelText  "取消"}
     [antd/form
      {:form          form
       :layout        "vertical"
       :initialValues (clj->js {:scope_mode "read_only" :expires_days 90})
       :onFinish      (fn [vals]
                        (let [v (js->clj vals :keywordize-keys true)
                              payload (cond-> {:name (:name v)
                                               :scope_mode (:scope_mode v)}
                                        (and (:expires_days v) (pos? (:expires_days v)))
                                        (assoc :expires_days (:expires_days v)))]
                          (set-saving! true)
                          (api/create-profile-token
                            payload
                            (fn [resp]
                              (set-saving! false)
                              (.resetFields form)
                              (on-created (:data resp)))
                            (fn [err]
                              (set-saving! false)
                              (antd/error! (or (:msg err) "创建令牌失败"))))))}
      [antd/form-item {:label "令牌名称" :name "name"
                       :rules [{:required true :message "请输入便于识别的令牌名称，例如 Cursor / Antigravity"}]}
       [antd/input {:placeholder "例如：Antigravity 日常查询、Cursor 开发助手" :maxLength 100}]]
      [antd/form-item {:label "权限范围" :name "scope_mode"
                       :extra "令牌实际能力取“您当前实时 RBAC 权限”与“令牌范围”的交集，绝不越权。"}
       [antd/radio-group
        [antd/radio {:value "read_only"} "仅只读（推荐：查项目/排程/齐套/风险/四算/待办）"]
        [antd/radio {:value "read_write"} "可读写（额外开放登记风险/问题与填报工时）"]]]
      [antd/form-item {:label "有效期" :name "expires_days"}
       [antd/select {:options (clj->js [{:value 30 :label "30 天"}
                                        {:value 90 :label "90 天（推荐）"}
                                        {:value 365 :label "365 天"}
                                        {:value 0 :label "永不过期"}])}]]]]))


(defn mcp-token-panel
  "个人中心 MCP / API 令牌管理面板."
  []
  (let [[data set-data!] (hooks/use-state nil)
        [loading? set-loading!] (hooks/use-state false)
        [modal-open? set-modal-open!] (hooks/use-state false)
        [created set-created!] (hooks/use-state nil)
        [show-tools? set-show-tools!] (hooks/use-state false)
        load! (fn []
                (set-loading! true)
                (api/list-profile-tokens
                  (fn [resp]
                    (set-loading! false)
                    (set-data! (:data resp)))
                  (fn [err]
                    (set-loading! false)
                    (antd/error! (or (:msg err) "加载令牌列表失败")))))]
    (hooks/use-effect
      (fn [] (load!) js/undefined)
      [])
    (let [endpoint (or (:mcp_endpoint data) "/api/mcp")
          rows (or (:rows data) [])
          ro-tools (or (:read_only_tools data) [])
          rw-tools (or (:read_write_tools data) [])]
      [:div
       ;; 顶部接入说明条
       [:div {:style {:display "flex" :justifyContent "space-between" :alignItems "center"
                      :flexWrap "wrap" :gap 12 :padding "12px 16px" :marginBottom 16
                      :background "#f8fafc" :border "1px solid #e2e8f0" :borderRadius 8}}
        [:div
         [:div {:style {:fontSize 13 :fontWeight 600 :color "#0f172a" :marginBottom 4}}
          [:> KeyOutlined {:style {:marginRight 6 :color "#1677ff"}}]
          "MCP Streamable HTTP 接入地址"]
         [:div {:style {:display "flex" :alignItems "center" :gap 8 :flexWrap "wrap"}}
          [:code {:style {:fontSize 12.5 :color "#1d4ed8"}} (mcp-url endpoint)]
          [antd/button {:type "link" :size "small" :style {:padding 0}
                        :icon (r/as-element [:> CopyOutlined])
                        :on-click #(copy-text! (mcp-url endpoint) " MCP 地址")}
           "复制地址"]
          [antd/tag {:color "blue"} (str "当前账号可见工具：只读 " (count ro-tools) " / 读写 " (count rw-tools) " 个")]
          [antd/button {:type "link" :size "small" :style {:padding 0}
                        :on-click #(set-show-tools! (not show-tools?))}
           (if show-tools? "收起工具清单" "查看我的可用工具")]]]
        [antd/space
         [antd/button {:icon (r/as-element [:> ReloadOutlined]) :loading loading? :on-click load!} "刷新"]
         [antd/button {:type "primary" :icon (r/as-element [:> PlusOutlined])
                       :on-click #(set-modal-open! true)}
          "创建个人令牌"]]]

       ;; 当前用户可见工具清单预览
       (when show-tools?
         [:div {:style {:marginBottom 16 :padding "12px 14px" :background "#fafafa"
                        :border "1px solid #f0f0f0" :borderRadius 6 :maxHeight 220 :overflowY "auto"}}
          [:div {:style {:fontSize 12 :color "#64748b" :marginBottom 8}}
           "以下为您当前 RBAC 角色授权可见的 MCP 工具（AI 客户端调用 tools/list 时会自动按此列表裁剪）："]
          (for [t rw-tools]
            ^{:key (:name t)}
            [:div {:style {:fontSize 12.5 :lineHeight "22px" :marginBottom 4}}
             [:code {:style {:fontWeight 600 :color "#0f172a" :marginRight 8}} (:name t)]
             [:span {:style {:color "#475569"}} (:description t)]])])

       ;; 新建成功一次性明文与配置提示
       (when created
         [created-token-banner created endpoint #(set-created! nil)])

       ;; 令牌列表
       [antd/table
        {:rowKey     "token_id"
         :size       "small"
         :loading    loading?
         :pagination false
         :dataSource (clj->js rows)
         :locale     {:emptyText "暂未创建个人令牌，点击右上角「创建个人令牌」即可接入外部 AI 客户端"}
         :columns
         (clj->js
           [{:title "名称" :dataIndex "name" :width 170}
            {:title "前缀" :dataIndex "token_prefix" :width 175
             :render (fn [v] (r/as-element [:code {:style {:fontSize 12}} (str v "...")]))}
            {:title "范围" :dataIndex "scope_mode" :width 90
             :render (fn [v] (r/as-element [scope-tag v]))}
            {:title "状态" :dataIndex "status" :width 85
             :render (fn [v] (r/as-element [status-tag v]))}
            {:title "最近使用" :dataIndex "last_used_at" :width 155
             :render (fn [v] (if (seq v) (tf/fmt-time v) "尚未使用"))}
            {:title "过期时间" :dataIndex "expires_at" :width 155
             :render (fn [v] (if (seq v) (tf/fmt-time v) "永不过期"))}
            {:title "操作" :width 85
             :render (fn [_ ^js rec]
                       (let [st (.-status rec)
                             tid (.-token_id rec)]
                         (if (= "active" st)
                           (r/as-element
                             [antd/popconfirm
                              {:title "确定立即吊销该令牌？吊销后已配置的 AI 客户端将立刻失效。"
                               :okText "确认吊销" :cancelText "取消"
                               :onConfirm (fn []
                                            (api/revoke-profile-token
                                              tid
                                              (fn [_]
                                                (antd/success! "令牌已吊销")
                                                (load!))
                                              (fn [err]
                                                (antd/error! (or (:msg err) "吊销失败")))))}
                              [antd/button {:type "link" :danger true :size "small"
                                            :icon (r/as-element [:> DeleteOutlined])}
                               "吊销"]])
                           (r/as-element [:span {:style {:color "#94a3b8"}} "—"]))))}])}]

       [create-token-modal modal-open?
        #(set-modal-open! false)
        (fn [tok]
          (set-modal-open! false)
          (set-created! tok)
          (load!))]])))
