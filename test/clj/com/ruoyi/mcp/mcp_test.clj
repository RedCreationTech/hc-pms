(ns com.ruoyi.mcp.mcp-test
  "HC-PMS MCP Streamable HTTP 服务端与个人访问令牌 (PAT) 安全隔离及端到端功能测试."
  (:require
    [cheshire.core :as json]
    [clojure.test :refer [deftest is testing use-fixtures]]
    [com.ruoyi.domain.pms.governance :as pms-gov]
    [com.ruoyi.domain.pms.service :as pms]
    [com.ruoyi.domain.system.api-token :as api-token]
    [com.ruoyi.infra.online :as online]
    [com.ruoyi.infra.security :as security]
    [com.ruoyi.web.routes.api :as api]
    [com.ruoyi.web.routes.auth :as auth-routes]
    [com.ruoyi.web.routes.mcp :as mcp-routes]
    [com.ruoyi.web.routes.system :as system-routes]
    [conman.core :as conman]
    [migratus.core :as migratus]
    [next.jdbc :as jdbc]
    [reitit.ring :as ring]
    [ring.mock.request :as mock])
  (:import
    (java.nio.file
      Files)))


(def ^:dynamic *db* nil)
(def ^:dynamic *q* nil)
(def ^:dynamic *pms-svc* nil)
(def ^:dynamic *handler* nil)

(def test-password "McpPass-2026!")


(defn- make-query-fn
  [db]
  (let [queries (:fns (conman/bind-connection-map
                        db {}
                        "queries.sql" "sql/system.sql" "sql/log.sql" "sql/job.sql"
                        "sql/pms.sql" "sql/pms_planning.sql" "sql/pms_planning_resources.sql"
                        "sql/pms_planning_baselines.sql" "sql/pms_governance.sql"
                        "sql/pms_finance.sql" "sql/pms_closure.sql" "sql/pms_integration.sql"
                        "sql/pms_delivery.sql" "sql/pms_config.sql" "sql/pms_approval.sql"))]
    (fn
      ([k params] ((get-in queries [k :fn]) params))
      ([conn k params] ((get-in queries [k :fn]) conn params)))))


(defn- seed-users!
  "9301 普通无 PMS 权限用户; 9302 PMS 项目查看员 (无财务/写/机密权限); 9303 可停用测试用户."
  [db]
  (let [h (security/hash-password test-password)]
    (jdbc/execute! db ["UPDATE sys_user SET password = ? WHERE user_id = 1" h])
    (doseq [[rid rkey rname] [[9300 "mcp_plain" "MCP普通用户"]
                              [9301 "mcp_pms_viewer" "MCP项目查看员"]]]
      (jdbc/execute! db ["INSERT INTO sys_role(role_id,role_name,role_key,role_sort,data_scope,status,del_flag) VALUES (?,?,?,5,'1','0','0')"
                         rid rname rkey]))
    ;; 仅给 9301 角色授予 pms:project:list 与 pms:project:query (不含 finance:query / project:edit / doc:confidential)
    (jdbc/execute! db ["INSERT INTO sys_role_menu(role_id,menu_id) SELECT 9301,menu_id FROM sys_menu WHERE perms IN ('pms:project:list','pms:project:query')"])
    (doseq [[uid rid uname nick] [[9301 9300 "mcp_plain" "普通用户"]
                                  [9302 9301 "mcp_viewer" "项目查看员"]
                                  [9303 9301 "mcp_temp" "临时账号"]]]
      (jdbc/execute! db ["INSERT INTO sys_user(user_id,dept_id,user_name,nick_name,password,status,del_flag) VALUES (?,4,?,?,?,'0','0')"
                         uid uname nick h])
      (jdbc/execute! db ["INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)" uid rid]))))


