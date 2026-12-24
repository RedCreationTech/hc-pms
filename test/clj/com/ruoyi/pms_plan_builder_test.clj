(ns com.ruoyi.pms-plan-builder-test
  "批量计划树构建, 标杆项目复制, AI 草案生成器, 5 级标准模板蓝图与 MCP 工具 pms_batch_create_plan 集成测试."
  (:require
    [clojure.test :refer [deftest is testing use-fixtures]]
    [com.ruoyi.domain.pms.config :as config]
    [com.ruoyi.domain.pms.governance :as gov]
    [com.ruoyi.domain.pms.planning :as planning]
    [com.ruoyi.domain.pms.queries :as queries]
    [com.ruoyi.domain.pms.service :as pms]
    [com.ruoyi.mcp.tools :as tools]
    [conman.core :as conman]
    [migratus.core :as migratus]
    [next.jdbc :as jdbc])
  (:import
    (java.nio.file
      Files)
    (java.util
      UUID)))


(def ^:dynamic *svc* nil)


(defn- query-fn
  [db]
  (let [qs (:fns (apply conman/bind-connection-map db {} queries/filenames))]
    (fn
      ([n p] ((get-in qs [n :fn]) p))
      ([tx n p] ((get-in qs [n :fn]) tx p)))))


(defn- seed!
  [db]
  (jdbc/execute! db ["INSERT INTO sys_role(role_id,role_name,role_key,role_sort,status,del_flag) VALUES (9600,'Builder Test','pms-builder-test',50,'0','0')"])
  (jdbc/execute! db ["INSERT INTO sys_role_menu(role_id,menu_id) SELECT 9600,menu_id FROM sys_menu WHERE perms LIKE 'pms:%'"])
  (jdbc/execute! db ["INSERT INTO sys_role(role_id,role_name,role_key,role_sort,status,del_flag) VALUES (9601,'Builder Viewer','pms-builder-viewer',51,'0','0')"])
  (jdbc/execute! db ["INSERT INTO sys_role_menu(role_id,menu_id) SELECT 9601,menu_id FROM sys_menu WHERE perms IN ('pms:project:list','pms:project:query')"])
  (doseq [[id r] [[9611 9600] [9612 9601]]]
    (jdbc/execute! db ["INSERT INTO sys_user(user_id,dept_id,user_name,nick_name,status,del_flag) VALUES (?,1,?,?,'0','0')"
                       id (str "bld-" id) (str "计划测试" id)])
    (jdbc/execute! db ["INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)" id r])))


(defn- fixture
  [f]
  (let [file (Files/createTempFile "pms-builder-test-" ".db" (make-array java.nio.file.attribute.FileAttribute 0))
        db (jdbc/get-datasource {:jdbcUrl (str "jdbc:sqlite:" file)})]
    (try
      (migratus/migrate {:store :database :db {:datasource db} :migration-dir "migrations-sqlite"})
      (seed! db)
      (binding [*svc* {:db db :query-fn (query-fn db) :file-dir (str (Files/createTempDirectory "pms-bld-files-" (make-array java.nio.file.attribute.FileAttribute 0)))}]
        (f))
      (finally
        (Files/deleteIfExists file)))))


(use-fixtures :each fixture)


(defn- actor
  ([uid] (pms/actor *svc* {:user-id uid}))
  ([uid _mode] (pms/actor *svc* {:user-id uid})))


(defn- new-project!
  [pno ptype start]
  (let [res (pms/create-project! *svc* (actor 9611)
                                 {:project_no pno :name (str "测试项目 " pno)
                                  :customer "测试客户" :contract_no (str "CT-" pno)
                                  :project_type ptype :dept_id 1 :manager_id 9611
                                  :start_date start :end_date "2027-06-30"})]
    (:project_id res)))


(defn- ver
  [id]
  (:version (pms/project *svc* (actor 9611) id)))


(defn- err-status
  [f]
  (try (f) nil (catch clojure.lang.ExceptionInfo e (:status (ex-data e)))))


