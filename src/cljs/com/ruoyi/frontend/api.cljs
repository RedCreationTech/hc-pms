(ns com.ruoyi.frontend.api
  "HTTP API 客户端封装."
  (:require
    [ajax.core :as ajax]
    [clojure.string :as str]
    [re-frame.core :as rf]
    [re-frame.db :as rf-db]))


(def api-base "/api")


(defn- get-token
  []
  (get-in @rf-db/app-db [:auth :token]))


(defn- request
  "发起 HTTP 请求,从 re-frame app-db 读取 token (也可显式传入 :token).
  已登录状态下收到 401 (令牌过期或已被退出, 强退, 停用, 改密撤销) 时回到登录页."
  [{:keys [method uri params on-success on-error token]}]
  (let [token (or token (get-token))]
    (ajax/ajax-request
      {:method method
       :uri (str api-base uri)
       :params params
       :headers (when token {"Authorization" (str "Bearer " token)})
       :format (ajax/json-request-format)
       :response-format (ajax/json-response-format {:keywords? true})
       :handler (fn [[ok result]]
                  (if ok
                    (on-success result)
                    (do (when (and token (= 401 (:status result)) (not= uri "/auth/logout"))
                          (rf/dispatch [:auth/session-expired]))
                        (on-error result))))})))


(defn pms-request
  "请求 PMS 资源,沿用系统 JWT 与统一 HTTP 编解码."
  [method path params on-success on-error]
  (request {:method method :uri (str "/pms" path) :params params
            :on-success on-success :on-error on-error}))


(defn pms-batch-download-documents
  "以授权JWT POST 批量下载请求, 将服务器打包的ZIP证据保存到本地."
  [path ids filename on-error]
  (let [token (get-token)
        headers (cond-> {"Content-Type" "application/json"}
                  token (assoc "Authorization" (str "Bearer " token)))]
    (-> (js/fetch (str api-base "/pms" path)
                  #js {:method "POST"
                       :headers (clj->js headers)
                       :body (.stringify js/JSON (clj->js {:record_ids (vec ids)}))})
        (.then (fn [resp]
                 (if (.-ok resp)
                   (.blob resp)
                   (js/Promise.reject (js/Error. (str "批量下载失败: " (.-status resp)))))))
        (.then (fn [blob]
                 (let [url (js/URL.createObjectURL blob)
                       a (.createElement js/document "a")]
                   (set! (.-href a) url)
                   (set! (.-download a) filename)
                   (.appendChild (.-body js/document) a)
                   (.click a)
                   (.removeChild (.-body js/document) a)
                   (js/URL.revokeObjectURL url))))
        (.catch (fn [e] (when on-error (on-error e)))))))


(defn- auth-headers
  [extra]
  (let [token (get-token)]
    (clj->js (cond-> extra token (assoc "Authorization" (str "Bearer " token))))))


(defn- envelope
  "把 fetch 响应解析为统一 JSON 信封 {:code :msg :data}; 非 JSON 响应按状态码合成信封."
  [resp]
  (-> (.text resp)
      (.then (fn [text]
               (try (js->clj (.parse js/JSON text) :keywordize-keys true)
                    (catch :default _ {:code (.-status resp) :msg (str "HTTP " (.-status resp)) :data nil}))))))


