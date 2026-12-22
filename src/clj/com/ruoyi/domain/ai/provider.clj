(ns com.ruoyi.domain.ai.provider
  "大模型提供方配置管理 (API Key 掩码脱敏、空值保留原密钥、环境变量兜底与连通性测试)."
  (:require
    [clojure.string :as str]
    [com.ruoyi.ai.common :as ai-common]
    [com.ruoyi.ai.llm :as llm]
    [com.ruoyi.infra.db :as db]))


(def ^:private valid-types #{"openai" "builtin"})


(def ^:private provider-defaults
  {:provider_type "openai"
   :base_url ""
   :api_key ""
   :model ""
   :temperature "0.2"
   :max_steps 6
   :confirm_write "1"
   :system_prompt ""
   :is_active "0"
   :status "0"
   :remark ""})


(defn mask-api-key
  "对 API Key 做前 4 后 4 掩码, 前端永不收到明文密钥."
  [k]
  (let [s (str/trim (str (or k "")))]
    (cond
      (str/blank? s) ""
      (<= (count s) 8) "********"
      :else (str (subs s 0 4) "****" (subs s (- (count s) 4))))))


(defn sanitize-provider
  "将数据库记录转换为安全的前端展示 DTO."
  [row]
  (when row
    (let [raw-key (str (or (:api_key row) ""))]
      (-> row
          (assoc :api_key_masked (mask-api-key raw-key)
                 :api_key_set (not (str/blank? raw-key)))
          (dissoc :api_key)))))


(defn list-providers
  "查询全部模型提供方 (密钥已脱敏)."
  [query-fn]
  (mapv sanitize-provider (query-fn :list-ai-providers {})))


(defn- validate-provider-params!
  [{:keys [provider_name provider_type base_url model]}]
  (let [ptype (or (not-empty provider_type) "openai")]
    (when (str/blank? (str provider_name))
      (ai-common/fail! "模型配置名称不能为空"))
    (when-not (valid-types ptype)
      (ai-common/fail! "提供方类型仅支持 openai 或 builtin"))
    (when (= "openai" ptype)
      (llm/validate-base-url! base_url)
      (when (str/blank? (str model))
        (ai-common/fail! "模型标识（model）不能为空")))))


(defn- compact-map
  [m]
  (into {} (remove (comp nil? val)) m))


(defn- normalize-provider-record
  [params]
  (let [m (merge provider-defaults (compact-map params))]
    {:provider_name (str/trim (str (:provider_name m)))
     :provider_type (if (str/blank? (:provider_type m)) "openai" (:provider_type m))
     :base_url (str/trim (str (:base_url m)))
     :api_key (str/trim (str (:api_key m)))
     :model (str/trim (str (:model m)))
     :temperature (str (:temperature m))
     :max_steps (int (:max_steps m))
     :confirm_write (str (:confirm_write m))
     :system_prompt (str (:system_prompt m))
     :is_active (if (= "1" (str (:is_active m))) "1" "0")
     :status (str (:status m))
     :remark (str (:remark m))
     :now (ai-common/now-str)}))


(defn create-provider!
  "新增大模型提供方配置."
  [query-fn conn operator params]
  (let [rec (assoc (normalize-provider-record params) :create_by (str (:user-name operator)))]
    (validate-provider-params! rec)
    (when (= "1" (:is_active rec))
      (query-fn :clear-active-ai-providers! {}))
    (let [pid (db/insert-and-get-id! query-fn conn :create-ai-provider! rec)]
      (sanitize-provider (query-fn :find-ai-provider-by-id {:provider_id pid})))))


(defn update-provider!
  "更新模型提供方配置; api_key 留空时保留原有密钥."
  [query-fn operator provider-id params]
  (let [existing (query-fn :find-ai-provider-by-id {:provider_id provider-id})]
    (when-not existing
      (ai-common/fail! 404 "模型配置不存在"))
    (let [incoming-key (str/trim (str (or (:api_key params) "")))
          merged (merge existing (compact-map (dissoc params :api_key))
                        {:api_key (if (str/blank? incoming-key) (:api_key existing) incoming-key)})
          rec (assoc (normalize-provider-record merged)
                     :provider_id provider-id
                     :update_by (str (:user-name operator)))]
      (validate-provider-params! rec)
      (when (= "1" (:is_active rec))
        (query-fn :clear-active-ai-providers! {}))
      (query-fn :update-ai-provider! rec)
      (sanitize-provider (query-fn :find-ai-provider-by-id {:provider_id provider-id})))))


(defn delete-provider!
  "删除模型提供方配置 (不允许删除默认内置引擎 ID=1)."
  [query-fn provider-id]
  (when (= 1 (long provider-id))
    (ai-common/fail! "默认内置引擎不可删除"))
  (when-not (query-fn :find-ai-provider-by-id {:provider_id provider-id})
    (ai-common/fail! 404 "模型配置不存在"))
  (query-fn :delete-ai-provider! {:provider_id provider-id}))


(defn- env-provider-config
  [{:keys [base-url api-key model temperature confirm-write? timeout-ms]}]
  (when (and (not (str/blank? base-url)) (not (str/blank? model)))
    {:provider_id 0
     :provider_name (str "环境变量模型 (" model ")")
     :provider_type "openai"
     :base_url base-url
     :api_key (str api-key)
     :model model
     :temperature (str (or temperature "0.2"))
     :max_steps 6
     :confirm_write (if (false? confirm-write?) "0" "1")
     :timeout-ms timeout-ms}))


(def ^:private fallback-builtin
  {:provider_id 1
   :provider_name "内置自然语言引擎（免密钥开箱即用）"
   :provider_type "builtin"
   :model "builtin-intent-v1"
   :confirm_write "1"})


(defn- db-openai-ready?
  [p]
  (and p (= "openai" (:provider_type p)) (not (str/blank? (:base_url p)))))


(defn resolve-active-provider
  "解析当前生效模型配置: 数据库激活配置优先, 其次环境变量默认配置, 最后回退内置引擎."
  [query-fn env-defaults provider-id]
  (let [db-p (or (when provider-id (query-fn :find-ai-provider-by-id {:provider_id provider-id}))
                 (query-fn :find-active-ai-provider {}))
        env-p (env-provider-config env-defaults)]
    (cond
      (db-openai-ready? db-p) (assoc db-p :timeout-ms (:timeout-ms env-defaults))
      (and env-p (not (str/blank? (:api_key env-p)))) env-p
      db-p db-p
      :else fallback-builtin)))


(defn test-provider!
  "测试指定模型提供方连通性."
  [query-fn provider-id]
  (let [p (query-fn :find-ai-provider-by-id {:provider_id provider-id})]
    (when-not p
      (ai-common/fail! 404 "模型配置不存在"))
    (if (= "builtin" (:provider_type p))
      {:ok? true :latency_ms 1 :reply "内置自然语言引擎就绪"}
      (llm/test-connection! {:base-url (:base_url p)
                             :api-key (:api_key p)
                             :model (:model p)
                             :temperature (:temperature p)}))))