(deftest batch-create-five-level-idempotent-cycle-and-backward
  (let [id (new-project! "BLD-01" "line" "2026-10-01")
        tasks [{:wbs_code "X.1" :name "一级" :task_type "summary" :duration_days 0}
               {:wbs_code "X.1.1" :name "二级" :task_type "summary" :parent_code "X.1" :duration_days 0}
               {:wbs_code "X.1.1.1" :name "三级" :task_type "summary" :parent_code "X.1.1" :duration_days 0}
               {:wbs_code "X.1.1.1.1" :name "四级" :task_type "summary" :parent_code "X.1.1.1" :duration_days 0}
               {:wbs_code "X.1.1.1.1.1" :name "五级" :task_type "summary" :parent_code "X.1.1.1.1" :duration_days 0}
               {:wbs_code "X.T1" :name "机械设计" :task_type "task" :parent_code "X.1.1.1.1.1" :duration_days 5}
               {:wbs_code "X.T2" :name "电气设计" :task_type "task" :parent_code "X.1.1.1.1.1" :duration_days 4}
               {:wbs_code "X.M1" :name "DQ评审" :task_type "milestone" :parent_code "X.1.1.1.1.1" :duration_days 0}]
        deps [{:predecessor_code "X.T1" :successor_code "X.T2" :dependency_type "FS" :lag_days 0}
              {:predecessor_code "X.T2" :successor_code "X.M1" :dependency_type "FS" :lag_days 0}]
        res (:result (planning/batch-create-plan! *svc* (actor 9611) id
                                                  {:version (ver id) :tasks tasks :dependencies deps
                                                   :target_end_date "2026-12-31" :reason "五级批建"}))]
    (is (= 8 (:created_count res)))
    (is (= 0 (:skipped_count res)))
    (is (= 2 (:dependency_count res)))
    (let [plan (planning/read-plan *svc* (actor 9611) id)
          by-code (into {} (map (juxt :wbs_code identity) (:tasks plan)))]
      (is (= "五级计划" (:plan_level_label (by-code "X.1.1.1.1.1"))))
      (is (= "2026-12-31" (get-in plan [:schedule :end_date]))))
    (testing "重复调用幂等跳过"
      (let [res2 (:result (planning/batch-create-plan! *svc* (actor 9611) id
                                                       {:version (ver id) :tasks tasks :dependencies deps}))]
        (is (= 0 (:created_count res2)))
        (is (= 8 (:skipped_count res2)))
        (is (= 0 (:dependency_count res2)))))
    (testing "环依赖返回 409 且原子回滚"
      (is (= 409 (err-status #(planning/batch-create-plan! *svc* (actor 9611) id
                                                           {:version (ver id)
                                                            :tasks [{:wbs_code "X.T3" :name "坏任务" :task_type "task" :duration_days 2}]
                                                            :dependencies [{:predecessor_code "X.T2" :successor_code "X.T1" :dependency_type "FS"}]})))))
    (testing "只读角色拒绝 403"
      (is (= 403 (err-status #(planning/batch-create-plan! *svc* (actor 9612 :viewer) id
                                                           {:version (ver id)
                                                            :tasks [{:wbs_code "X.V1" :name "越权" :task_type "task" :duration_days 1}]})))))))


(deftest clone-plan-remaps-prefix-and-shifts-dates
  (let [src (new-project! "SRC-01" "equipment" "2026-10-01")
        dst (new-project! "DST-02" "equipment" "2026-11-02")
        _ (planning/batch-create-plan! *svc* (actor 9611) src
                                       {:version (ver src)
                                        :tasks [{:wbs_code "SRC-01.P1" :name "设计" :task_type "summary" :duration_days 0}
                                                {:wbs_code "SRC-01.P1.1" :name "方案" :task_type "task" :parent_code "SRC-01.P1" :duration_days 5}
                                                {:wbs_code "SRC-01.P1.2" :name "评审" :task_type "milestone" :parent_code "SRC-01.P1" :duration_days 0}]
                                        :dependencies [{:predecessor_code "SRC-01.P1.1" :successor_code "SRC-01.P1.2" :dependency_type "FS"}]})
        cloned (:result (planning/clone-plan! *svc* (actor 9611) dst
                                              {:version (ver dst) :source_project_id src :start_date "2026-11-02" :reason "复制标杆"}))]
    (is (= 3 (:created_count cloned)))
    (is (= 1 (:dependency_count cloned)))
    (let [plan (planning/read-plan *svc* (actor 9611) dst)
          by-code (into {} (map (juxt :wbs_code identity) (:tasks plan)))]
      (is (contains? by-code "DST-02.P1"))
      (is (contains? by-code "DST-02.P1.1"))
      (is (= "2026-11-02" (:start_date (by-code "DST-02.P1.1"))))
      (is (= "DST-02.P1.1" (:wbs_code (first (:predecessors (by-code "DST-02.P1.2")))))))))


