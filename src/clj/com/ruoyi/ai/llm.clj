(ns com.ruoyi.ai.llm
  "OpenAI 兼容 Chat Completions HTTP 客户端 (基于 JDK 内置 java.net.http.HttpClient, 零外部依赖)."
  (:require
    [clojure.string :as str]
    [com.ruoyi.ai.common :as ai-common])
  (:import
    (java.net
      URI)
    (java.net.http
      HttpClient
      HttpRequest
      HttpRequest$BodyPublishers
      HttpResponse$BodyHandlers)
    (java.time
      Duration)))


(defn validate-base-url!
  "校验模型服务 Base URL 仅使用 http 或 https 协议."
  [raw]
  (let [s (str/trim (str (or raw "")))
        uri (try (URI. s) (catch Exception _ nil))
        scheme (some-> uri .getScheme str/lower-case)
        host (some-> uri .getHost str/trim)]
    (when-not (and uri (contains? #{"http" "https"} scheme) (seq host))
      (ai-common/fail! "模型 Base URL 非法，仅支持 http/https 地址"))
    (str/replace s #"/+$" "")))


(defn completions-url
  "规范化 OpenAI 兼容 Chat Completions 端点地址."
  [base-url]
  (let [base (validate-base-url! base-url)]
    (if (str/ends-with? base "/chat/completions")
      base
      (str base "/chat/completions"))))


(defn- parse-double-safe
  [v default-val]
  (try
    (cond
      (number? v) (double v)
      (not (str/blank? (str (or v "")))) (Double/parseDouble (str/trim (str v)))
      :else default-val)
    (catch Exception _ default-val)))


(defn- build-http-client
  [timeout-ms]
  (-> (HttpClient/newBuilder)
      (.connectTimeout (Duration/ofMillis (max 3000 (long (or timeout-ms 30000)))))
      (.build)))


(defn- post-json!
  [url api-key payload timeout-ms]
  (let [client (build-http-client timeout-ms)
        builder (-> (HttpRequest/newBuilder (URI/create url))
                    (.timeout (Duration/ofMillis (max 5000 (long (or timeout-ms 60000)))))
                    (.header "Content-Type" "application/json")
                    (.POST (HttpRequest$BodyPublishers/ofString (ai-common/write-json payload))))
        _ (when-not (str/blank? api-key)
            (.header builder "Authorization" (str "Bearer " api-key)))
        resp (.send client (.build builder) (HttpResponse$BodyHandlers/ofString))]
    {:status (.statusCode resp)
     :body (.body resp)}))


(defn- extract-error-msg
  [status body-str]
  (let [parsed (ai-common/read-json-safe body-str)
        err (or (get-in parsed [:error :message]) (:message parsed) (:msg parsed))]
    (str "模型服务返回 HTTP " status (when (seq err) (str ": " err)))))


(defn- parse-tool-calls
  [raw-calls]
  (mapv (fn [tc]
          (let [fn-map (:function tc)
                args-raw (:arguments fn-map)
                parsed-args (cond
                              (map? args-raw) args-raw
                              (string? args-raw) (or (ai-common/read-json-safe args-raw) {})
                              :else {})]
            {:id (or (:id tc) (str "call_" (random-uuid)))
             :name (:name fn-map)
             :arguments (if (map? parsed-args) parsed-args {})}))
        (or raw-calls [])))


(defn chat-completions!
  "向 OpenAI 兼容端点发送多轮对话与工具定义, 返回 {:content :tool-calls :usage :raw-message}."
  [{:keys [base-url api-key model temperature timeout-ms max-tokens thinking response-format]} messages tools]
  (let [url (completions-url base-url)
        payload (cond-> {:model model
                         :messages messages
                         :temperature (parse-double-safe temperature 0.2)}
                  max-tokens (assoc :max_tokens max-tokens)
                  thinking (assoc :thinking thinking)
                  response-format (assoc :response_format response-format)
                  (seq tools) (assoc :tools tools :tool_choice "auto"))
        {:keys [status body]} (try
                                (post-json! url api-key payload timeout-ms)
                                (catch Exception e
                                  (ai-common/fail! 502 (str "无法连接模型服务: " (.getMessage e)))))]
    (when-not (<= 200 status 299)
      (ai-common/fail! 502 (extract-error-msg status body)))
    (let [parsed (or (ai-common/read-json-safe body)
                     (ai-common/fail! 502 "模型服务返回非法的 JSON 响应"))
          msg (get-in parsed [:choices 0 :message])]
      (when-not msg
        (ai-common/fail! 502 "模型响应缺少 choices[0].message"))
      {:content (or (:content msg) "")
       :tool-calls (parse-tool-calls (:tool_calls msg))
       :usage (:usage parsed)
       :raw-message msg})))


(defn test-connection!
  "测试指定 OpenAI 兼容模型提供方的连通性与凭据有效性."
  [provider-cfg]
  (let [start (System/currentTimeMillis)
        res (chat-completions! (assoc provider-cfg :timeout-ms 15000)
                               [{:role "user" :content "Reply with OK"}]
                               nil)]
    {:ok? true
     :latency_ms (- (System/currentTimeMillis) start)
     :reply (str/trim (str (:content res)))}))
