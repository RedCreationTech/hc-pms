(ns com.ruoyi.frontend.pages.ai.mcp
  "MCP 能力开放与大模型配置主页面 (接入指南与令牌、能力目录与调试、模型配置、调用审计)."
  (:require
    ["antd" :refer [Card Tabs]]
    [com.ruoyi.frontend.pages.ai.mcp-providers-tab :as providers-tab]
    [com.ruoyi.frontend.pages.ai.mcp-tokens-tab :as tokens-tab]
    [com.ruoyi.frontend.pages.ai.mcp-tools-tab :as tools-tab]
    [com.ruoyi.frontend.permission :as permission]
    [reagent.core :as r]))


(defn mcp-page
  "MCP 与模型管理主页面."
  []
  (let [items (cond-> [{:key "tokens" :label "MCP 接入与令牌" :children (r/as-element [tokens-tab/tab-panel])}
                       {:key "tools" :label "MCP 能力目录与调试" :children (r/as-element [tools-tab/tools-tab])}]
                (permission/permitted? "ai:provider:list")
                (conj {:key "providers" :label "大模型配置" :children (r/as-element [providers-tab/tab-panel])})
                (permission/permitted? "ai:audit:list")
                (conj {:key "logs" :label "调用审计日志" :children (r/as-element [tools-tab/logs-tab])}))]
    [:div {:style {:padding 12}}
     [:> Card {:title "MCP 能力开放与大模型配置"}
      [:> Tabs {:items (clj->js items) :destroyOnHidden true}]]]))