(defn- fixture
  [f]
  (let [db-file (Files/createTempFile "hc-mcp-" ".db" (make-array java.nio.file.attribute.FileAttribute 0))
        file-dir (Files/createTempDirectory "hc-mcp-files-" (make-array java.nio.file.attribute.FileAttribute 0))
        db (jdbc/get-datasource {:jdbcUrl (str "jdbc:sqlite:" db-file)})]
    (try
      (migratus/migrate {:store :database :db {:datasource db} :migration-dir "migrations-sqlite"})
      (seed-users! db)
      (let [q (make-query-fn db)
            pms-svc {:query-fn q :db db :file-dir (str file-dir) :file-max-mb 10}
            sys-svc {:query-fn q :db db}
            opts {:query-fn q :datasource db :user-service sys-svc :role-service sys-svc
                  :menu-service sys-svc :dept-service sys-svc :post-service sys-svc
                  :dict-service sys-svc :config-service sys-svc :log-service sys-svc
                  :online-service {:list-online (fn [_] {:rows [] :total 0}) :force-logout (fn [_] nil)}
                  :api-token-service sys-svc
                  :pms-service pms-svc
                  :bpm-service nil}
            handler (ring/ring-handler
                      (ring/router [["/api" api/route-data
                                     (auth-routes/auth-routes opts)
                                     (system-routes/system-routes opts)
                                     (mcp-routes/mcp-routes opts)]]
                                   {:reitit.router/sequential true :conflicts nil}))]
        (with-redefs [online/cleanup-executor (delay nil)]
          (online/set-query-fn! q)
          (binding [*db* db *q* q *pms-svc* pms-svc *handler* handler]
            (f))))
      (finally
        (online/set-query-fn! nil)
        (Files/deleteIfExists db-file)))))


(use-fixtures :once fixture)


(defn- http-req
  [method path token payload]
  (let [req (cond-> (-> (mock/request method path)
                        (mock/content-type "application/json")
                        (mock/header "accept" "application/json"))
              token (mock/header "authorization" (str "Bearer " token))
              (some? payload) (mock/body (json/generate-string payload)))
        resp (*handler* req)
        raw (:body resp)
        text (cond (nil? raw) ""
                   (map? raw) (json/generate-string raw)
                   (string? raw) raw
                   (bytes? raw) (String. ^bytes raw "UTF-8")
                   :else (slurp raw))]
    {:status (:status resp)
     :headers (:headers resp)
     :body (when (seq text) (try (json/parse-string text true) (catch Exception _ {:raw text})))}))


(defn- login!
  [username]
  (get-in (http-req :post "/api/auth/login" nil {:username username :password test-password})
          [:body :data :token]))


(defn- mcp-call
  [token method params]
  (http-req :post "/api/mcp" token {:jsonrpc "2.0" :id 1 :method method :params (or params {})}))


