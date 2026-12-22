(ns com.ruoyi.domain.ai.service
  "AI 工作台与 MCP 管理领域服务 (Integrant 组件 :app.ai/service)."
  (:require
    [clojure.string :as str]
    [com.ruoyi.ai.agent :as agent]
    [com.ruoyi.ai.common :as ai-common]
    [com.ruoyi.domain.ai.provider :as provider]
    [com.ruoyi.domain.business.paging :as paging]
    [com.ruoyi.infra.db :as db]
    [com.ruoyi.mcp.protocol :as protocol]
    [com.ruoyi.mcp.tools :as tools]
    [integrant.core :as ig]))


(defn- format-message
  [m]
  (when m
    (-> m
        (assoc :tool_calls (or (ai-common/read-json-safe (:tool_calls_json m)) [])
               :pending_action (ai-common/read-json-safe (:pending_action_json m)))
        (dissoc :tool_calls_json :pending_action_json))))


(defn- tool-ctx
  [{:keys [query-fn pms-service bpm-service]}]
  {:query-fn query-fn
   :pms-service pms-service
   :bpm-service bpm-service})


(defn- require-own-session!
  [query-fn user-id session-id]
  (let [s (query-fn :find-ai-session-by-id {:session_id session-id})]
    (when-not s
      (ai-common/fail! 404 "对话会话不存在"))
    (when-not (= (long user-id) (long (:user_id s)))
      (ai-common/fail! 403 "无权访问该对话会话"))
    s))


(defn list-sessions
  [{:keys [query-fn]} user-id]
  (vec (query-fn :list-ai-sessions-by-user {:user_id user-id :limit 50})))


(defn create-session!
  [{:keys [query-fn db]} user-id {:keys [title provider_id]}]
  (let [title (or (not-empty (str/trim (str (or title "")))) "新对话")
        sid (db/insert-and-get-id! query-fn db :create-ai-session!
                                   {:user_id user-id
                                    :title title
                                    :provider_id provider_id
                                    :now (ai-common/now-str)})]
    (query-fn :find-ai-session-by-id {:session_id sid})))


(defn delete-session!
  [{:keys [query-fn]} user-id session-id]
  (require-own-session! query-fn user-id session-id)
  (query-fn :delete-ai-messages-by-session! {:session_id session-id})
  (query-fn :delete-ai-session! {:session_id session-id}))


(defn list-messages
  [{:keys [query-fn]} user-id session-id]
  (require-own-session! query-fn user-id session-id)
  (mapv format-message (query-fn :list-ai-messages-by-session {:session_id session-id})))


