(ns com.ruoyi.ai.common
  "AI 工作台与统一工具审计公共辅助函数."
  (:require
    [cheshire.core :as json]
    [clojure.string :as str]
    [clojure.tools.logging :as log])
  (:import
    (java.time
      Instant
      ZoneId)
    (java.time.format
      DateTimeFormatter)))


(def ^:private dt-fmt
  (DateTimeFormatter/ofPattern "yyyy-MM-dd HH:mm:ss"))


(defn now-str
  "返回本地时区 yyyy-MM-dd HH:mm:ss 时间字符串 (兼容 SQLite / MySQL)."
  []
  (.format (.atZone (Instant/now) (ZoneId/systemDefault)) dt-fmt))


(defn fail!
  "抛出带 HTTP 状态码的 AI 业务异常."
  ([msg] (fail! 400 msg))
  ([status msg]
   (throw (ex-info (str msg) {:ai-error true :status status}))))


(defn read-json-safe
  "安全解析 JSON 字符串为 keyword 键数据结构; 失败或空串返回 nil."
  [s]
  (when-not (str/blank? (str (or s "")))
    (try (json/parse-string (str s) true)
         (catch Exception _ nil))))


(defn write-json
  "序列化对象为 JSON 字符串."
  [v]
  (json/generate-string v))


(defn truncate-str
  "按最大长度截断文本."
  [s max-len]
  (let [txt (str (or s ""))]
    (if (> (count txt) max-len)
      (str (subs txt 0 max-len) "...")
      txt)))


(defn summarize-result
  "将工具调用结果压缩为简短审计摘要."
  [ok? data error-msg]
  (cond
    (not ok?) (truncate-str (or error-msg "调用失败") 300)
    (map? data) (let [inner (if (map? (:result data)) (merge (:result data) (select-keys data [:project_version])) data)
                      picked (not-empty (select-keys inner [:total :active :overdue :draft :code :id :title :status :project_id :project_version]))]
                  (truncate-str (write-json (or picked inner)) 300))
    (sequential? data) (str "返回 " (count data) " 条记录")
    :else (truncate-str (str data) 300)))


(defn record-tool-log!
  "尽力写入统一 AI / MCP 工具调用审计日志表 biz_ai_tool_log."
  [query-fn {:keys [user-id user-name source token-id session-id tool-name risk-level
                    args result-summary status error-msg cost-ms]}]
  (when query-fn
    (try
      (query-fn :create-ai-tool-log!
                {:user_id user-id
                 :user_name (str (or user-name "unknown"))
                 :source (str (or source "workbench"))
                 :token_id (when (some? token-id) (str token-id))
                 :session_id session-id
                 :tool_name (str (or tool-name ""))
                 :risk_level (if (keyword? risk-level) (name risk-level) (str (or risk-level "read")))
                 :args_json (truncate-str (write-json (or args {})) 2000)
                 :result_summary (truncate-str (or result-summary "") 500)
                 :status (str (or status "0"))
                 :error_msg (when (seq (str (or error-msg ""))) (truncate-str error-msg 1000))
                 :cost_ms (long (or cost-ms 0))
                 :now (now-str)})
      (catch Exception e
        (log/debug e "写入 AI 工具审计日志失败")))))
