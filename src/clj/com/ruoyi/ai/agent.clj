(ns com.ruoyi.ai.agent
  "AI 工作台对话编排器: 复用 MCP 工具注册表与 RBAC 鉴权, 支持 OpenAI 兼容多步调用、内置引擎与写操作二次确认."
  (:require
    [clojure.string :as str]
    [com.ruoyi.ai.builtin-planner :as planner]
    [com.ruoyi.ai.common :as ai-common]
    [com.ruoyi.ai.llm :as llm]
    [com.ruoyi.mcp.tools :as tools]))


(defn- build-system-prompt
  [actor provider]
  (let [custom (str/trim (str (or (:system_prompt provider) "")))]
    (str "你是 HC-PMS 红创工业项目管理系统的 AI 智能助手。请使用简洁清晰的中文和 Markdown 表格回答问题，"
         "并优先通过已注册的工具获取实时业务数据。"
         "当前操作人：" (:user_name actor) "，当前时间：" (ai-common/now-str) "。"
         "严禁编造不存在的项目编号、金额或审批结果；遇到写操作请如实调用对应工具由系统弹框确认。"
         "向管理层汇报或展示对比/占比/进度/KPI数据时，请输出 ```chart 围栏 JSON 块（支持 type: kpi / bar / grouped-bar / hbar / donut / gauge），"
         "并在末尾用 ```suggestions 围栏输出 JSON 字符串数组（2-4条后续追问建议）。"
         (when (seq custom) (str "\n\n附加要求：" custom)))))


