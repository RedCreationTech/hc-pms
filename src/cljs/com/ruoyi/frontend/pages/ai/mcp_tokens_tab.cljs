(ns com.ruoyi.frontend.pages.ai.mcp-tokens-tab
  "MCP 服务端接入指南与个人访问令牌面板 (复用 profile-mcp 的 sys_api_token 体系)."
  (:require
    ["@ant-design/icons" :refer [CopyOutlined]]
    ["antd" :refer [Button Card Space Tag]]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.api :as api]
    [com.ruoyi.frontend.pages.ai.workbench-logic :as logic]
    [com.ruoyi.frontend.pages.profile-mcp :as profile-mcp]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(defn- copy-text!
  [text label]
  (when (and (exists? js/navigator) (.-clipboard js/navigator))
    (-> (.writeText (.-clipboard js/navigator) text)
        (.then #(antd/success! (str "已复制" label)))
        (.catch #(antd/error! "复制失败，请手动复制")))))


(defn- guide-card
  [guide]
  (let [[client set-client!] (hooks/use-state :opencode)
        snippet (logic/mcp-snippet-json guide client)]
    [:> Card {:size "small" :style {:marginBottom 16}
              :title "MCP Streamable HTTP 外部大模型接入指南"
              :extra (r/as-element
                       [:> Space
                        [:> Tag {:color "blue"} (str "协议 " (or (:protocol_version guide) "2025-03-26"))]
                        [:> Tag {:color "green"} (str "已暴露 " (or (:tool_count guide) 0) " 工具（只读 " (or (:read_only_count guide) 0) "）")]])}
     [:div {:style {:display "flex" :alignItems "center" :justifyContent "space-between"
                    :padding "8px 12px" :borderRadius 8 :marginBottom 12
                    :background "var(--ant-color-fill-quaternary, #fafafa)"
                    :border "1px solid var(--ant-color-border-secondary, #e8e8e8)"}}
      [:span {:style {:fontSize 13}}
       "MCP 端点地址：" [:code {:style {:fontWeight 600}} (or (:endpoint guide) "/api/mcp")]]
      [:> Button {:size "small" :icon (r/as-element [:> CopyOutlined])
                  :onClick #(copy-text! (or (:endpoint guide) "") "端点地址")}
       "复制地址"]]
     [:div {:style {:display "flex" :justifyContent "space-between" :alignItems "center" :marginBottom 8}}
      [:> Space
       (for [[k label] [[:opencode "OpenCode"] [:cursor "Cursor"] [:claude-desktop "Claude Desktop"]]]
         ^{:key k}
         [:> Button {:size "small" :type (if (= client k) "primary" "default")
                     :onClick #(set-client! k)}
          label])]
      [:> Button {:size "small" :icon (r/as-element [:> CopyOutlined])
                  :onClick #(copy-text! snippet "客户端配置")}
       "复制配置 JSON"]]
     [:pre {:style {:margin 0 :padding 12 :borderRadius 8 :fontSize 12 :overflowX "auto"
                    :background "var(--ant-color-fill-quaternary, #fafafa)"
                    :border "1px solid var(--ant-color-border-secondary, #e8e8e8)"}}
      snippet]]))


(defn tab-panel
  "MCP 接入指南与个人令牌管理标签页."
  []
  (let [[guide set-guide!] (hooks/use-state nil)]
    (hooks/use-effect
      (fn []
        (api/ai-mcp-guide
          (fn [res] (when (= 200 (:code res)) (set-guide! (:data res))))
          (fn [_] nil))
        js/undefined)
      [])
    [:div
     [guide-card guide]
     [:> Card {:size "small" :title "个人访问令牌 (PAT · hcpms_pat_*)"}
      [profile-mcp/mcp-token-panel]]]))
