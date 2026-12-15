(ns com.ruoyi.web.controllers.system.user
  "用户管理控制器. 列表, 详情与全部写操作按当前用户的数据权限范围校验 (越权返回 403)."
  (:require
    [clojure.string :as str]
    [com.ruoyi.domain.system.data-scope :as data-scope]
    [com.ruoyi.domain.system.user :as user-service]
    [com.ruoyi.infra.online :as online]
    [com.ruoyi.web.controllers.common :as common]
    [ring.util.response :as response]))


(def editable-fields
  "用户管理可维护的字段 (账号创建后不可改名, 密码只经重置密码修改)."
  [:dept_id :nick_name :email :phonenumber :sex :status :remark])


(defn- init-password
  "重置与导入的默认密码: 读取参数 sys.user.initPassword."
  [user-service]
  (or (some-> ((:query-fn user-service) :find-config-by-key {:config_key "sys.user.initPassword"}) :config_value not-empty)
      "123456"))


(defn- revoke!
  "撤销该用户已签发的令牌 (停用, 删除, 重置密码)."
  [user-service user-id]
  (when-let [user ((:query-fn user-service) :find-user-by-id {:user_id user-id})]
    (online/revoke-user! user-id (:user_name user))))



(defn- parse-int
  [v]
  (when v (Integer/parseInt v)))