(defn- history->openai-messages
  [actor provider history]
  (into [{:role "system" :content (build-system-prompt actor provider)}]
        (for [{:keys [role content]} (take-last 16 history)
              :when (and (#{"user" "assistant"} role) (not (str/blank? content)))]
          {:role role :content content})))


(defn- needs-confirmation?
  [confirm-write? tool]
  (and confirm-write? (tools/write-tool? tool)))


(defn- pending-action-payload
  [tool-name args summary]
  (let [tool (tools/find-tool tool-name)]
    {:tool tool-name
     :title (or (:title tool) tool-name)
     :risk (name (or (:risk tool) :write))
     :summary (or summary (str "执行 " (or (:title tool) tool-name)))
     :arguments (or args {})
     :status "pending"}))


(defn- trace-entry
  [tool-name risk args res elapsed-ms]
  {:tool tool-name
   :risk (name (or risk :read))
   :ok? (boolean (:ok? res))
   :cost_ms elapsed-ms
   :arguments (or args {})
   :msg (:message res)
   :data (:data res)})


(defn execute-and-audit!
  "执行指定 MCP 工具并将结果写入统一审计表 biz_ai_tool_log."
  [ctx actor source session-id tool-name args]
  (let [tool-def (tools/find-tool tool-name)
        risk (or (:risk tool-def) (if (tools/write-tool? tool-def) :write :read))
        t0 (System/currentTimeMillis)
        res (tools/invoke-tool ctx actor "read_write" tool-name args)
        elapsed (- (System/currentTimeMillis) t0)]
    (ai-common/record-tool-log!
      (:query-fn ctx)
      {:user-id (:user_id actor)
       :user-name (:user_name actor)
       :source source
       :session-id session-id
       :tool-name tool-name
       :risk-level risk
       :args args
       :result-summary (ai-common/summarize-result (:ok? res) (:data res) (:message res))
       :status (if (:ok? res) "0" "1")
       :error-msg (when-not (:ok? res) (:message res))
       :cost-ms elapsed})
    {:res res
     :trace (trace-entry tool-name risk args res elapsed)}))


(defn- run-builtin-turn
  [{:keys [actor confirm-write? session-id user-text] :as ctx}]
  (if-let [{:keys [tool arguments summary]} (planner/plan-intent ctx actor user-text)]
    (let [tool-def (tools/find-tool tool)]
      (cond
        (not (tools/tool-allowed? actor "read_write" tool-def))
        {:content (str "当前账号缺少执行「" (or (:title tool-def) tool) "」（`" tool "`）所需权限。")
         :tool-calls []
         :pending-action nil}

        (needs-confirmation? confirm-write? tool-def)
        {:content (str "已为您准备变更操作：**" (or summary (:title tool-def)) "**。请核对下方参数后点击「确认执行」。")
         :tool-calls []
         :pending-action (pending-action-payload tool arguments summary)}

        :else
        (let [{:keys [res trace]} (execute-and-audit! ctx actor "workbench" session-id tool arguments)]
          {:content (planner/format-tool-response tool res)
           :tool-calls [trace]
           :pending-action nil})))
    {:content planner/help-message
     :tool-calls []
     :pending-action nil}))


(defn- execute-llm-tool-calls
  [ctx actor session-id confirm-write? calls]
  (let [first-write (first (filter #(needs-confirmation? confirm-write? (tools/find-tool (:name %))) calls))]
    (if first-write
      {:paused? true
       :pending-action (pending-action-payload (:name first-write) (:arguments first-write) nil)
       :traces []
       :tool-messages []}
      (let [results (mapv (fn [{:keys [id name arguments]}]
                            (let [{:keys [res trace]} (execute-and-audit! ctx actor "workbench" session-id name arguments)]
                              {:trace trace
                               :msg {:role "tool"
                                     :tool_call_id id
                                     :content (ai-common/write-json
                                                (if (:ok? res)
                                                  (:data res)
                                                  {:error (:message res) :code (:code res)}))}}))
                          calls)]
        {:paused? false
         :traces (mapv :trace results)
         :tool-messages (mapv :msg results)}))))


(defn- run-openai-turn
  [{:keys [actor session-id provider confirm-write? history] :as ctx}]
  (let [max-steps (max 1 (min 8 (int (or (:max_steps provider) 6))))
        tool-defs (tools/openai-visible-tools actor "read_write")
        cfg (select-keys provider [:base_url :api_key :model :temperature :timeout-ms])
        cfg {:base-url (:base_url cfg) :api-key (:api_key cfg) :model (:model cfg)
             :temperature (:temperature cfg) :timeout-ms (:timeout-ms cfg)}]
    (loop [step 0
           msgs (history->openai-messages actor provider history)
           traces []]
      (let [{:keys [content tool-calls raw-message]} (llm/chat-completions! cfg msgs tool-defs)]
        (cond
          (empty? tool-calls)
          {:content (if (str/blank? content) "已完成处理。" content)
           :tool-calls traces
           :pending-action nil}

          (>= step max-steps)
          {:content (str (when (seq content) (str content "\n\n")) "已达到单轮最大工具调用步数上限，请进一步明确指令。")
           :tool-calls traces
           :pending-action nil}

          :else
          (let [step-res (execute-llm-tool-calls ctx actor session-id confirm-write? tool-calls)]
            (if (:paused? step-res)
              {:content (if (seq content)
                          content
                          (str "即将执行变更操作：**" (get-in step-res [:pending-action :title]) "**，请核对参数后确认。"))
               :tool-calls traces
               :pending-action (:pending-action step-res)}
              (recur (inc step)
                     (into (conj msgs raw-message) (:tool-messages step-res))
                     (into traces (:traces step-res))))))))))


(defn run-turn!
  "执行一轮 AI 工作台对话, 按提供方类型分发至 OpenAI 兼容模型或内置自然语言引擎."
  [{:keys [provider] :as ctx}]
  (if (and (= "openai" (:provider_type provider))
           (not (str/blank? (:base_url provider)))
           (not (str/blank? (:model provider))))
    (run-openai-turn ctx)
    (run-builtin-turn ctx)))


(defn confirm-pending-action!
  "执行用户已确认的待办变更动作, 返回 {:content :tool-calls :pending-action}."
  [ctx actor session-id pending-action]
  (when-not (= "pending" (:status pending-action))
    (ai-common/fail! 409 "该操作已处理，请勿重复提交"))
  (let [tool-name (:tool pending-action)
        args (:arguments pending-action)
        {:keys [res trace]} (execute-and-audit! ctx actor "workbench" session-id tool-name args)
        updated-action (assoc pending-action :status (if (:ok? res) "confirmed" "failed"))]
    {:content (planner/format-tool-response tool-name res)
     :tool-calls [trace]
     :pending-action updated-action}))


(defn reject-pending-action!
  "取消待办变更动作并写入取消审计日志."
  [ctx actor session-id pending-action]
  (when-not (= "pending" (:status pending-action))
    (ai-common/fail! 409 "该操作已处理，无法重复取消"))
  (ai-common/record-tool-log!
    (:query-fn ctx)
    {:user-id (:user_id actor)
     :user-name (:user_name actor)
     :source "workbench"
     :session-id session-id
     :tool-name (:tool pending-action)
     :risk-level (or (:risk pending-action) "write")
     :args (:arguments pending-action)
     :result-summary "用户取消执行"
     :status "2"
     :error-msg "用户取消执行"
     :cost-ms 0})
  {:content (str "已取消执行「" (:title pending-action) "」。")
   :pending-action (assoc pending-action :status "rejected")})