(defn- auto-title
  [text]
  (let [clean (str/trim (str/replace (str text) #"\s+" " "))]
    (if (> (count clean) 24) (str (subs clean 0 24) "...") clean)))


(defn- resolve-session!
  [{:keys [query-fn] :as svc} user-id session-id user-text provider-id]
  (let [sess (if session-id
               (require-own-session! query-fn user-id (long session-id))
               (create-session! svc user-id {:title (auto-title user-text) :provider_id provider-id}))
        existing (list-messages svc user-id (:session_id sess))]
    (when (and (empty? existing) (= "新对话" (:title sess)))
      (query-fn :update-ai-session-title! {:session_id (:session_id sess)
                                           :title (auto-title user-text)
                                           :now (ai-common/now-str)}))
    {:session sess :existing existing}))


(defn- persist-message!
  [query-fn db sid role content tool-calls pending-action]
  (db/insert-and-get-id!
    query-fn db :create-ai-message!
    {:session_id sid
     :role role
     :content content
     :tool_calls_json (when (seq tool-calls) (ai-common/write-json tool-calls))
     :pending_action_json (when pending-action (ai-common/write-json pending-action))
     :now (ai-common/now-str)}))


(defn chat!
  "在工作台会话中发送自然语言指令并执行 AI 编排."
  [{:keys [query-fn db llm-defaults] :as svc} actor {:keys [session_id message provider_id confirm_write]}]
  (let [user-text (str/trim (str (or message "")))]
    (when (str/blank? user-text) (ai-common/fail! "请输入指令内容"))
    (let [{:keys [session existing]} (resolve-session! svc (:user_id actor) session_id user-text provider_id)
          sid (:session_id session)
          user-mid (persist-message! query-fn db sid "user" user-text nil nil)
          active-p (provider/resolve-active-provider query-fn llm-defaults (or provider_id (:provider_id session)))
          confirm? (if (some? confirm_write) (boolean confirm_write) (not= "0" (str (:confirm_write active-p))))
          turn (agent/run-turn! (assoc (tool-ctx svc)
                                       :actor actor
                                       :session-id sid
                                       :provider active-p
                                       :confirm-write? confirm?
                                       :history (conj existing {:role "user" :content user-text})
                                       :user-text user-text))
          assistant-mid (persist-message! query-fn db sid "assistant" (:content turn) (:tool-calls turn) (:pending-action turn))]
      (query-fn :touch-ai-session! {:session_id sid :now (ai-common/now-str)})
      {:session (query-fn :find-ai-session-by-id {:session_id sid})
       :provider (provider/sanitize-provider active-p)
       :user_message (format-message (query-fn :find-ai-message-by-id {:message_id user-mid}))
       :assistant_message (format-message (query-fn :find-ai-message-by-id {:message_id assistant-mid}))})))


(defn- handle-action-decision!
  [{:keys [query-fn] :as svc} actor message-id decision]
  (let [raw-msg (query-fn :find-ai-message-by-id {:message_id (long message-id)})
        _ (when-not raw-msg (ai-common/fail! 404 "消息不存在"))
        sid (:session_id raw-msg)
        _ (require-own-session! query-fn (:user_id actor) sid)
        msg (format-message raw-msg)
        pending (:pending_action msg)]
    (when-not pending
      (ai-common/fail! "该消息不包含待确认操作"))
    (let [res (if (= :confirm decision)
                (agent/confirm-pending-action! (tool-ctx svc) actor sid pending)
                (agent/reject-pending-action! (tool-ctx svc) actor sid pending))
          merged-traces (into (vec (:tool_calls msg)) (or (:tool-calls res) []))]
      (query-fn :update-ai-message-action!
                {:message_id (:message_id raw-msg)
                 :content (str (:content msg) "\n\n" (:content res))
                 :tool_calls_json (when (seq merged-traces) (ai-common/write-json merged-traces))
                 :pending_action_json (ai-common/write-json (:pending-action res))})
      (query-fn :touch-ai-session! {:session_id sid :now (ai-common/now-str)})
      (format-message (query-fn :find-ai-message-by-id {:message_id (:message_id raw-msg)})))))


(defn confirm-action!
  [svc actor message-id]
  (handle-action-decision! svc actor message-id :confirm))


(defn reject-action!
  [svc actor message-id]
  (handle-action-decision! svc actor message-id :reject))


(defn list-visible-tools
  "返回当前用户有权调用的 MCP 工具目录 (供工作台抽屉与调试页签使用)."
  [_svc actor]
  (let [ro (tools/visible-tools actor "read_only")
        rw (tools/ui-visible-tools actor "read_write")]
    {:tools rw
     :read_only_count (count ro)
     :read_write_count (count rw)}))


(defn debug-invoke-tool!
  "在管理中心在线试运行指定 MCP 工具并记录审计日志."
  [svc actor tool-name args]
  (let [{:keys [res trace]} (agent/execute-and-audit! (tool-ctx svc) actor "debug" nil tool-name args)]
    (assoc res :cost_ms (:cost_ms trace))))


(defn- normalize-filter
  [v]
  (let [s (str/trim (str (or v "")))]
    (when (seq s) s)))


(defn list-tool-logs
  "分页查询统一 AI / MCP 工具调用审计日志."
  [{:keys [query-fn]} params]
  (let [{:keys [size offset]} (paging/params params)
        q {:source (normalize-filter (:source params))
           :tool_name (normalize-filter (:tool_name params))
           :user_name (normalize-filter (:user_name params))
           :status (normalize-filter (:status params))}]
    {:rows (vec (query-fn :list-ai-tool-logs (assoc q :page_size size :offset offset)))
     :total (or (:total (query-fn :count-ai-tool-logs q)) 0)}))


(defn mcp-guide
  "返回 MCP Streamable HTTP 接入指南与三套客户端配置片段."
  [_svc actor endpoint]
  (let [ro (tools/visible-tools actor "read_only")
        rw (tools/visible-tools actor "read_write")
        hdr {:Authorization "Bearer <你的 hcpms_pat_ 个人访问令牌>"}]
    {:endpoint endpoint
     :protocol_version protocol/supported-protocol-version
     :read_only_count (count ro)
     :tool_count (count rw)
     :snippets {:opencode {:mcp {:hc-pms {:type "remote" :url endpoint :headers hdr :enabled true}}}
                :cursor {:mcpServers {:hc-pms {:url endpoint :headers hdr}}}
                :claude-desktop {:mcpServers {:hc-pms {:url endpoint :headers hdr}}}}}))


(defmethod ig/init-key :app.ai/service
  [_ {:keys [query-fn db pms-service bpm-service llm-defaults]}]
  {:query-fn query-fn
   :db db
   :pms-service pms-service
   :bpm-service bpm-service
   :llm-defaults (or llm-defaults {})})
