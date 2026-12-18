(ns com.ruoyi.domain.system.api-token
  "个人 API / MCP 访问令牌 (PAT) 领域服务.

  安全设计:
  - 令牌格式: hcpms_pat_<48位十六进制随机数> (192 bit 熵);
  - 数据库仅存储 SHA-256 十六进制哈希与前 18 位展示前缀, 明文仅在创建时返回一次;
  - 每次鉴权只解析 user_id 与 scope_mode, 实际功能与项目权限仍实时从数据库读取;
  - 令牌权限范围 (read_only / read_write) 仅做裁剪, 绝不超出用户自身 RBAC 权限."
  (:require
    [clojure.string :as str]
    [integrant.core :as ig])
  (:import
    (java.security
      MessageDigest
      SecureRandom)
    (java.time
      Instant)
    (java.time.temporal
      ChronoUnit)
    (java.util
      UUID)))


(def token-prefix-tag "hcpms_pat_")

(def valid-scopes #{"read_only" "read_write"})

(def ^:private rng (SecureRandom.))


(defn pat-token?
  "判断原始 Bearer 令牌是否为个人访问令牌 (PAT)."
  [raw-token]
  (and (string? raw-token) (str/starts-with? raw-token token-prefix-tag)))


(defn sha256-hex
  "计算 UTF-8 字符串的 SHA-256 十六进制摘要."
  [s]
  (let [md (MessageDigest/getInstance "SHA-256")
        bs (.digest md (.getBytes (str s) "UTF-8"))]
    (apply str (map #(format "%02x" (bit-and 0xff %)) bs))))


(defn- random-hex
  [n-bytes]
  (let [buf (byte-array n-bytes)]
    (.nextBytes ^SecureRandom rng buf)
    (apply str (map #(format "%02x" (bit-and 0xff %)) buf))))


(defn- now-iso
  []
  (.toString (.truncatedTo (Instant/now) ChronoUnit/SECONDS)))


(defn- expired?
  [expires-at]
  (when (and (string? expires-at) (not (str/blank? expires-at)))
    (try
      (.isAfter (Instant/now) (Instant/parse expires-at))
      (catch Exception _ true))))


(defn- token-status
  [{:keys [revoked_at expires_at]}]
  (cond
    (and (string? revoked_at) (not (str/blank? revoked_at))) "revoked"
    (expired? expires_at) "expired"
    :else "active"))


(defn- sanitize-row
  [row]
  (-> (select-keys row [:token_id :user_id :name :token_prefix :scope_mode :expires_at :last_used_at :revoked_at :created_at])
      (assoc :status (token-status row))))


(defn create-token!
  "为当前用户创建新的个人访问令牌, 明文 token 仅在本次返回."
  [query-fn user-id {:keys [name scope_mode expires_days]}]
  (let [clean-name (str/trim (str (or name "")))
        scope (if (str/blank? (str scope_mode)) "read_only" (str/trim (str scope_mode)))
        days (when (some? expires_days)
               (let [d (if (number? expires_days) (long expires_days) (parse-long (str expires_days)))]
                 (when-not (and d (<= 1 d 365))
                   (throw (ex-info "有效期天数必须为 1 到 365 之间的整数" {:status 400 :token-error true})))
                 d))]
    (when (or (str/blank? clean-name) (> (count clean-name) 100))
      (throw (ex-info "令牌名称不能为空且不超过 100 字" {:status 400 :token-error true})))
    (when-not (contains? valid-scopes scope)
      (throw (ex-info "权限范围仅支持 read_only 或 read_write" {:status 400 :token-error true})))
    (let [raw-token (str token-prefix-tag (random-hex 24))
          prefix (subs raw-token 0 18)
          token-id (str (UUID/randomUUID))
          created (now-iso)
          expires (when days
                    (.toString (.truncatedTo (.plus (Instant/now) days ChronoUnit/DAYS) ChronoUnit/SECONDS)))
          row {:token_id token-id
               :user_id user-id
               :name clean-name
               :token_prefix prefix
               :token_hash (sha256-hex raw-token)
               :scope_mode scope
               :expires_at expires
               :created_at created}]
      (query-fn :insert-api-token! row)
      (assoc (sanitize-row row) :token raw-token))))


(defn list-tokens
  "列出当前用户的所有个人访问令牌 (不含哈希与明文)."
  [query-fn user-id]
  (mapv sanitize-row (query-fn :select-api-tokens-by-user {:user_id user-id})))


(defn revoke-token!
  "吊销当前用户拥有的令牌, 非本人令牌返回 false."
  [query-fn user-id token-id]
  (let [n (query-fn :revoke-api-token! {:token_id token-id :user_id user-id :revoked_at (now-iso)})]
    (pos? (long (or n 0)))))


(defn authenticate-token
  "验证原始 PAT, 有效时刷新 last_used_at 并返回令牌记录, 否则返回 nil."
  [query-fn raw-token]
  (when (pat-token? raw-token)
    (when-let [row (query-fn :select-api-token-by-hash {:token_hash (sha256-hex raw-token)})]
      (when (= "active" (token-status row))
        (try
          (query-fn :touch-api-token-used! {:token_id (:token_id row) :last_used_at (now-iso)})
          (catch Exception _ nil))
        (sanitize-row row)))))


(defmethod ig/init-key :app.system/api-token-service
  [_ {:keys [query-fn db]}]
  {:query-fn query-fn :db db})