(deftest ai-plan-draft-generates-five-level-preview-without-writing
  (let [id (new-project! "AI-01" "line" "2026-11-02")
        v-before (ver id)
        draft (planning/ai-plan-draft! *svc* (actor 9611) id
                                       {:prompt "新能源干法电极整线含长周期预投" :depth 5 :target_end_date "2027-04-30"})]
    (is (= v-before (ver id)) "草案生成不得修改项目版本或写库")
    (is (seq (:thinking_steps draft)))
    (is (>= (get-in draft [:summary_counts :plan_count]) 5))
    (is (>= (get-in draft [:summary_counts :task_count]) 8))
    (is (>= (get-in draft [:summary_counts :milestone_count]) 3))
    (is (>= (get-in draft [:summary_counts :dependency_count]) 10))
    (is (= "2027-04-30" (get-in draft [:schedule_preview :end_date])))
    (testing "生成的草案可直接原子落库"
      (let [res (:result (planning/batch-create-plan! *svc* (actor 9611) id
                                                      {:version (ver id)
                                                       :tasks (:tasks draft)
                                                       :dependencies (:dependencies draft)
                                                       :reason "确认AI草案"}))]
        (is (= (get-in draft [:summary_counts :total_count]) (:created_count res)))
        (is (= (get-in draft [:summary_counts :dependency_count]) (:dependency_count res)))))))


(deftest shangshui-five-level-template-instantiates-and-derives
  (let [imported (config/import-catalog! *svc* (actor 9611) "project-template" {:code "TPL-SHANGSHUI-LINE"})
        tpl (config/publish! *svc* (actor 9611) "project-template" (:id imported) {:reason "发布5级整线模板"})
        id (new-project! "SS-01" "line" "2026-11-02")
        _ (gov/command! *svc* (actor 9611) id :template-instances :create nil {:version (ver id) :template_id (:id tpl)})
        derived (:result (planning/derive-network! *svc* (actor 9611) id {:version (ver id) :reason "派生5级蓝图"}))
        plan (planning/read-plan *svc* (actor 9611) id)
        by-code (into {} (map (juxt :wbs_code identity) (:tasks plan)))]
    (is (>= (:blueprint_count derived) 24))
    (is (contains? by-code "BP.D.01.01.01.01"))
    (is (= "五级计划" (:plan_level_label (by-code "BP.D.01.01.01.01"))))))


(deftest mcp-batch-create-plan-tool-works-and-enforces-perms
  (let [id (new-project! "MCP-01" "equipment" "2026-11-02")
        ctx {:pms-service *svc* :query-fn (:query-fn *svc*)}
        denied (tools/invoke-tool ctx (actor 9612 :viewer) "read_write" "pms_batch_create_plan"
                                  {:project_id id :tasks [{:wbs_code "M.1" :name "x" :task_type "task" :duration_days 2}]})
        ok (tools/invoke-tool ctx (actor 9611) "read_write" "pms_batch_create_plan"
                              {:project_id id
                               :tasks [{:wbs_code "M.P" :name "AI阶段" :task_type "summary" :duration_days 0}
                                       {:wbs_code "M.T1" :name "AI任务" :task_type "task" :parent_code "M.P" :duration_days 4}]
                               :dependencies []
                               :reason "MCP测试"})]
    (is (false? (:ok? denied)))
    (is (true? (:ok? ok)))
    (is (= 2 (get-in ok [:data :result :created_count])))))