(defn pms-upload
  "以 multipart 上传真实文件 (FormData 含业务字段与项目版本), 返回统一信封给调用方判定 code."
  [path form-data on-success on-error]
  (-> (js/fetch (str api-base "/pms" path) #js {:method "POST" :headers (auth-headers {}) :body form-data})
      (.then envelope)
      (.then (fn [body] (if (= 200 (:code body)) (on-success body) (on-error body))))
      (.catch (fn [e] (on-error {:code 0 :msg (.-message e)})))))


(defn pms-fetch-blob
  "以授权JWT GET 二进制资源 (预览/下载), 成功时回调 blob 与响应头, 失败时回调信封."
  [path on-blob on-error]
  (-> (js/fetch (str api-base "/pms" path) #js {:method "GET" :headers (auth-headers {})})
      (.then (fn [resp]
               (if (.-ok resp)
                 (.then (.blob resp) (fn [blob]
                                       (on-blob blob {:sha256 (.get (.-headers resp) "X-Content-SHA256")
                                                      :content-type (.get (.-headers resp) "Content-Type")
                                                      :kind (.get (.-headers resp) "X-Content-Kind")})))
                 (.then (envelope resp) on-error))))
      (.catch (fn [e] (on-error {:code 0 :msg (.-message e)})))))


(defn save-blob!
  "把 blob 保存为本地文件."
  [blob filename]
  (let [url (js/URL.createObjectURL blob)
        a (.createElement js/document "a")]
    (set! (.-href a) url)
    (set! (.-download a) filename)
    (.appendChild (.-body js/document) a)
    (.click a)
    (.removeChild (.-body js/document) a)
    (js/URL.revokeObjectURL url)))


(defn login
  "用户登录."
  [params on-success on-error]
  (request {:method :post :uri "/auth/login" :params params
            :on-success on-success :on-error on-error}))


(defn get-info
  "获取当前用户信息."
  [on-success on-error]
  (request {:method :get :uri "/auth/getInfo"
            :on-success on-success :on-error on-error}))


(defn- as-rows
  "把选项接口返回的数组包装成列表接口的 {:data {:rows ..}} 形状, 便于复用既有回调."
  [on-success]
  (fn [resp]
    (let [data (:data resp)]
      (on-success (assoc resp :data {:rows data :total (count data)})))))


(defn user-options
  "选人组件: 有效用户 (仅需登录)."
  [_params on-success on-error]
  (request {:method :get :uri "/system/user/options"
            :on-success (as-rows on-success) :on-error on-error}))


(defn dept-options
  "选部门组件: 有效部门 (仅需登录)."
  [_params on-success on-error]
  (request {:method :get :uri "/system/dept/options"
            :on-success (as-rows on-success) :on-error on-error}))


(defn role-options
  "选角色组件: 角色编号, 名称与字符 (仅需登录)."
  [_params on-success on-error]
  (request {:method :get :uri "/system/role/optionselect"
            :on-success (as-rows on-success) :on-error on-error}))


(defn post-options
  "选岗位组件: 有效岗位 (仅需登录)."
  [_params on-success on-error]
  (request {:method :get :uri "/system/post/options"
            :on-success (as-rows on-success) :on-error on-error}))


(defn list-users
  "获取用户列表."
  [params on-success on-error]
  (request {:method :get :uri "/system/user" :params params
            :on-success on-success :on-error on-error}))


(defn get-user
  "获取用户详情."
  [user-id on-success on-error]
  (request {:method :get :uri (str "/system/user/" user-id)
            :on-success on-success :on-error on-error}))


(defn create-user
  "新增用户."
  [params on-success on-error]
  (request {:method :post :uri "/system/user" :params params
            :on-success on-success :on-error on-error}))


(defn update-user
  "更新用户."
  [user-id params on-success on-error]
  (request {:method :put :uri (str "/system/user/" user-id) :params params
            :on-success on-success :on-error on-error}))


(defn delete-user
  "删除用户."
  [user-id on-success on-error]
  (request {:method :delete :uri (str "/system/user/" user-id)
            :on-success on-success :on-error on-error}))


(defn change-user-status
  "修改用户状态."
  [user-id status on-success on-error]
  (request {:method :put :uri (str "/system/user/" user-id "/status/" status)
            :on-success on-success :on-error on-error}))


(defn reset-user-password
  "重置用户密码."
  [user-id password on-success on-error]
  (request {:method :put :uri (str "/system/user/" user-id "/resetPwd")
            :params {:password password}
            :on-success on-success :on-error on-error}))


(defn get-user-roles
  "获取用户已分配角色."
  [user-id on-success on-error]
  (request {:method :get :uri (str "/system/user/" user-id "/authRole")
            :on-success on-success :on-error on-error}))


(defn update-user-roles
  "更新用户角色."
  [user-id role-ids on-success on-error]
  (request {:method :put :uri (str "/system/user/" user-id "/authRole")
            :params {:role_ids role-ids}
            :on-success on-success :on-error on-error}))


(defn export-users
  "导出用户数据."
  [params]
  ;; 需要实现文件下载
  (js/console.log "导出用户" params))


;; ─── 角色管理 ──────────────────────────────────────────────────────

(defn list-roles
  "获取角色列表."
  [params on-success on-error]
  (request {:method :get :uri "/system/role" :params params
            :on-success on-success :on-error on-error}))


(defn create-role
  "新增角色."
  [params on-success on-error]
  (request {:method :post :uri "/system/role" :params params
            :on-success on-success :on-error on-error}))


(defn update-role
  "更新角色."
  [id params on-success on-error]
  (request {:method :put :uri (str "/system/role/" id) :params params
            :on-success on-success :on-error on-error}))


(defn delete-role
  "删除角色."
  [id on-success on-error]
  (request {:method :delete :uri (str "/system/role/" id)
            :on-success on-success :on-error on-error}))


(defn change-role-status
  "修改角色状态."
  [id status on-success on-error]
  (request {:method :put :uri (str "/system/role/" id) :params {:status status}
            :on-success on-success :on-error on-error}))


(defn get-role-dept-tree
  "获取角色部门树."
  [role-id on-success on-error]
  (request {:method :get :uri (str "/system/role/deptTree/" role-id)
            :on-success on-success :on-error on-error}))


(defn set-role-data-scope
  "设置角色数据权限."
  [params on-success on-error]
  (request {:method :put :uri "/system/role/dataScope" :params params
            :on-success on-success :on-error on-error}))


(defn list-role-allocated-users
  "获取角色已分配用户."
  [params on-success on-error]
  (request {:method :get :uri "/system/role/authUser/allocatedList" :params params
            :on-success on-success :on-error on-error}))


(defn list-role-unallocated-users
  "获取角色未分配用户."
  [params on-success on-error]
  (request {:method :get :uri "/system/role/authUser/unallocatedList" :params params
            :on-success on-success :on-error on-error}))


(defn cancel-role-auth-user
  "取消用户角色授权."
  [params on-success on-error]
  (request {:method :put :uri "/system/role/authUser/cancel" :params params
            :on-success on-success :on-error on-error}))


(defn cancel-role-auth-user-all
  "批量取消用户角色授权. 后端按查询参数 role_id 与 user_ids (逗号分隔) 接收."
  [{:keys [role_id user_ids]} on-success on-error]
  (request {:method :put
            :uri (str "/system/role/authUser/cancelAll?role_id=" role_id "&user_ids=" (js/encodeURIComponent (str user_ids)))
            :on-success on-success :on-error on-error}))


(defn select-role-auth-user-all
  "批量授权用户角色. 后端按查询参数 role_id 与 user_ids (逗号分隔) 接收."
  [{:keys [role_id user_ids]} on-success on-error]
  (request {:method :put
            :uri (str "/system/role/authUser/selectAll?role_id=" role_id "&user_ids=" (js/encodeURIComponent (str user_ids)))
            :on-success on-success :on-error on-error}))


;; ─── 菜单管理 ──────────────────────────────────────────────────────

(defn list-menus
  "获取菜单列表."
  [params on-success on-error]
  (request {:method :get :uri "/system/menu" :params params
            :on-success on-success :on-error on-error}))


(defn create-menu
  "新增菜单."
  [params on-success on-error]
  (request {:method :post :uri "/system/menu" :params params
            :on-success on-success :on-error on-error}))


(defn update-menu
  "更新菜单."
  [id params on-success on-error]
  (request {:method :put :uri (str "/system/menu/" id) :params params
            :on-success on-success :on-error on-error}))


(defn delete-menu
  "删除菜单."
  [id on-success on-error]
  (request {:method :delete :uri (str "/system/menu/" id)
            :on-success on-success :on-error on-error}))


(defn change-menu-status
  "修改菜单状态."
  [id status on-success on-error]
  (request {:method :put :uri (str "/system/menu/" id) :params {:status status}
            :on-success on-success :on-error on-error}))


(defn save-menu-sort
  "保存菜单排序.与 RuoYi-Vue 保持一致,只提交变化项的 menuIds/orderNums 字符串."
  [items on-success on-error]
  (request {:method :put
            :uri "/system/menu/sort"
            :params {:menuIds (str/join "," (map :menu_id items))
                     :orderNums (str/join "," (map :order_num items))}
            :on-success on-success
            :on-error on-error}))


;; ─── 部门管理 ──────────────────────────────────────────────────────

(defn list-depts
  "获取部门列表."
  [params on-success on-error]
  (request {:method :get :uri "/system/dept" :params params
            :on-success on-success :on-error on-error}))


(defn user-dept-tree
  "用户管理左侧部门树 (有用户管理权限即可, 按数据权限过滤)."
  [on-success on-error]
  (request {:method :get :uri "/system/user/deptTree"
            :on-success on-success :on-error on-error}))


(defn create-dept
  "新增部门."
  [params on-success on-error]
  (request {:method :post :uri "/system/dept" :params params
            :on-success on-success :on-error on-error}))


(defn update-dept
  "更新部门."
  [id params on-success on-error]
  (request {:method :put :uri (str "/system/dept/" id) :params params
            :on-success on-success :on-error on-error}))


(defn delete-dept
  "删除部门."
  [id on-success on-error]
  (request {:method :delete :uri (str "/system/dept/" id)
            :on-success on-success :on-error on-error}))


(defn change-dept-status
  "修改部门状态."
  [id status on-success on-error]
  (request {:method :put :uri (str "/system/dept/" id) :params {:status status}
            :on-success on-success :on-error on-error}))


;; ─── 岗位管理 ──────────────────────────────────────────────────────

(defn list-posts
  "获取岗位列表."
  [params on-success on-error]
  (request {:method :get :uri "/system/post" :params params
            :on-success on-success :on-error on-error}))


(defn create-post
  "新增岗位."
  [params on-success on-error]
  (request {:method :post :uri "/system/post" :params params
            :on-success on-success :on-error on-error}))


(defn update-post
  "更新岗位."
  [id params on-success on-error]
  (request {:method :put :uri (str "/system/post/" id) :params params
            :on-success on-success :on-error on-error}))


(defn delete-post
  "删除岗位."
  [id on-success on-error]
  (request {:method :delete :uri (str "/system/post/" id)
            :on-success on-success :on-error on-error}))


(defn change-post-status
  "修改岗位状态."
  [id status on-success on-error]
  (request {:method :put :uri (str "/system/post/" id) :params {:status status}
            :on-success on-success :on-error on-error}))


(defn list-dict-types
  "获取字典类型列表."
  [params on-success on-error]
  (request {:method :get :uri "/system/dict/type" :params params
            :on-success on-success :on-error on-error}))


(defn list-dict-data
  "获取字典数据列表."
  [params on-success on-error]
  (request {:method :get :uri "/system/dict/data" :params params
            :on-success on-success :on-error on-error}))


(defn list-configs
  "获取参数配置列表."
  [params on-success on-error]
  (request {:method :get :uri "/system/config" :params params
            :on-success on-success :on-error on-error}))


(defn list-oper-logs
  "获取操作日志列表."
  [params on-success on-error]
  (request {:method :get :uri "/system/oper-log" :params params
            :on-success on-success :on-error on-error}))


(defn list-login-logs
  "获取登录日志列表."
  [params on-success on-error]
  (request {:method :get :uri "/system/login-log" :params params
            :on-success on-success :on-error on-error}))


(defn list-online-users
  "获取在线用户列表."
  [params on-success on-error]
  (request {:method :get :uri "/system/online" :params params
            :on-success on-success :on-error on-error}))


(defn list-jobs
  "获取定时任务列表."
  [params on-success on-error]
  (request {:method :get :uri "/system/job" :params params
            :on-success on-success :on-error on-error}))


(defn list-job-logs
  "获取定时任务日志."
  [params on-success on-error]
  (request {:method :get :uri "/system/job-log" :params params
            :on-success on-success :on-error on-error}))


(defn logout
  "用户登出: 用退出前的令牌通知服务端撤销会话."
  [token on-success on-error]
  (request {:method :post :uri "/auth/logout" :token token
            :on-success on-success :on-error on-error}))


(defn login-config
  "登录页配置: 是否需要验证码, 是否开放注册 (无需登录)."
  [on-success on-error]
  (request {:method :get :uri "/auth/loginConfig" :on-success on-success :on-error on-error}))


;; ─── 服务器监控 ──────────────────────────────────────────────────────

(defn get-datasource
  "获取数据源监控信息."
  [on-success on-error]
  (request {:method :get :uri "/system/datasource"
            :on-success on-success :on-error on-error}))


(defn get-server-info
  "获取服务器信息."
  [on-success on-error]
  (request {:method :get :uri "/system/server"
            :on-success on-success :on-error on-error}))


(defn get-dashboard-stats
  "获取首页仪表盘统计数据."
  [on-success on-error]
  (request {:method :get :uri "/system/dashboard/stats"
            :on-success on-success :on-error on-error}))


(defn get-integrant-info
  "获取 Integrant 配置,依赖图与运行时系统摘要."
  [on-success on-error]
  (request {:method :get :uri "/system/integrant"
            :on-success on-success :on-error on-error}))


(defn set-integrant-trace
  "开启/关闭某个 Integrant 函数组件的调用追踪."
  [key enabled? on-success on-error]
  (request {:method :post :uri (str "/system/integrant/trace/" key)
            :params {:enabled enabled?}
            :on-success on-success :on-error on-error}))


(defn get-integrant-trace-logs
  "获取某个 Integrant 函数组件的追踪日志."
  [key on-success on-error]
  (request {:method :get :uri (str "/system/integrant/trace/" key)
            :on-success on-success :on-error on-error}))


;; ─── 缓存监控 ──────────────────────────────────────────────────────

(defn get-cache-info
  "获取缓存信息."
  [on-success on-error]
  (request {:method :get :uri "/system/cache"
            :on-success on-success :on-error on-error}))


(defn get-cache-keys
  "获取缓存键列表."
  [on-success on-error]
  (request {:method :get :uri "/system/cache/keys"
            :on-success on-success :on-error on-error}))


(defn clear-cache
  "清空缓存."
  [on-success on-error]
  (request {:method :delete :uri "/system/cache"
            :on-success on-success :on-error on-error}))


(defn get-cache-names
  "获取缓存名称列表."
  [on-success on-error]
  (request {:method :get :uri "/system/cache/getNames"
            :on-success on-success :on-error on-error}))


(defn get-cache-keys-by-name
  "获取指定缓存名称的键列表."
  [cache-name on-success on-error]
  (request {:method :get :uri (str "/system/cache/getKeys/" cache-name)
            :on-success on-success :on-error on-error}))


(defn get-cache-value
  "获取缓存值."
  [cache-name cache-key on-success on-error]
  (request {:method :get :uri (str "/system/cache/getValue/" cache-name "/" cache-key)
            :on-success on-success :on-error on-error}))


(defn clear-cache-name
  "清除指定缓存."
  [cache-name on-success on-error]
  (request {:method :delete :uri (str "/system/cache/clearCacheName/" cache-name)
            :on-success on-success :on-error on-error}))


(defn clear-cache-key
  "清除指定缓存键."
  [cache-name cache-key on-success on-error]
  (request {:method :delete :uri (str "/system/cache/clearCacheKey/" cache-name "/" cache-key)
            :on-success on-success :on-error on-error}))


;; ─── 通知公告 ──────────────────────────────────────────────────────

(defn list-notices
  "获取通知公告列表."
  [params on-success on-error]
  (request {:method :get :uri "/system/notice" :params params
            :on-success on-success :on-error on-error}))


(defn create-notice
  "新增通知公告."
  [params on-success on-error]
  (request {:method :post :uri "/system/notice" :params params
            :on-success on-success :on-error on-error}))


(defn update-notice
  "更新通知公告."
  [id params on-success on-error]
  (request {:method :put :uri (str "/system/notice/" id) :params params
            :on-success on-success :on-error on-error}))


(defn delete-notice
  "删除通知公告."
  [id on-success on-error]
  (request {:method :delete :uri (str "/system/notice/" id)
            :on-success on-success :on-error on-error}))


;; ─── 个人信息 ──────────────────────────────────────────────────────

(defn get-profile
  "获取个人信息."
  [on-success on-error]
  (request {:method :get :uri "/system/profile"
            :on-success on-success :on-error on-error}))


(defn update-profile
  "更新个人信息."
  [params on-success on-error]
  (request {:method :put :uri "/system/profile" :params params
            :on-success on-success :on-error on-error}))


(defn change-password
  "修改密码."
  [params on-success on-error]
  (request {:method :put :uri "/system/profile/password" :params params
            :on-success on-success :on-error on-error}))


(defn list-profile-tokens
  "获取当前用户的 MCP/API 个人访问令牌列表."
  [on-success on-error]
  (request {:method :get :uri "/system/profile/tokens"
            :on-success on-success :on-error on-error}))


(defn create-profile-token
  "创建 MCP/API 个人访问令牌."
  [params on-success on-error]
  (request {:method :post :uri "/system/profile/tokens" :params params
            :on-success on-success :on-error on-error}))


(defn revoke-profile-token
  "吊销当前用户的指定个人访问令牌."
  [token-id on-success on-error]
  (request {:method :delete :uri (str "/system/profile/tokens/" token-id)
            :on-success on-success :on-error on-error}))


(defn upload-file
  "通用文件上传(multipart FormData)."
  [form-data on-success on-error]
  (ajax/ajax-request
    {:method :post
     :uri (str api-base "/common/upload")
     :body form-data
     :headers (when-let [token (get-token)]
                {"Authorization" (str "Bearer " token)})
     :response-format (ajax/json-response-format {:keywords? true})
     :handler (fn [[ok result]]
                (if ok (on-success result) (on-error result)))}))


(defn upload-avatar
  "上传头像."
  [form-data on-success on-error]
  (ajax/ajax-request
    {:method :post
     :uri (str api-base "/system/profile/avatar")
     :body form-data
     :headers (when-let [token (get-token)]
                {"Authorization" (str "Bearer " token)})
     :response-format (ajax/json-response-format {:keywords? true})
     :handler (fn [[ok result]]
                (if ok
                  (on-success result)
                  (on-error result)))}))


;; ─── 菜单树 ──────────────────────────────────────────────────────

(defn menu-tree
  "获取菜单树(用于角色权限分配)."
  [on-success on-error]
  (request {:method :get :uri "/system/menu/treeselect"
            :on-success on-success :on-error on-error}))


;; ─── 配置管理 ──────────────────────────────────────────────────────

(defn create-config
  "新增参数配置."
  [params on-success on-error]
  (request {:method :post :uri "/system/config" :params params
            :on-success on-success :on-error on-error}))


(defn update-config
  "更新参数配置."
  [id params on-success on-error]
  (request {:method :put :uri (str "/system/config/" id) :params params
            :on-success on-success :on-error on-error}))


(defn delete-config
  "删除参数配置."
  [id on-success on-error]
  (request {:method :delete :uri (str "/system/config/" id)
            :on-success on-success :on-error on-error}))


;; ─── 操作日志 ──────────────────────────────────────────────────────

(defn clear-oper-logs
  "清空操作日志."
  [on-success on-error]
  (request {:method :delete :uri "/system/oper-log"
            :on-success on-success :on-error on-error}))


(defn delete-oper-logs
  "删除操作日志."
  [ids on-success on-error]
  (request {:method :delete :uri (str "/system/oper-log/" ids)
            :on-success on-success :on-error on-error}))


;; ─── 登录日志 ──────────────────────────────────────────────────────

(defn clear-login-logs
  "清空登录日志."
  [on-success on-error]
  (request {:method :delete :uri "/system/login-log"
            :on-success on-success :on-error on-error}))


(defn unlock-login-user
  "解除账户的登录失败锁定."
  [user-name on-success on-error]
  (request {:method :put :uri (str "/system/login-log/unlock/" (js/encodeURIComponent user-name))
            :on-success on-success :on-error on-error}))


(defn delete-login-logs
  "删除登录日志."
  [ids on-success on-error]
  (request {:method :delete :uri (str "/system/login-log/" ids)
            :on-success on-success :on-error on-error}))


;; ─── 在线用户 ──────────────────────────────────────────────────────

(defn force-logout
  "强制登出用户."
  [token-id on-success on-error]
  (request {:method :delete
            :uri (str "/system/online/" (js/encodeURIComponent (str token-id)))
            :on-success on-success :on-error on-error}))


;; ─── 导入导出 ──────────────────────────────────────────────────────

(defn export-users-csv
  "导出用户CSV."
  [params on-success on-error]
  (ajax/ajax-request
    {:method :get
     :uri (str api-base "/system/user/export")
     :params params
     :headers (when-let [token (get-token)]
                {"Authorization" (str "Bearer " token)})
     :response-format {:content-type "text/csv"
                       :description "CSV"
                       :read (fn [xhrio] (.-responseText xhrio))
                       :type :text}
     :handler (fn [[ok result]]
                (if ok
                  (on-success (:body result))
                  (on-error result)))}))


(defn import-users-csv
  "导入用户CSV."
  [file update-support? on-success on-error]
  (let [form-data (js/FormData.)]
    (.append form-data "file" file)
    (ajax/ajax-request
      {:method :post
       :uri (str api-base "/system/user/import")
       :params {:updateSupport (if update-support? 1 0)}
       :body form-data
       :headers (when-let [token (get-token)] {"Authorization" (str "Bearer " token)})
       :response-format (ajax/json-response-format {:keywords? true})
       :handler (fn [[ok result]]
                  (if ok (on-success result) (on-error result)))})))


;; ─── 定时任务 ──────────────────────────────────────────────────────

(defn create-job
  "新增定时任务."
  [params on-success on-error]
  (request {:method :post :uri "/system/job" :params params
            :on-success on-success :on-error on-error}))


(defn update-job
  "更新定时任务."
  [id params on-success on-error]
  (request {:method :put :uri (str "/system/job/" id) :params params
            :on-success on-success :on-error on-error}))


(defn delete-job
  "删除定时任务."
  [id on-success on-error]
  (request {:method :delete :uri (str "/system/job/" id)
            :on-success on-success :on-error on-error}))


(defn run-job-once
  "立即执行一次定时任务."
  [job-id on-success on-error]
  (request {:method :put :uri (str "/system/job/" job-id "/run")
            :on-success on-success :on-error on-error}))


;; ─── 字典类型 CRUD ────────────────────────────────────────────────────────────

(defn create-dict-type
  "新增字典类型."
  [params on-success on-error]
  (request {:method :post :uri "/system/dict/type" :params params
            :on-success on-success :on-error on-error}))


(defn update-dict-type
  "更新字典类型."
  [id params on-success on-error]
  (request {:method :put :uri (str "/system/dict/type/" id) :params params
            :on-success on-success :on-error on-error}))


(defn delete-dict-type
  "删除字典类型."
  [id on-success on-error]
  (request {:method :delete :uri (str "/system/dict/type/" id)
            :on-success on-success :on-error on-error}))


;; ─── 字典数据 CRUD ────────────────────────────────────────────────────────────

(defn create-dict-data
  "新增字典数据."
  [params on-success on-error]
  (request {:method :post :uri "/system/dict/data" :params params
            :on-success on-success :on-error on-error}))


(defn update-dict-data
  "更新字典数据."
  [id params on-success on-error]
  (request {:method :put :uri (str "/system/dict/data/" id) :params params
            :on-success on-success :on-error on-error}))


(defn delete-dict-data
  "删除字典数据."
  [id on-success on-error]
  (request {:method :delete :uri (str "/system/dict/data/" id)
            :on-success on-success :on-error on-error}))


;; ─── 通用导出函数 ──────────────────────────────────────────────────────

(defn export-generic-csv
  "通用导出CSV."
  [url filename params]
  (let [token (get-token)
        headers (if token {"Authorization" (str "Bearer " token)} {})
        query-str (when (seq params)
                    (str "?" (clojure.string/join "&"
                                                  (map (fn [[k v]] (str (name k) "=" (js/encodeURIComponent (str v))))
                                                       params))))]
    (-> (js/fetch (str api-base url (or query-str ""))
                  (clj->js {:method "GET"
                            :headers (clj->js headers)}))
        (.then (fn [resp]
                 (if (.-ok resp)
                   (.blob resp)
                   (throw (js/Error. (str "Export failed: " (.-status resp)))))))
        (.then (fn [blob]
                 (let [url (js/URL.createObjectURL blob)
                       a (js/document.createElement "a")]
                   (set! (.-href a) url)
                   (set! (.-download a) (or filename "export.csv"))
                   (.appendChild (.-body js/document) a)
                   (.click a)
                   (.removeChild (.-body js/document) a)
                   (js/URL.revokeObjectURL url)))))))


(defn export-roles
  [params]
  (export-generic-csv "/system/role/export" "角色数据.csv" params))


(defn export-menus
  [params]
  (export-generic-csv "/system/menu/export" "菜单数据.csv" params))


(defn export-depts
  [params]
  (export-generic-csv "/system/dept/export" "部门数据.csv" params))


(defn export-posts
  [params]
  (export-generic-csv "/system/post/export" "岗位数据.csv" params))


(defn export-dicts
  [params]
  (export-generic-csv "/system/dict/type/export" "字典数据.csv" params))


(defn export-configs
  [params]
  (export-generic-csv "/system/config/export" "参数数据.csv" params))


(defn export-operlogs
  [params]
  (export-generic-csv "/monitor/operlog/export" "操作日志.csv" params))


(defn export-loginlogs
  [params]
  (export-generic-csv "/monitor/logininfor/export" "登录日志.csv" params))


(defn get-role
  "获取角色详情."
  [id on-success on-error]
  (request {:method :get :uri (str "/system/role/" id)
            :on-success on-success :on-error on-error}))


;; ─── BPM 流程 ──────────────────────────────────────────────────────

(defn bpm-list-models
  [params on-success on-error]
  (request {:method :get :uri "/business/bpm/model" :params params
            :on-success on-success :on-error on-error}))


(defn bpm-create-model
  [params on-success on-error]
  (request {:method :post :uri "/business/bpm/model" :params params
            :on-success on-success :on-error on-error}))


(defn bpm-list-categories
  [params on-success on-error]
  (request {:method :get :uri "/business/bpm/category" :params params
            :on-success on-success :on-error on-error}))


;; ─── P1:分类管理 / 模型排序 / 删除 ─────────────────────────────────
(defn bpm-create-category
  [params on-success on-error]
  (request {:method :post :uri "/business/bpm/category" :params params
            :on-success on-success :on-error on-error}))


(defn bpm-update-category
  [id params on-success on-error]
  (request {:method :put :uri (str "/business/bpm/category/" id) :params params
            :on-success on-success :on-error on-error}))


(defn bpm-delete-category
  [id on-success on-error]
  (request {:method :delete :uri (str "/business/bpm/category/" id)
            :on-success on-success :on-error on-error}))


(defn bpm-sort-categories
  [ids on-success on-error]
  (request {:method :put :uri "/business/bpm/category/sort" :params {:ids ids}
            :on-success on-success :on-error on-error}))


(defn bpm-sort-models
  [ids on-success on-error]
  (request {:method :put :uri "/business/bpm/model/sort" :params {:ids ids}
            :on-success on-success :on-error on-error}))


(defn bpm-delete-model
  [id on-success on-error]
  (request {:method :delete :uri (str "/business/bpm/model/" id)
            :on-success on-success :on-error on-error}))


(defn bpm-get-form
  [id on-success on-error]
  (request {:method :get :uri (str "/business/bpm/form/" id)
            :on-success on-success :on-error on-error}))


(defn bpm-list-forms
  [params on-success on-error]
  (request {:method :get :uri "/business/bpm/form" :params params
            :on-success on-success :on-error on-error}))


(defn bpm-deploy-model
  [id on-success on-error]
  (request {:method :post :uri (str "/business/bpm/model/deploy/" id)
            :on-success on-success :on-error on-error}))


(defn bpm-list-instances
  [params on-success on-error]
  (request {:method :get :uri "/business/bpm/instance" :params params
            :on-success on-success :on-error on-error}))


(defn bpm-start-instance
  [params on-success on-error]
  (request {:method :post :uri "/business/bpm/instance" :params params
            :on-success on-success :on-error on-error}))


(defn bpm-list-todo
  ([on-success on-error] (bpm-list-todo {} on-success on-error))
  ([params on-success on-error]
   (request {:method :get :uri "/business/bpm/todo"
             :params params :on-success on-success :on-error on-error})))


(defn bpm-list-done
  ([on-success on-error] (bpm-list-done {} on-success on-error))
  ([params on-success on-error]
   (request {:method :get :uri "/business/bpm/done"
             :params params :on-success on-success :on-error on-error})))


(defn bpm-task-detail
  [task-id on-success on-error]
  (request {:method :get :uri (str "/business/bpm/task/" task-id "/detail")
            :on-success on-success :on-error on-error}))


(defn bpm-approve-task
  "审批通过.sign-pic-url 可选:手写签名图 URL.
   next-user-ids 可选(用户名列表):APPROVE_USER_SELECT 节点指定的下一节点审批人."
  ([task-id comment on-success on-error]
   (bpm-approve-task task-id comment nil on-success on-error))
  ([task-id comment sign-pic-url on-success on-error]
   (bpm-approve-task task-id comment sign-pic-url nil on-success on-error))
  ([task-id comment sign-pic-url next-user-ids on-success on-error]
   (request {:method :post :uri (str "/business/bpm/task/" task-id "/approve")
             :params (cond-> {:comment comment}
                       sign-pic-url (assoc :sign_pic_url sign-pic-url)
                       (seq next-user-ids) (assoc :next_user_ids next-user-ids))
             :on-success on-success :on-error on-error})))


(defn bpm-transfer-task
  [task-id to-user on-success on-error]
  (request {:method :post :uri (str "/business/bpm/task/" task-id "/transfer")
            :params {:to_user to-user}
            :on-success on-success :on-error on-error}))


(defn bpm-delegate-task
  [task-id to-user on-success on-error]
  (request {:method :post :uri (str "/business/bpm/task/" task-id "/delegate")
            :params {:to_user to-user}
            :on-success on-success :on-error on-error}))


(defn bpm-resolve-task
  "委派办结:被委派人办完事项后任务回到 owner 待办."
  [task-id on-success on-error]
  (request {:method :post :uri "/business/bpm/task/resolve"
            :params {:taskId task-id}
            :on-success on-success :on-error on-error}))


(defn bpm-reject-task
  "审批驳回.return-node-id 可选:从 return-list 选择的退回节点;sign-pic-url 可选:手写签名图 URL."
  ([task-id comment on-success on-error]
   (bpm-reject-task task-id comment nil nil on-success on-error))
  ([task-id comment return-node-id on-success on-error]
   (bpm-reject-task task-id comment return-node-id nil on-success on-error))
  ([task-id comment return-node-id sign-pic-url on-success on-error]
   (request {:method :post :uri (str "/business/bpm/task/" task-id "/reject")
             :params (cond-> {:comment comment}
                       return-node-id (assoc :return_node_id return-node-id)
                       sign-pic-url (assoc :sign_pic_url sign-pic-url))
             :on-success on-success :on-error on-error})))


;; ─── BPM Phase 1 审批闭环 ──────────────────────────────────────────

(defn bpm-create-sign
  [params on-success on-error]
  (request {:method :post :uri "/business/bpm/task/create-sign"
            :params params :on-success on-success :on-error on-error}))


(defn bpm-delete-sign
  [params on-success on-error]
  (request {:method :delete :uri "/business/bpm/task/delete-sign"
            :params params :on-success on-success :on-error on-error}))


(defn bpm-sign-list
  [task-id on-success on-error]
  (request {:method :get :uri "/business/bpm/task/sign-list"
            :params {:taskId task-id}
            :on-success on-success :on-error on-error}))


(defn bpm-return-list
  [task-id on-success on-error]
  (request {:method :get :uri "/business/bpm/task/return-list"
            :params {:taskId task-id}
            :on-success on-success :on-error on-error}))


(defn bpm-copy-task
  [params on-success on-error]
  (request {:method :post :uri "/business/bpm/task/copy"
            :params params :on-success on-success :on-error on-error}))


(defn bpm-copy-page
  [params on-success on-error]
  (request {:method :get :uri "/business/bpm/task/copy/page"
            :params params :on-success on-success :on-error on-error}))


(defn bpm-cancel-instance
  [params on-success on-error]
  (request {:method :delete :uri "/business/bpm/instance/cancel"
            :params params :on-success on-success :on-error on-error}))


(defn bpm-withdraw-task
  [task-id on-success on-error]
  (request {:method :put :uri "/business/bpm/task/withdraw"
            :params {:taskId task-id}
            :on-success on-success :on-error on-error}))


(defn bpm-withdraw-to-start
  [process-instance-id on-success on-error]
  (request {:method :put :uri "/business/bpm/task/withdraw-to-start"
            :params {:processInstanceId process-instance-id}
            :on-success on-success :on-error on-error}))


(defn bpm-task-history
  [pid on-success on-error]
  (request {:method :get :uri (str "/business/bpm/instance/history/" pid)
            :on-success on-success :on-error on-error}))


;; ─── OA 请假 ──────────────────────────────────────────────────────

(defn oa-list-leaves
  [params on-success on-error]
  (request {:method :get :uri "/business/oa/leave" :params params
            :on-success on-success :on-error on-error}))


(defn oa-start-leave
  [params on-success on-error]
  (request {:method :post :uri "/business/oa/leave" :params params
            :on-success on-success :on-error on-error}))


(defn oa-delete-leave
  [id on-success on-error]
  (request {:method :delete :uri (str "/business/oa/leave/" id)
            :on-success on-success :on-error on-error}))


;; ─── HRM 员工 ──────────────────────────────────────────────────────
(defn hrm-list-employees
  [params on-success on-error]
  (request {:method :get :uri "/business/hrm/employee" :params params
            :on-success on-success :on-error on-error}))


(defn hrm-create-employee
  [params on-success on-error]
  (request {:method :post :uri "/business/hrm/employee" :params params
            :on-success on-success :on-error on-error}))


(defn hrm-update-employee
  [id params on-success on-error]
  (request {:method :put :uri (str "/business/hrm/employee/" id) :params params
            :on-success on-success :on-error on-error}))


(defn hrm-delete-employee
  [id on-success on-error]
  (request {:method :delete :uri (str "/business/hrm/employee/" id)
            :on-success on-success :on-error on-error}))


;; ─── OA 日程 ──────────────────────────────────────────────────────
(defn oa-list-calendars
  [params on-success on-error]
  (request {:method :get :uri "/business/oa/calendar" :params params
            :on-success on-success :on-error on-error}))


(defn oa-create-calendar
  [params on-success on-error]
  (request {:method :post :uri "/business/oa/calendar" :params params
            :on-success on-success :on-error on-error}))


(defn oa-delete-calendar
  [id on-success on-error]
  (request {:method :delete :uri (str "/business/oa/calendar/" id)
            :on-success on-success :on-error on-error}))


;; ─── OA 会议 ──────────────────────────────────────────────────────
(defn oa-list-meetings
  [params on-success on-error]
  (request {:method :get :uri "/business/oa/meeting" :params params
            :on-success on-success :on-error on-error}))


(defn oa-create-meeting
  [params on-success on-error]
  (request {:method :post :uri "/business/oa/meeting" :params params
            :on-success on-success :on-error on-error}))


(defn oa-delete-meeting
  [id on-success on-error]
  (request {:method :delete :uri (str "/business/oa/meeting/" id)
            :on-success on-success :on-error on-error}))


;; ─── CRM 客户 ──────────────────────────────────────────────────────
(defn crm-list-customers
  [params on-success on-error]
  (request {:method :get :uri "/business/crm/customer" :params params
            :on-success on-success :on-error on-error}))


(defn crm-create-customer
  [params on-success on-error]
  (request {:method :post :uri "/business/crm/customer" :params params
            :on-success on-success :on-error on-error}))


(defn crm-update-customer
  [id params on-success on-error]
  (request {:method :put :uri (str "/business/crm/customer/" id) :params params
            :on-success on-success :on-error on-error}))


(defn crm-delete-customer
  [id on-success on-error]
  (request {:method :delete :uri (str "/business/crm/customer/" id)
            :on-success on-success :on-error on-error}))


;; ─── BPM 模型详情/更新 ─────────────────────────────────────────────
(defn bpm-get-model
  [id on-success on-error]
  (request {:method :get :uri (str "/business/bpm/model/" id)
            :on-success on-success :on-error on-error}))


(defn bpm-update-model
  [id params on-success on-error]
  (request {:method :put :uri (str "/business/bpm/model/" id) :params params
            :on-success on-success :on-error on-error}))


(defn bpm-instance-diagram
  [pid on-success on-error]
  (request {:method :get :uri (str "/business/bpm/instance/diagram/" pid)
            :on-success on-success :on-error on-error}))


;; ─── BPM Phase 3 治理能力:定义版本 / 模型启停·清理·复制 / 打印 ────────
(defn bpm-definition-page
  [params on-success on-error]
  (request {:method :get :uri "/business/bpm/definition/page" :params params
            :on-success on-success :on-error on-error}))


(defn bpm-definition-xml
  [definition-id on-success on-error]
  (request {:method :get :uri "/business/bpm/definition/xml"
            :params {:definitionId definition-id}
            :on-success on-success :on-error on-error}))


(defn bpm-definition-restore
  [definition-id on-success on-error]
  (request {:method :put :uri "/business/bpm/definition/restore"
            :params {:definitionId definition-id}
            :on-success on-success :on-error on-error}))


(defn bpm-model-state
  [id state on-success on-error]
  (request {:method :put :uri "/business/bpm/model/state"
            :params {:id id :state state}
            :on-success on-success :on-error on-error}))


(defn bpm-model-clean
  [id on-success on-error]
  (request {:method :delete :uri "/business/bpm/model/clean"
            :params {:id id}
            :on-success on-success :on-error on-error}))


(defn bpm-model-copy
  [id on-success on-error]
  (request {:method :post :uri "/business/bpm/model/copy"
            :params {:id id}
            :on-success on-success :on-error on-error}))


(defn bpm-print-data
  [instance-id on-success on-error]
  (request {:method :get :uri "/business/bpm/instance/print-data"
            :params {:id instance-id}
            :on-success on-success :on-error on-error}))


(defn bpm-model-tree
  [id on-success on-error]
  (request {:method :get :uri (str "/business/bpm/model/" id "/tree")
            :on-success on-success :on-error on-error}))


(defn bpm-save-model-tree
  [id tree on-success on-error]
  (request {:method :post :uri (str "/business/bpm/model/" id "/tree") :params tree
            :on-success on-success :on-error on-error}))


;; ─── OA 报销 ──────────────────────────────────────────────────────
(defn oa-list-reimburses
  [params on-success on-error]
  (request {:method :get :uri "/business/oa/reimburse" :params params
            :on-success on-success :on-error on-error}))


(defn oa-start-reimburse
  [params on-success on-error]
  (request {:method :post :uri "/business/oa/reimburse" :params params
            :on-success on-success :on-error on-error}))


(defn oa-delete-reimburse
  [id on-success on-error]
  (request {:method :delete :uri (str "/business/oa/reimburse/" id)
            :on-success on-success :on-error on-error}))


(defn business-report-stats
  [on-success on-error]
  (request {:method :get :uri "/business/report/stats"
            :on-success on-success :on-error on-error}))


;; ─── BPM 管理套件(通用 CRUD)─────────────────────────────────────
(defn bpmmgmt-list
  [module params on-success on-error]
  (request {:method :get :uri (str "/business/bpm/" module) :params params
            :on-success on-success :on-error on-error}))


(defn bpmmgmt-create
  [module params on-success on-error]
  (request {:method :post :uri (str "/business/bpm/" module) :params params
            :on-success on-success :on-error on-error}))


(defn bpmmgmt-update
  [module id params on-success on-error]
  (request {:method :put :uri (str "/business/bpm/" module "/" id) :params params
            :on-success on-success :on-error on-error}))


(defn bpmmgmt-delete
  [module id on-success on-error]
  (request {:method :delete :uri (str "/business/bpm/" module "/" id)
            :on-success on-success :on-error on-error}))


(defn bpmmgmt-get
  [module id on-success on-error]
  (request {:method :get :uri (str "/business/bpm/" module "/" id)
            :on-success on-success :on-error on-error}))


;; ─── BPM 任务管理 / 实例运维 ──────────────────────────────────────
(defn bpm-all-tasks
  [on-success on-error]
  (request {:method :get :uri "/business/bpm/task/all"
            :on-success on-success :on-error on-error}))


(defn bpm-instance-op
  [pid op on-success on-error]
  (request {:method :post :uri (str "/business/bpm/instance/" pid "/" op) :params {:reason "运维"}
            :on-success on-success :on-error on-error}))

;; ─── AI 工作台与 MCP 管理 ─────────────────────────────────────────
(defn ai-list-sessions
  [on-success on-error]
  (request {:method :get :uri "/ai/workbench/sessions" :on-success on-success :on-error on-error}))


(defn ai-create-session
  [params on-success on-error]
  (request {:method :post :uri "/ai/workbench/sessions" :params params :on-success on-success :on-error on-error}))


(defn ai-delete-session
  [session-id on-success on-error]
  (request {:method :delete :uri (str "/ai/workbench/sessions/" session-id) :on-success on-success :on-error on-error}))


(defn ai-list-messages
  [session-id on-success on-error]
  (request {:method :get :uri (str "/ai/workbench/sessions/" session-id "/messages") :on-success on-success :on-error on-error}))


(defn ai-send-chat
  [params on-success on-error]
  (request {:method :post :uri "/ai/workbench/chat" :params params :on-success on-success :on-error on-error}))


(defn ai-confirm-action
  [message-id on-success on-error]
  (request {:method :post :uri (str "/ai/workbench/actions/" message-id "/confirm") :params {} :on-success on-success :on-error on-error}))


(defn ai-reject-action
  [message-id on-success on-error]
  (request {:method :post :uri (str "/ai/workbench/actions/" message-id "/reject") :params {} :on-success on-success :on-error on-error}))


(defn ai-active-provider
  [on-success on-error]
  (request {:method :get :uri "/ai/workbench/active-provider" :on-success on-success :on-error on-error}))


(defn ai-workbench-tools
  [on-success on-error]
  (request {:method :get :uri "/ai/workbench/tools" :on-success on-success :on-error on-error}))


(defn ai-mcp-guide
  [on-success on-error]
  (request {:method :get :uri "/ai/guide" :on-success on-success :on-error on-error}))


(defn ai-list-tools
  [on-success on-error]
  (request {:method :get :uri "/ai/tools" :on-success on-success :on-error on-error}))


(defn ai-debug-invoke
  [params on-success on-error]
  (request {:method :post :uri "/ai/tools/invoke" :params params :on-success on-success :on-error on-error}))


(defn ai-list-logs
  [params on-success on-error]
  (request {:method :get :uri "/ai/logs" :params params :on-success on-success :on-error on-error}))


(defn ai-list-providers
  [on-success on-error]
  (request {:method :get :uri "/ai/providers" :on-success on-success :on-error on-error}))


(defn ai-create-provider
  [params on-success on-error]
  (request {:method :post :uri "/ai/providers" :params params :on-success on-success :on-error on-error}))


(defn ai-update-provider
  [provider-id params on-success on-error]
  (request {:method :put :uri (str "/ai/providers/" provider-id) :params params :on-success on-success :on-error on-error}))


(defn ai-delete-provider
  [provider-id on-success on-error]
  (request {:method :delete :uri (str "/ai/providers/" provider-id) :on-success on-success :on-error on-error}))


(defn ai-test-provider
  [provider-id on-success on-error]
  (request {:method :post :uri (str "/ai/providers/" provider-id "/test") :params {} :on-success on-success :on-error on-error}))
