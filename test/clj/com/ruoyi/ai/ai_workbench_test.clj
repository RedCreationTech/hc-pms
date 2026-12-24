(ns com.ruoyi.ai.ai-workbench-test
  "HC-PMS AI 工作台与 MCP 管理闭环集成测试."
  (:require
    [cheshire.core :as json]
    [clojure.string :as str]
    [clojure.test :refer [deftest is testing use-fixtures]]
    [com.ruoyi.domain.pms.governance :as pms-gov]
    [com.ruoyi.domain.pms.service :as pms]
    [com.ruoyi.infra.online :as online]
    [com.ruoyi.infra.security :as security]
    [com.ruoyi.web.routes.ai :as ai-routes]
    [com.ruoyi.web.routes.api :as api]
    [com.ruoyi.web.routes.auth :as auth-routes]
    [com.ruoyi.web.routes.mcp :as mcp-routes]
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

(def test-password "AiPass-2026!")


(defn- make-query-fn
  [db]
  (let [queries (:fns (conman/bind-connection-map
                        db {}
                        "queries.sql" "sql/system.sql" "sql/log.sql" "sql/job.sql"
                        "sql/pms.sql" "sql/pms_planning.sql" "sql/pms_planning_resources.sql"
                        "sql/pms_planning_baselines.sql" "sql/pms_governance.sql"
                        "sql/pms_finance.sql" "sql/pms_closure.sql" "sql/pms_integration.sql"
                        "sql/pms_delivery.sql" "sql/pms_config.sql" "sql/pms_approval.sql"
                        "sql/ai.sql"))]
    (fn
      ([k params] ((get-in queries [k :fn]) params))
      ([conn k params] ((get-in queries [k :fn]) conn params)))))


(defn- seed-users!
  [db]
  (let [h (security/hash-password test-password)]
    (jdbc/execute! db ["UPDATE sys_user SET password = ? WHERE user_id = 1" h])
    (jdbc/execute! db ["INSERT INTO sys_role(role_id,role_name,role_key,role_sort,data_scope,status,del_flag) VALUES (9400,'AI受限角色','ai_limited',5,'1','0','0')"])
    (jdbc/execute! db ["INSERT INTO sys_user(user_id,dept_id,user_name,nick_name,password,status,del_flag) VALUES (9401,4,'ai_limited','受限用户',?,'0','0')" h])
    (jdbc/execute! db ["INSERT INTO sys_user_role(user_id,role_id) VALUES (9401,9400)"])))


(defn- fixture
  [f]
  (let [db-file (Files/createTempFile "hc-ai-" ".db" (make-array java.nio.file.attribute.FileAttribute 0))
        file-dir (Files/createTempDirectory "hc-ai-files-" (make-array java.nio.file.attribute.FileAttribute 0))
        db (jdbc/get-datasource {:jdbcUrl (str "jdbc:sqlite:" db-file)})]
    (try
      (migratus/migrate {:store :database :db {:datasource db} :migration-dir "migrations-sqlite"})
      (seed-users! db)
      (let [q (make-query-fn db)
            pms-svc {:query-fn q :db db :file-dir (str file-dir) :file-max-mb 10}
            ai-svc {:query-fn q :db db :pms-service pms-svc :bpm-service nil :llm-defaults {}}
            sys-svc {:query-fn q :db db}
            opts {:query-fn q :datasource db :user-service sys-svc :role-service sys-svc
                  :menu-service sys-svc :config-service sys-svc :pms-service pms-svc
                  :bpm-service nil :ai-service ai-svc}
            handler (ring/ring-handler
                      (ring/router [["/api" api/route-data
                                     (auth-routes/auth-routes opts)
                                     (mcp-routes/mcp-routes opts)
                                     (ai-routes/ai-routes opts)]]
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
     :body (when (seq text) (try (json/parse-string text true) (catch Exception _ {:raw text})))}))


(defn- login!
  [uname]
  (get-in (http-req :post "/api/auth/login" nil {:username uname :password test-password}) [:body :data :token]))


(defn- seed-project!
  []
  (let [pa (pms/actor *pms-svc* {:user-id 1 :user-name "admin"})]
    (pms/create-project! *pms-svc* pa
                         {:project_no "DEMO-SEED-04"
                          :name "双行星制浆整线项目"
                          :project_type "line"
                          :customer "测试电池厂"
                          :manager_id 1
                          :dept_id 4
                          :start_date "2026-10-01"
                          :end_date "2027-03-31"})))


(deftest ai-rbac-and-provider-security-test
  (let [admin (login! "admin")
        limited (login! "ai_limited")]
    (testing "未登录 401，无权限用户访问 AI 工作台与管理接口 403"
      (is (= 401 (:status (http-req :get "/api/ai/providers" nil nil))))
      (is (= 403 (:status (http-req :get "/api/ai/workbench/sessions" limited nil))))
      (is (= 403 (:status (http-req :get "/api/ai/providers" limited nil))))
      (is (= 403 (:status (http-req :get "/api/ai/logs" limited nil)))))

    (testing "默认内置引擎已预置且不可删除，测试连通成功"
      (let [rows (get-in (http-req :get "/api/ai/providers" admin nil) [:body :data])]
        (is (= 1 (count rows)))
        (is (= "builtin" (:provider_type (first rows))))
        (is (= 400 (get-in (http-req :delete "/api/ai/providers/1" admin nil) [:body :code])))
        (is (true? (get-in (http-req :post "/api/ai/providers/1/test" admin {}) [:body :data :ok?])))))

    (testing "新增外部模型返回掩码密钥，留空更新保留原密钥，可正常删除"
      (let [created (get-in (http-req :post "/api/ai/providers" admin
                                      {:provider_name "DeepSeek 测试"
                                       :provider_type "openai"
                                       :base_url "https://api.deepseek.com/v1"
                                       :api_key "sk-1234567890abcdef"
                                       :model "deepseek-chat"
                                       :is_active "0"})
                            [:body :data])
            pid (:provider_id created)]
        (is (nil? (:api_key created)))
        (is (= "sk-1****cdef" (:api_key_masked created)))
        (let [updated (get-in (http-req :put (str "/api/ai/providers/" pid) admin
                                        {:provider_name "DeepSeek 已更新" :api_key ""})
                              [:body :data])]
          (is (= "sk-1****cdef" (:api_key_masked updated)))
          (is (= "DeepSeek 已更新" (:provider_name updated))))
        (is (= 200 (get-in (http-req :delete (str "/api/ai/providers/" pid) admin nil) [:body :code])))))))


(deftest ai-workbench-full-closed-loop-test
  (let [admin (login! "admin")
        limited (login! "ai_limited")
        proj (seed-project!)
        pid (:project_id proj)
        pa (pms/actor *pms-svc* {:user-id 1 :user-name "admin"})]
    (testing "MCP 指南与能力目录正常返回"
      (let [guide (get-in (http-req :get "/api/ai/guide" admin nil) [:body :data])
            tools-res (get-in (http-req :get "/api/ai/tools" admin nil) [:body :data])]
        (is (str/ends-with? (:endpoint guide) "/api/mcp"))
        (is (= 22 (count (:tools tools-res))))))

    (testing "自然语言查询项目驾驶舱与列表返回 Markdown 表格与工具轨迹"
      (let [turn (get-in (http-req :post "/api/ai/workbench/chat" admin
                                   {:message "查看项目驾驶舱概览" :confirm_write true})
                         [:body :data])
            sid (get-in turn [:session :session_id])
            am (:assistant_message turn)]
        (is (str/includes? (:content am) "项目驾驶舱汇总指标"))
        (is (= "pms_dashboard" (get-in am [:tool_calls 0 :tool])))
        (is (true? (get-in am [:tool_calls 0 :ok?])))
        ;; 跨用户隔离
        (is (= 403 (get-in (http-req :get (str "/api/ai/workbench/sessions/" sid "/messages") limited nil) [:body :code])))
        (is (= 403 (get-in (http-req :delete (str "/api/ai/workbench/sessions/" sid) limited nil) [:body :code])))))

    (testing "自然语言登记风险: 默认拦截 -> 取消留痕 -> 再次发起并确认真实落库 -> 防重复确认"
      (let [t1 (get-in (http-req :post "/api/ai/workbench/chat" admin
                                 {:message "为 DEMO-SEED-04 登记风险：进口伺服阀交期延期，概率4，影响5，措施启动备选供应商"
                                  :confirm_write true})
                       [:body :data])
            m1 (get-in t1 [:assistant_message :message_id])
            pending (get-in t1 [:assistant_message :pending_action])]
        (is (= "pms_create_risk" (:tool pending)))
        (is (= "pending" (:status pending)))
        (is (= 0 (count (:risks (pms-gov/workspace *pms-svc* pa pid)))) "确认前不得落库")

        (let [rej (get-in (http-req :post (str "/api/ai/workbench/actions/" m1 "/reject") admin {}) [:body :data])]
          (is (= "rejected" (get-in rej [:pending_action :status])))
          (is (= 0 (count (:risks (pms-gov/workspace *pms-svc* pa pid))))))

        (let [t2 (get-in (http-req :post "/api/ai/workbench/chat" admin
                                 {:session_id (get-in t1 [:session :session_id])
                                  :message "为 DEMO-SEED-04 登记风险：进口伺服阀交期延期，概率4，影响5，措施启动备选供应商"
                                  :confirm_write true})
                         [:body :data])
              m2 (get-in t2 [:assistant_message :message_id])
              conf (get-in (http-req :post (str "/api/ai/workbench/actions/" m2 "/confirm") admin {}) [:body :data])]
          (is (= "confirmed" (get-in conf [:pending_action :status])))
          (is (= 1 (count (:risks (pms-gov/workspace *pms-svc* pa pid)))) "确认后必须真实入库")
          (is (= 409 (get-in (http-req :post (str "/api/ai/workbench/actions/" m2 "/confirm") admin {}) [:body :code]))))))

    (testing "外部 /api/mcp 与工作台/在线调试统一写入 biz_ai_tool_log 审计日志"
      (http-req :post "/api/ai/tools/invoke" admin {:tool_name "pms_dashboard" :arguments {}})
      (http-req :post "/api/mcp" admin {:jsonrpc "2.0" :id 1 :method "tools/call"
                                        :params {:name "whoami" :arguments {}}})
      (let [all-logs (get-in (http-req :get "/api/ai/logs?page=1&size=50" admin nil) [:body :data :rows])
            sources (set (map :source all-logs))]
        (is (contains? sources "workbench"))
        (is (contains? sources "debug"))
        (is (contains? sources "mcp"))))))


(defn- extract-fenced-blocks
  [text lang]
  (let [re (re-pattern (str "(?s)```" lang "\\n(.*?)\\n```"))]
    (mapv second (re-seq re (str text)))))


(deftest ai-executive-charts-and-rbac-test
  (let [admin (login! "admin")
        limited (login! "ai_limited")
        pa (pms/actor *pms-svc* {:user-id 1 :user-name "admin"})
        _ (when-not (some #(= "DEMO-SEED-04" (:project_no %))
                          (:rows (pms/projects *pms-svc* pa {:page 1 :size 20})))
            (seed-project!))]
    (testing "管理层经营全景简报返回合法图表协议与追问建议"
      (let [turn (get-in (http-req :post "/api/ai/workbench/chat" admin
                                   {:message "生成管理层经营全景简报" :confirm_write true})
                         [:body :data])
            am (:assistant_message turn)
            charts (mapv #(json/parse-string % true) (extract-fenced-blocks (:content am) "chart"))
            sugs (mapv #(json/parse-string % true) (extract-fenced-blocks (:content am) "suggestions"))]
        (is (= "pms_executive_brief" (get-in am [:tool_calls 0 :tool])))
        (is (some #(= "kpi" (:type %)) charts))
        (is (some #(= "donut" (:type %)) charts))
        (is (some #(= "hbar" (:type %)) charts))
        (is (seq (first sugs)))))

    (testing "驾驶舱/组合/目标/治理/交付/计划/接口/财务均输出结构化图表或表格而非裸JSON"
      (doseq [prompt ["查看项目驾驶舱概览"
                      "查看项目组合看板"
                      "查看季度经营目标达成"
                      "查看外部接口清单"
                      "查看 DEMO-SEED-04 的治理风险与问题"
                      "查看 DEMO-SEED-04 交付齐套"
                      "查看 DEMO-SEED-04 排程计划"
                      "查看 DEMO-SEED-04 财务四算"]]
        (let [am (get-in (http-req :post "/api/ai/workbench/chat" admin
                                   {:message prompt :confirm_write true})
                           [:body :data :assistant_message])
              txt (str (:content am))]
          (is (not (str/includes? txt "```json")) (str "不应输出裸 JSON: " prompt))
          (is (or (str/includes? txt "```chart") (str/includes? txt "| --- |"))
              (str "应返回图表或表格: " prompt)))))

    (testing "受限用户调用管理层简报与财务工具遵循严格 RBAC 隔离"
      (is (= 403 (:status (http-req :post "/api/ai/workbench/chat" limited
                                    {:message "生成管理层经营全景简报"})))))))