(deftest pat-lifecycle-and-unauthenticated-rejection
  (testing "未认证/伪造/已吊销令牌一律 401，且不能跨用户吊销他人令牌"
    (is (= 401 (:status (mcp-call nil "tools/list" {}))))
    (is (= 401 (:status (mcp-call "hcpms_pat_invalid_token_123456" "tools/list" {}))))

    (let [admin-jwt (login! "admin")
          viewer-jwt (login! "mcp_viewer")
          created (http-req :post "/api/system/profile/tokens" admin-jwt
                            {:name "Antigravity 测试" :scope_mode "read_only" :expires_days 30})
          tok-data (get-in created [:body :data])
          raw-pat (:token tok-data)
          tok-id (:token_id tok-data)]
      (is (= 200 (:status created)))
      (is (api-token/pat-token? raw-pat))
      (is (= "read_only" (:scope_mode tok-data)))

      ;; 列表不回显明文与哈希
      (let [listed (http-req :get "/api/system/profile/tokens" admin-jwt nil)
            row (first (filter #(= tok-id (:token_id %)) (get-in listed [:body :data :rows])))]
        (is (= 200 (:status listed)))
        (is (some? row))
        (is (nil? (:token row)))
        (is (nil? (:token_hash row)))
        (is (= "active" (:status row))))

      ;; MCP initialize + ping 正常
      (let [init-resp (mcp-call raw-pat "initialize" {:protocolVersion "2025-03-26"})]
        (is (= 200 (:status init-resp)))
        (is (= "hc-pms" (get-in init-resp [:body :result :serverInfo :name]))))
      (is (= 202 (:status (mcp-call raw-pat "notifications/initialized" {}))))
      (is (= 200 (:status (mcp-call raw-pat "ping" {}))))

      ;; 跨用户吊销必须被拒 (404)
      (let [cross-del (http-req :delete (str "/api/system/profile/tokens/" tok-id) viewer-jwt nil)]
        (is (= 404 (get-in cross-del [:body :code]))))

      ;; 本人吊销后立即失效
      (let [self-del (http-req :delete (str "/api/system/profile/tokens/" tok-id) admin-jwt nil)]
        (is (= 200 (get-in self-del [:body :code])))
        (is (= 401 (:status (mcp-call raw-pat "tools/list" {}))))))))


(deftest dynamic-tool-visibility-and-fail-closed-isolation
  (testing "按用户实时 RBAC 权限 + 令牌范围动态裁剪工具，并强制项目隔离、机密文档隔离与审计留痕"
    (let [admin-actor (pms/actor *pms-svc* {:user-id 1 :user-name "admin"})
          proj-a (pms/create-project! *pms-svc* admin-actor
                                      {:project_no "MCP-A" :name "可见项目 A" :project_type "equipment"
                                       :manager_id 1 :dept_id 4 :start_date "2026-10-01" :end_date "2027-01-31"})
          proj-b (pms/create-project! *pms-svc* admin-actor
                                      {:project_no "MCP-B" :name "隔离项目 B" :project_type "line"
                                       :manager_id 1 :dept_id 4 :start_date "2026-10-01" :end_date "2027-01-31"})
          pa-id (:project_id proj-a)
          pb-id (:project_id proj-b)
          ;; 仅把 9302 (mcp_viewer) 加入项目 A，未加入项目 B
          _ (pms/set-member! *pms-svc* admin-actor pa-id {:user_id 9302 :role "viewer"})
          ;; 在项目 A 登记 1 份普通文档 + 1 份机密文档
          pa-v1 (:version (pms/project *pms-svc* admin-actor pa-id))
          pub-doc (:result (pms-gov/command! *pms-svc* admin-actor pa-id :documents :create nil
                                             {:version pa-v1 :code "DOC-PUB" :title "公开规格"
                                              :filename "pub.txt" :content "公开内容"}))
          pa-v2 (:version (pms/project *pms-svc* admin-actor pa-id))
          sec-doc (:result (pms-gov/command! *pms-svc* admin-actor pa-id :documents :create nil
                                             {:version pa-v2 :code "DOC-SEC" :title "机密工艺"
                                              :filename "sec.txt" :content "核心机密参数"
                                              :classification "confidential"}))
          ;; 分别为 3 类用户创建令牌
          plain-pat (:token (api-token/create-token! *q* 9301 {:name "plain" :scope_mode "read_write"}))
          viewer-pat (:token (api-token/create-token! *q* 9302 {:name "viewer" :scope_mode "read_write"}))
          admin-ro-pat (:token (api-token/create-token! *q* 1 {:name "admin-ro" :scope_mode "read_only"}))
          admin-rw-pat (:token (api-token/create-token! *q* 1 {:name "admin-rw" :scope_mode "read_write"}))
          tool-names (fn [pat]
                       (set (map :name (get-in (mcp-call pat "tools/list" {}) [:body :result :tools]))))]

      ;; 1. tools/list 按权限 + 令牌范围精准裁剪
      (let [plain-tools (tool-names plain-pat)
            viewer-tools (tool-names viewer-pat)
            admin-ro-tools (tool-names admin-ro-pat)
            admin-rw-tools (tool-names admin-rw-pat)]
        (is (= #{"whoami" "bpm_my_todo"} plain-tools))
        (is (contains? viewer-tools "pms_list_projects"))
        (is (contains? viewer-tools "pms_get_project"))
        (is (not (contains? viewer-tools "pms_get_finance")))
        (is (not (contains? viewer-tools "pms_create_risk")))
        (is (contains? admin-ro-tools "pms_get_finance"))
        (is (not (contains? admin-ro-tools "pms_create_risk")))
        (is (contains? admin-rw-tools "pms_create_risk"))
        (is (contains? admin-rw-tools "pms_log_timesheet")))

      ;; 2. fail-closed：绕过列表直接猜名调用无权工具或写入工具，必须拦截
      (let [r1 (mcp-call viewer-pat "tools/call" {:name "pms_get_finance" :arguments {:project_id pa-id}})
            r2 (mcp-call admin-ro-pat "tools/call" {:name "pms_create_risk"
                                                    :arguments {:project_id pa-id :title "只读令牌尝试写入"
                                                                :probability 3 :impact 3}})]
        (is (true? (get-in r1 [:body :result :isError])))
        (is (true? (get-in r2 [:body :result :isError]))))

      ;; 3. 跨项目数据隔离：viewer 列表只见项目 A，直查项目 B 报错
      (let [list-res (mcp-call viewer-pat "tools/call" {:name "pms_list_projects" :arguments {}})
            rows (get-in list-res [:body :result :structuredContent :rows])
            pb-res (mcp-call viewer-pat "tools/call" {:name "pms_get_project" :arguments {:project_id pb-id}})]
        (is (false? (get-in list-res [:body :result :isError])))
        (is (= [pa-id] (mapv :project_id rows)))
        (is (true? (get-in pb-res [:body :result :isError]))))

      ;; 4. 机密文档隔离：viewer 可读公开文档，读机密文档被拒；admin 可读机密文档
      (let [pub-res (mcp-call viewer-pat "tools/call"
                              {:name "pms_get_document_content"
                               :arguments {:project_id pa-id :document_id (:id pub-doc)}})
            sec-viewer (mcp-call viewer-pat "tools/call"
                                 {:name "pms_get_document_content"
                                  :arguments {:project_id pa-id :document_id (:id sec-doc)}})
            sec-admin (mcp-call admin-ro-pat "tools/call"
                                {:name "pms_get_document_content"
                                 :arguments {:project_id pa-id :document_id (:id sec-doc)}})]
        (is (false? (get-in pub-res [:body :result :isError])))
        (is (= "公开内容" (get-in pub-res [:body :result :structuredContent :content])))
        (is (true? (get-in sec-viewer [:body :result :isError])))
        (is (false? (get-in sec-admin [:body :result :isError])))
        (is (= "核心机密参数" (get-in sec-admin [:body :result :structuredContent :content]))))

      ;; 5. read_write 令牌受控写入 + 操作日志审计留痕
      (let [w-res (mcp-call admin-rw-pat "tools/call"
                            {:name "pms_create_risk"
                             :arguments {:project_id pa-id :title "MCP 登记供应链风险"
                                         :probability 4 :impact 4 :mitigation "增加备选供应商"
                                         :due_date "2026-12-30"}})
            logs (jdbc/execute! *db* ["SELECT title, method, oper_name, status FROM sys_oper_log WHERE method = 'mcp/pms_create_risk'"])]
        (is (false? (get-in w-res [:body :result :isError])))
        (is (seq logs))
        (is (= "MCP工具调用" (:sys_oper_log/title (first logs))))
        (is (= "admin" (:sys_oper_log/oper_name (first logs)))))

      ;; 6. 用户停用后，其既有未过期 PAT 立即失效 (401)
      (let [temp-pat (:token (api-token/create-token! *q* 9303 {:name "temp" :scope_mode "read_only"}))]
        (is (= 200 (:status (mcp-call temp-pat "tools/list" {}))))
        (jdbc/execute! *db* ["UPDATE sys_user SET status = '1' WHERE user_id = 9303"])
        (is (= 401 (:status (mcp-call temp-pat "tools/list" {})))))

      ;; 7. 兼容已登录用户的 JWT Bearer 令牌
      (let [admin-jwt (login! "admin")
            who (mcp-call admin-jwt "tools/call" {:name "whoami" :arguments {}})]
        (is (= 200 (:status who)))
        (is (= "admin" (get-in who [:body :result :structuredContent :user_name])))
        (is (= "jwt" (get-in who [:body :result :structuredContent :auth_type])))))))
