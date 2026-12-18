(ns com.ruoyi.web.routes.mcp
  "对外 Streamable HTTP MCP 入口 (/api/mcp).

  认证方式:
  - Authorization: Bearer hcpms_pat_<...>  个人访问令牌 (推荐, 支持 read_only / read_write 范围裁剪)
  - Authorization: Bearer <JWT>            登录会话 JWT (兼容, 实时校验撤销状态)
  所有请求均从数据库实时加载有效用户与 RBAC 权限, 停用/撤权/吊销立即生效."
  (:require
    [com.ruoyi.domain.system.api-token :as api-token]
    [com.ruoyi.infra.online :as online]
    [com.ruoyi.infra.security :as security]
    [com.ruoyi.mcp.protocol :as protocol]
    [com.ruoyi.web.middleware.authz :as authz]
    [ring.util.response :as response]))


(defn- unauthenticated
  [msg]
  (-> (response/response (protocol/jsonrpc-error nil -32001 msg))
      (response/status 401)
      (response/header "WWW-Authenticate" "Bearer realm=\"hc-pms-mcp\"")
      (response/content-type "application/json; charset=utf-8")))


(defn- authenticate-request
  "解析 Bearer 令牌 (PAT 或 JWT) 并从数据库实时加载 actor."
  [query-fn request]
  (when-let [raw (security/extract-token request)]
    (if (api-token/pat-token? raw)
      (when-let [tok (api-token/authenticate-token query-fn raw)]
        (when-let [actor (authz/load-actor query-fn (:user_id tok))]
          {:actor      actor
           :scope-mode (:scope_mode tok)
           :token-id   (:token_id tok)
           :auth-type  :pat}))
      (when-let [claims (online/valid-claims raw)]
        (when-let [actor (authz/load-actor query-fn (:user-id claims))]
          {:actor      actor
           :scope-mode "read_write"
           :token-id   nil
           :auth-type  :jwt})))))


(defn- handle-post
  [opts request]
  (let [query-fn (:query-fn opts)]
    (if-let [{:keys [actor scope-mode token-id auth-type]} (authenticate-request query-fn request)]
      (let [ctx {:query-fn    query-fn
                 :pms-service (:pms-service opts)
                 :bpm-service (:bpm-service opts)
                 :token-id    token-id
                 :auth-type   auth-type}
            payload (:body-params request)]
        (protocol/handle-rpc ctx actor scope-mode payload))
      (unauthenticated "未提供有效令牌，或令牌已过期/被吊销/用户已停用"))))


(defn mcp-routes
  "挂载在 /api 下的 MCP Streamable HTTP 路由 (/api/mcp)."
  [opts]
  ["/mcp"
   {:swagger {:tags ["MCP"]}}
   ["" {:post   {:summary     "MCP Streamable HTTP 端点 (JSON-RPC 2.0)"
                 :description "对外提供按当前用户实时权限可见/可用的 MCP 能力，支持 PAT (hcpms_pat_*) 与 JWT Bearer 认证。"
                 :handler     (partial handle-post opts)}
        :get    {:summary "MCP SSE 探测 (当前仅支持无状态 POST Streamable HTTP)"
                 :handler (fn [_]
                            (-> (response/response {:error "Use POST /api/mcp with JSON-RPC 2.0"})
                                (response/status 405)
                                (response/content-type "application/json")))}
        :delete {:summary "关闭 MCP 会话"
                 :handler (fn [_] (-> (response/response nil) (response/status 204)))}}]])
