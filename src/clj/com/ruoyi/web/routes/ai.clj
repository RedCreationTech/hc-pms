(ns com.ruoyi.web.routes.ai
  "AI 工作台与 MCP 管理路由 (/api/ai/*), 全接口强制登录与实时 RBAC :perms 校验."
  (:require
    [com.ruoyi.web.controllers.ai :as ai-ctrl]
    [com.ruoyi.web.middleware.auth :as auth]
    [com.ruoyi.web.middleware.authz :as authz]))


(defn- workbench-routes
  [opts]
  [["/workbench"
    ["/sessions" {:get {:perms "ai:workbench:use" :summary "AI 对话会话列表"
                        :handler (partial ai-ctrl/list-sessions opts)}
                  :post {:perms "ai:workbench:use" :summary "新建 AI 对话会话"
                         :handler (partial ai-ctrl/create-session opts)}}]
    ["/sessions/:id" {:delete {:perms "ai:workbench:use" :summary "删除 AI 对话会话"
                               :handler (partial ai-ctrl/delete-session opts)}}]
    ["/sessions/:id/messages" {:get {:perms "ai:workbench:use" :summary "查询会话消息历史"
                                     :handler (partial ai-ctrl/list-messages opts)}}]
    ["/chat" {:post {:perms "ai:workbench:use" :summary "发送自然语言指令"
                     :handler (partial ai-ctrl/chat opts)}}]
    ["/actions/:id/confirm" {:post {:perms "ai:workbench:use" :summary "确认执行待办 AI 变更操作"
                                    :handler (partial ai-ctrl/confirm-action opts)}}]
    ["/actions/:id/reject" {:post {:perms "ai:workbench:use" :summary "取消待办 AI 变更操作"
                                   :handler (partial ai-ctrl/reject-action opts)}}]
    ["/active-provider" {:get {:perms "ai:workbench:use" :summary "当前生效模型概览"
                               :handler (partial ai-ctrl/active-provider opts)}}]
    ["/tools" {:get {:perms "ai:workbench:use" :summary "当前用户可用 AI 工具目录"
                     :handler (partial ai-ctrl/list-tools opts)}}]]])


(defn- admin-routes
  [opts]
  [["/guide" {:get {:perms "ai:mcp:list" :summary "MCP 接入配置指南"
                    :handler (partial ai-ctrl/guide opts)}}]
   ["/tools" {:get {:perms "ai:mcp:list" :summary "MCP 工具能力目录"
                    :handler (partial ai-ctrl/list-tools opts)}}]
   ["/tools/invoke" {:post {:perms "ai:mcp:invoke" :summary "在线试运行 MCP 工具"
                            :handler (partial ai-ctrl/debug-invoke opts)}}]
   ["/logs" {:get {:perms "ai:audit:list" :summary "AI 与 MCP 工具调用审计日志"
                   :handler (partial ai-ctrl/list-logs opts)}}]
   ["/providers" {:get {:perms "ai:provider:list" :summary "大模型提供方列表"
                        :handler (partial ai-ctrl/list-providers opts)}
                  :post {:perms "ai:provider:edit" :summary "新增大模型提供方"
                         :handler (partial ai-ctrl/create-provider opts)}}]
   ["/providers/:id" {:put {:perms "ai:provider:edit" :summary "更新大模型提供方"
                            :handler (partial ai-ctrl/update-provider opts)}
                      :delete {:perms "ai:provider:edit" :summary "删除大模型提供方"
                               :handler (partial ai-ctrl/delete-provider opts)}}]
   ["/providers/:id/test" {:post {:perms "ai:provider:edit" :summary "测试大模型连通性"
                                  :handler (partial ai-ctrl/test-provider opts)}}]])


(defn ai-routes
  "挂载在 /api/ai 下的 AI 工作台与 MCP 管理路由树."
  [opts]
  (into ["/ai" {:swagger {:tags ["AI 与 MCP"]}
                :middleware [(auth/auth-middleware {:required? true})
                             (authz/perms-middleware (:query-fn opts))]}]
        (concat (workbench-routes opts)
                (admin-routes opts))))
