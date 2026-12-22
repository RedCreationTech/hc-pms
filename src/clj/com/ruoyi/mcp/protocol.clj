(ns com.ruoyi.mcp.protocol
  "MCP Streamable HTTP (JSON-RPC 2.0) 协议处理器与操作审计记录."
  (:require
    [cheshire.core :as json]
    [clojure.tools.logging :as log]
    [com.ruoyi.ai.common :as ai-common]
    [com.ruoyi.mcp.tools :as tools]
    [ring.util.response :as response]))


(def supported-protocol-version "2025-03-26")

(def server-info
  {:name    "hc-pms"
   :version "1.0.0"})


(defn- json-resp
  [status body]
  (-> (response/response body)
      (response/status status)
      (response/content-type "application/json; charset=utf-8")))


(defn jsonrpc-ok
  [id result]
  {:jsonrpc "2.0"
   :id      id
   :result  result})


(defn jsonrpc-error
  ([id code message] (jsonrpc-error id code message nil))
  ([id code message data]
   (cond-> {:jsonrpc "2.0"
            :id      id
            :error   (cond-> {:code code :message message}
                       (some? data) (assoc :data data))})))


(defn- record-ai-tool-audit!
  [query-fn actor {:keys [token-id tool-name args ok? error-msg elapsed-ms]}]
  (ai-common/record-tool-log!
    query-fn
    {:user-id (:user_id actor)
     :user-name (:user_name actor)
     :source "mcp"
     :token-id token-id
     :tool-name tool-name
     :risk-level (or (:risk (tools/find-tool tool-name)) :read)
     :args args
     :result-summary (if ok? "MCP 调用成功" error-msg)
     :status (if ok? "0" "1")
     :error-msg error-msg
     :cost-ms elapsed-ms}))


(defn- audit-tool-call!
  "记录 MCP 工具调用到系统操作日志与统一 biz_ai_tool_log (最佳努力, 不影响主调用)."
  [{:keys [query-fn]} actor {:keys [token-id tool-name args ok? error-msg elapsed-ms] :as entry}]
  (when query-fn
    (try
      (let [param-str (json/generate-string {:source "mcp" :token_id token-id :tool tool-name :arguments (or args {})})
            trimmed (ai-common/truncate-str param-str 1800)]
        (query-fn :create-oper-log!
                  {:title "MCP工具调用" :business_type 0 :method (str "mcp/" tool-name)
                   :request_method "POST" :operator_type 1 :oper_name (or (:user_name actor) "unknown")
                   :dept_name "" :oper_url "/api/mcp" :oper_ip "mcp" :oper_location "MCP"
                   :oper_param trimmed :json_result (if ok? "{\"ok\":true}" "")
                   :status (if ok? 0 1) :error_msg (ai-common/truncate-str (or error-msg "") 1800)
                   :cost_time (long (or elapsed-ms 0))}))
      (catch Exception e
        (log/debug e "写入 MCP 操作日志失败")))
    (record-ai-tool-audit! query-fn actor entry)))


(defn- handle-initialize
  [id params]
  (let [req-ver (or (:protocolVersion params) supported-protocol-version)]
    (json-resp 200
               (jsonrpc-ok id
                           {:protocolVersion req-ver
                            :capabilities    {:tools {:listChanged false}}
                            :serverInfo      server-info
                            :instructions    "HC-PMS 工业项目管理系统 MCP 接口：所有工具清单与返回数据均严格受当前令牌所属用户的实时 RBAC 与项目数据权限约束。"}))))


(defn- handle-tools-list
  [id actor scope-mode]
  (json-resp 200
             (jsonrpc-ok id {:tools (tools/visible-tools actor scope-mode)})))


(defn- handle-tools-call
  [id ctx actor scope-mode params]
  (let [tool-name (or (:name params) (get params "name"))
        args      (or (:arguments params) (get params "arguments") {})
        t0        (System/currentTimeMillis)]
    (try
      (let [res (tools/invoke-tool ctx actor scope-mode tool-name args)
            elapsed (- (System/currentTimeMillis) t0)]
        (audit-tool-call! ctx actor {:token-id   (:token-id ctx)
                                     :tool-name  tool-name
                                     :args       args
                                     :ok?        (:ok? res)
                                     :error-msg  (when-not (:ok? res) (:message res))
                                     :elapsed-ms elapsed})
        (if (:ok? res)
          (json-resp 200
                     (jsonrpc-ok id
                                 {:content           [{:type "text"
                                                       :text (json/generate-string (:data res))}]
                                  :structuredContent (:data res)
                                  :isError           false}))
          (case (:code res)
            :not-found
            (json-resp 200 (jsonrpc-error id -32601 (:message res)))
            :invalid-params
            (json-resp 200 (jsonrpc-error id -32602 (:message res)))
            (json-resp 200
                       (jsonrpc-ok id
                                   {:content [{:type "text" :text (:message res)}]
                                    :isError true})))))
      (catch Exception e
        (let [elapsed (- (System/currentTimeMillis) t0)]
          (log/error e "MCP 工具执行异常:" tool-name)
          (audit-tool-call! ctx actor {:token-id   (:token-id ctx)
                                       :tool-name  tool-name
                                       :args       args
                                       :ok?        false
                                       :error-msg  "内部服务异常"
                                       :elapsed-ms elapsed})
          (json-resp 200
                     (jsonrpc-ok id
                                 {:content [{:type "text" :text "服务暂时不可用，请稍后重试"}]
                                  :isError true})))))))


(defn handle-rpc
  "分发单条 MCP JSON-RPC 2.0 请求."
  [ctx actor scope-mode payload]
  (if-not (map? payload)
    (json-resp 400 (jsonrpc-error nil -32600 "Invalid JSON-RPC request"))
    (let [id     (:id payload)
          method (:method payload)
          params (or (:params payload) {})]
      (cond
        (not (string? method))
        (json-resp 400 (jsonrpc-error id -32600 "Missing JSON-RPC method"))

        (= "notifications/initialized" method)
        (-> (response/response nil) (response/status 202))

        (= "notifications/cancelled" method)
        (-> (response/response nil) (response/status 202))

        (= "initialize" method)
        (handle-initialize id params)

        (= "ping" method)
        (json-resp 200 (jsonrpc-ok id {}))

        (= "tools/list" method)
        (handle-tools-list id actor scope-mode)

        (= "tools/call" method)
        (handle-tools-call id ctx actor scope-mode params)

        :else
        (json-resp 200 (jsonrpc-error id -32601 (str "Method not found: " method)))))))