(defn- parse-id-list
  "解析 RuoYi 风格逗号分隔用户 ID."
  [ids]
  (->> (str/split (str ids) #",")
       (map str/trim)
       (remove str/blank?)
       (mapv parse-long)))


(defn- scope
  "当前实时身份 (权限中间件附加的 :actor) 的数据范围."
  [user-service request]
  (data-scope/scope-of (:query-fn user-service) (:actor request)))


(defn- check-user!
  "目标用户必须在当前用户的数据范围内."
  [user-service request user-id]
  (data-scope/check-user! (:query-fn user-service) (scope user-service request) user-id))


(defn- user-list-query
  "把 HTTP 字符串查询参数转换为用户列表领域查询参数."
  [raw scope]
  {:page-num (or (parse-int (get raw "page")) 1)
   :page-size (or (parse-int (get raw "size")) 10)
   :user_name (get raw "user_name")
   :phonenumber (get raw "phonenumber")
   :status (get raw "status")
   :dept_id (get raw "dept_id")
   :beginTime (get raw "beginTime")
   :endTime (get raw "endTime")
   :scope scope})


(defn- fail
  "失败响应: 字符串为 500; 异常取 ex-data 中的整数 :status (如 403 越权, 404 不存在)."
  [e]
  (let [status (when (instance? Throwable e) (:status (ex-data e)))
        msg (if (instance? Throwable e) (.getMessage ^Throwable e) (str e))]
    (-> (response/response {:code (if (integer? status) status 500) :msg msg})
        (response/content-type "application/json"))))


(defn list-users
  "查询用户列表(带时间范围,部门下级和数据权限过滤)."
  [{:keys [user-service]} request]
  (let [raw (:query-params request)
        params (user-list-query raw (scope user-service request))
        result (user-service/list-users user-service params)]
    (common/ok {:total (:total result) :rows (:rows result)})))


(defn get-user
  "获取用户详情."
  [{:keys [user-service]} request]
  (try
    (let [user-id (parse-long (get-in request [:path-params :id]))]
      (check-user! user-service request user-id)
      (common/ok (user-service/public-user (user-service/find-user-by-id user-service user-id))))
    (catch Exception e (fail e))))


(defn user-options
  "选人组件: 有效用户的编号, 账号, 昵称与部门."
  [{:keys [user-service]} _]
  (common/ok (user-service/user-options user-service)))


(def ^:private create-user-defaults
  "创建用户时的缺省值: 空串文本字段与默认类型/性别/状态."
  {:dept_id 1 :user_type "00" :sex "0" :status "0"
   :email "" :phonenumber "" :avatar "" :remark ""
   :roles [] :posts []})


(defn- create-user-params
  "合并缺省值与可编辑字段; 空字符串表单值被 muuntaja 解析为 nil, 需逐项兜底避免覆盖缺省."
  [body identity]
  (let [params (merge (assoc create-user-defaults :create_by (:user_name identity ""))
                      (select-keys body (into [:user_name :password :roles :posts] editable-fields)))]
    (-> params
        (update :email #(or % ""))
        (update :phonenumber #(or % ""))
        (update :avatar #(or % ""))
        (update :remark #(or % ""))
        (update :user_type #(or % "00"))
        (update :sex #(or % "0"))
        (update :status #(or % "0")))))


(defn- invalid-username?
  "登录账号只允许 2-30 位字母, 数字和下划线.

   之前没有字符集校验, 带引号/空格/表情的用户名也能创建并登录;
   SQL 虽然是参数化的不会真注入, 但账号里带引号只会给排查和展示添乱."
  [v]
  (let [s (str (or v ""))]
    (and (seq s) (not (re-matches #"[a-zA-Z0-9_]{2,30}" s)))))


(defn- too-long-nick?
  "昵称最长 30 字, 避免超出数据库列宽后被截断或报错."
  [v]
  (> (count (str (or v ""))) 30))


(defn- invalid-phone?
  "非空但不是 11 位大陆手机号."
  [v]
  (let [s (str (or v ""))]
    (and (seq s) (not (re-matches #"1[3-9]\d{9}" s)))))


(defn- invalid-email?
  "非空但不像邮箱."
  [v]
  (let [s (str (or v ""))]
    (and (seq s) (not (re-matches #"[^\s@]+@[^\s@]+\.[^\s@]+" s)))))


(defn- validate-contact
  "手机号/邮箱格式校验, 新增与修改共用; 未填 (空串或 nil) 不校验."
  [params]
  (cond
    (invalid-phone? (:phonenumber params)) "手机号码格式不正确, 应为 11 位手机号"
    (invalid-email? (:email params)) "邮箱格式不正确"
    :else nil))


(defn- check-create-user!
  "创建入口校验: 三个必填项与部门数据权限/角色授予权限."
  [user-service request params]
  (when-not (:user_name params) (throw (Exception. "用户名不能为空")))
  (when (invalid-username? (:user_name params)) (throw (Exception. "登录账号只能包含 2-30 位字母, 数字和下划线")))
  (when-not (:nick_name params) (throw (Exception. "用户昵称不能为空")))
  (when (too-long-nick? (:nick_name params)) (throw (Exception. "用户昵称不能超过 30 个字符")))
  (when-not (:password params) (throw (Exception. "密码不能为空")))
  (when-let [msg (validate-contact params)] (throw (Exception. msg)))
  (data-scope/check-dept! (scope user-service request) (:dept_id params))
  (user-service/check-role-grant! user-service (:actor request) (:roles params)))


(defn create-user
  "创建用户."
  [{:keys [user-service]} request]
  (try
    (let [params (create-user-params (:body-params request) (:identity request))]
      (check-create-user! user-service request params)
      (common/ok (str "创建成功: " (user-service/create-user! user-service params))))
    (catch Exception e
      (fail e))))


(defn update-user
  "更新用户 (不含账号与密码). 超级管理员用户不可在此修改; 停用会撤销其令牌."
  [{:keys [user-service]} request]
  (try
    (let [user-id (parse-long (get-in request [:path-params :id]))
          body (:body-params request)
          identity (:identity request)
          existing (user-service/find-user-by-id user-service user-id)]
      (when-not existing (throw (Exception. "用户不存在")))
      (user-service/check-user-allowed! user-id)
      (check-user! user-service request user-id)
      (when (too-long-nick? (:nick_name body)) (throw (Exception. "用户昵称不能超过 30 个字符")))
      (when-let [msg (validate-contact body)] (throw (Exception. msg)))
      (when (some? (:dept_id body))
        (data-scope/check-dept! (scope user-service request) (:dept_id body)))
      (when (contains? body :roles)
        (user-service/check-role-grant! user-service (:actor request)
                                        (into (vec (:roles body)) (map :role_id (:roles existing)))))
      (user-service/update-user! user-service
                                 (merge (select-keys body editable-fields)
                                        {:user-id user-id :update_by (:user_name identity "")}
                                        (when (contains? body :roles) {:roles (vec (:roles body))})
                                        (when (contains? body :posts) {:posts (vec (:posts body))})))
      (when (= "1" (str (:status body))) (revoke! user-service user-id))
      (common/ok "更新成功"))
    (catch Exception e
      (fail e))))


(defn delete-user
  "删除一个或多个用户,路径参数兼容逗号分隔 ID."
  [{:keys [user-service]} request]
  (try
    (let [user-ids (parse-id-list (get-in request [:path-params :id]))]
      (when (empty? user-ids)
        (throw (Exception. "请选择要删除的用户")))
      (when (some #{(get-in request [:identity :user-id])} user-ids)
        (throw (Exception. "当前用户不能删除")))
      (doseq [id user-ids]
        (user-service/check-user-allowed! id)
        (check-user! user-service request id))
      (user-service/delete-users! user-service user-ids)
      (doseq [id user-ids] (online/revoke-user! id nil))
      (common/ok "删除成功"))
    (catch Exception e
      (fail e))))


(defn change-status
  "修改用户状态; 停用立即撤销其令牌."
  [{:keys [user-service]} request]
  (try
    (let [user-id (parse-long (get-in request [:path-params :id]))
          status (get-in request [:path-params :status])
          identity (:identity request)]
      (user-service/check-user-allowed! user-id)
      (check-user! user-service request user-id)
      (when-not (#{"0" "1"} status) (throw (Exception. "状态只能为 0 或 1")))
      (when (and (= "1" status) (= user-id (:user-id identity)))
        (throw (Exception. "不能停用当前用户")))
      (user-service/update-user! user-service {:user-id user-id :status status :update_by (:user_name identity "")})
      (when (= "1" status) (revoke! user-service user-id))
      (common/ok "状态修改成功"))
    (catch Exception e
      (fail e))))


(defn reset-password
  "重置用户密码 (未提供时使用参数 sys.user.initPassword), 并撤销其已签发的令牌."
  [{:keys [user-service]} request]
  (try
    (let [user-id (parse-long (get-in request [:path-params :id]))
          password (or (not-empty (str (get-in request [:body-params :password] ""))) (init-password user-service))
          identity (:identity request)]
      (user-service/check-user-allowed! user-id)
      (check-user! user-service request user-id)
      (user-service/update-user! user-service {:user-id user-id :password password :update_by (:user_name identity "")})
      (revoke! user-service user-id)
      (common/ok "密码重置成功"))
    (catch Exception e
      (fail e))))


(defn auth-role
  "获取用户角色列表."
  [{:keys [user-service]} request]
  (try
    (let [user-id (parse-long (get-in request [:path-params :id]))]
      (check-user! user-service request user-id)
      (common/ok (user-service/get-user-roles user-service user-id)))
    (catch Exception e (fail e))))


(defn update-auth-role
  "分配用户角色."
  [{:keys [user-service]} request]
  (try
    (let [user-id (parse-long (get-in request [:path-params :id]))
          role-ids (vec (get-in request [:body-params :role_ids]))]
      (user-service/check-user-allowed! user-id)
      (check-user! user-service request user-id)
      (user-service/check-role-grant! user-service (:actor request)
                                      (into role-ids (map :role_id (user-service/get-user-roles user-service user-id))))
      (user-service/update-user-roles! user-service {:user-id user-id :role-ids role-ids})
      (common/ok "角色分配成功"))
    (catch Exception e
      (fail e))))
