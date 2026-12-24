(ns com.ruoyi.pms-benchmark-ux-test
  "PPT 标杆界面与功能升级集成测试: 客户交期治理字段, 批量任务操作, 另存为模板, 跨项目问题/风险总表与分类典型风险库."
  (:require
    [clojure.test :refer [deftest is testing use-fixtures]]
    [com.ruoyi.domain.pms.config :as config]
    [com.ruoyi.domain.pms.governance :as gov]
    [com.ruoyi.domain.pms.planning :as planning]
    [com.ruoyi.domain.pms.planning.builder :as builder]
    [com.ruoyi.domain.pms.portfolio :as portfolio]
    [com.ruoyi.domain.pms.queries :as queries]
    [com.ruoyi.domain.pms.service :as pms]
    [conman.core :as conman]
    [migratus.core :as migratus]
    [next.jdbc :as jdbc])
  (:import
    (java.nio.file
      Files)))


(def ^:dynamic *svc* nil)


(defn- query-fn
  [db]
  (let [qs (:fns (apply conman/bind-connection-map db {} queries/filenames))]
    (fn
      ([n p] ((get-in qs [n :fn]) p))
      ([tx n p] ((get-in qs [n :fn]) tx p)))))


(defn- seed!
  [db]
  (jdbc/execute! db ["INSERT INTO sys_role(role_id,role_name,role_key,role_sort,status,del_flag) VALUES (9700,'UX Admin','pms-ux-admin',60,'0','0')"])
  (jdbc/execute! db ["INSERT INTO sys_role_menu(role_id,menu_id) SELECT 9700,menu_id FROM sys_menu WHERE perms LIKE 'pms:%'"])
  (jdbc/execute! db ["INSERT INTO sys_role(role_id,role_name,role_key,role_sort,status,del_flag) VALUES (9701,'UX Viewer','pms-ux-viewer',61,'0','0')"])
  (jdbc/execute! db ["INSERT INTO sys_role_menu(role_id,menu_id) SELECT 9701,menu_id FROM sys_menu WHERE perms IN ('pms:project:list','pms:project:query')"])
  (doseq [[id r] [[9711 9700] [9712 9701]]]
    (jdbc/execute! db ["INSERT INTO sys_user(user_id,dept_id,user_name,nick_name,status,del_flag) VALUES (?,1,?,?,'0','0')"
                       id (str "ux-" id) (str "标杆测试" id)])
    (jdbc/execute! db ["INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)" id r])))


(defn- fixture
  [f]
  (let [file (Files/createTempFile "pms-ux-test-" ".db" (make-array java.nio.file.attribute.FileAttribute 0))
        db (jdbc/get-datasource {:jdbcUrl (str "jdbc:sqlite:" file)})]
    (try
      (migratus/migrate {:store :database :db {:datasource db} :migration-dir "migrations-sqlite"})
      (seed! db)
      (binding [*svc* {:db db :query-fn (query-fn db)}]
        (f))
      (finally
        (Files/deleteIfExists file)))))


(use-fixtures :each fixture)


(defn- actor [uid] (pms/actor *svc* {:user-id uid}))


(deftest delivery-governance-fields-test
  (let [pm (actor 9711)
        created (pms/create-project! *svc* pm
                                     {:project_no "UX-2026-01"
                                      :name "客户交期治理测试项目"
                                      :project_type "line"
                                      :customer "尚水智能"
                                      :manager_id 9711
                                      :dept_id 1
                                      :start_date "2027-01-04"
                                      :end_date "2027-06-30"
                                      :sales_order_no "SO-2026-8801"
                                      :customer_delivery_date "2027-06-15"
                                      :procurement_cycle_days 45
                                      :delivery_terms "厂内FAT+现场SAT"})
        pid (:project_id created)]
    (is (= "SO-2026-8801" (:sales_order_no created)))
    (is (= "2027-06-15" (:customer_delivery_date created)))
    (is (= 45 (:procurement_cycle_days created)))
    (is (= "厂内FAT+现场SAT" (:delivery_terms created)))
    (let [pf (portfolio/portfolio *svc* pm)
          card (first (filter #(= pid (:project_id %)) (:projects pf)))]
      (is (= "SO-2026-8801" (:sales_order_no card)))
      (is (= "2027-06-15" (:customer_delivery_date card))))))


(deftest batch-action-and-save-as-template-test
  (let [pm (actor 9711)
        viewer (actor 9712)
        proj (pms/create-project! *svc* pm
                                  {:project_no "UX-2026-02"
                                   :name "批量操作与另存模板项目"
                                   :project_type "line"
                                   :manager_id 9711
                                   :dept_id 1
                                   :start_date "2027-01-04"
                                   :end_date "2027-06-30"})
        pid (:project_id proj)
        _ (pms/set-member! *svc* pm pid {:user_id 9712 :role "viewer"})
        p1 (pms/project *svc* pm pid)
        t1 (get-in (planning/create-task! *svc* pm pid {:version (:version p1) :wbs_code "A" :name "立项" :task_type "summary" :duration_days 0}) [:result :task_id])
        p2 (pms/project *svc* pm pid)
        t2 (get-in (planning/create-task! *svc* pm pid {:version (:version p2) :parent_id t1 :wbs_code "A.01" :name "章程编制" :task_type "task" :duration_days 5 :owner_id 9711}) [:result :task_id])
        p3 (pms/project *svc* pm pid)
        t3 (get-in (planning/create-task! *svc* pm pid {:version (:version p3) :parent_id t1 :wbs_code "A.02" :name "团队任命" :task_type "task" :duration_days 3 :owner_id 9711}) [:result :task_id])
        p4 (pms/project *svc* pm pid)]
    (testing "批量暂停 -> 批量重启 -> 批量改负责人"
      (let [r1 (builder/batch-action-tasks! *svc* pm pid {:version (:version p4) :action "pause" :task_ids [t2 t3] :reason "客户需求暂停"})
            tasks1 (:tasks (planning/read-plan *svc* pm pid))]
        (is (= 2 (get-in r1 [:result :count])))
        (is (every? #(= "paused" (:status %)) (filter #(contains? #{t2 t3} (:task_id %)) tasks1)))
        (let [r2 (builder/batch-action-tasks! *svc* pm pid {:version (:project_version r1) :action "resume" :task_ids [t2]})
              tasks2 (:tasks (planning/read-plan *svc* pm pid))]
          (is (= "todo" (:status (first (filter #(= t2 (:task_id %)) tasks2)))))
          (let [r3 (builder/batch-action-tasks! *svc* pm pid {:version (:project_version r2) :action "reassign" :task_ids [t2 t3] :owner_id 9712})
                tasks3 (:tasks (planning/read-plan *svc* pm pid))]
            (is (every? #(= 9712 (:owner_id %)) (filter #(contains? #{t2 t3} (:task_id %)) tasks3)))))))
    (testing "乐观锁冲突返回 409"
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"已被其他操作更新"
                            (builder/batch-action-tasks! *svc* pm pid {:version 1 :action "cancel" :task_ids [t2]}))))
    (testing "另存为平台模板并立即发布; 无权限用户拒绝"
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"没有操作权限"
                            (builder/save-as-template! *svc* viewer pid {:code "TPL-FAIL" :title "越权"})))
      (let [tpl (builder/save-as-template! *svc* pm pid {:code "TPL-UX-SAVE" :title "保存标杆模板" :publish true})]
        (is (= "published" (:status tpl)))
        (is (= "TPL-UX-SAVE" (:code tpl)))
        (is (= 3 (count (:wbs_blueprint tpl))))))))


(deftest cross-project-boards-and-risk-library-test
  (let [pm (actor 9711)
        proj (pms/create-project! *svc* pm
                                  {:project_no "UX-2026-03"
                                   :name "问题风险总表项目"
                                   :project_type "equipment"
                                   :manager_id 9711
                                   :dept_id 1
                                   :start_date "2027-01-04"
                                   :end_date "2027-05-01"})
        pid (:project_id proj)
        _ (gov/command! *svc* pm pid :issues :create nil
                        {:version (:version proj) :title "电机装配干涉" :severity "blocker" :owner_id 9711 :due_date "2026-12-01"})
        p2 (pms/project *svc* pm pid)
        _ (gov/command! *svc* pm pid :risks :from-library nil
                        {:version (:version p2) :template_key "supply-outage" :owner_id 9711 :due_date "2027-02-01"})
        ib (portfolio/issues-board *svc* pm)
        rb (portfolio/risks-board *svc* pm)
        lib (portfolio/risk-library *svc* pm)]
    (is (= 1 (get-in ib [:summary :total])))
    (is (= 1 (get-in ib [:summary :blocker])))
    (is (= 1 (get-in ib [:summary :overdue])))
    (is (= 1 (get-in rb [:summary :total])))
    (is (= 1 (get-in rb [:summary :high])))
    (is (>= (count (:items lib)) 5))
    (is (seq (:categories lib)))))


(deftest project-overview-and-micro-matrix-test
  (let [pm (actor 9711)
        outsider (actor 9712)
        proj (pms/create-project! *svc* pm
                                  {:project_no "UX-2026-04"
                                   :name "单项目总览与微矩阵测试"
                                   :project_type "line"
                                   :manager_id 9711
                                   :dept_id 1
                                   :start_date "2026-11-01"
                                   :end_date "2027-06-30"})
        pid (:project_id proj)
        t1 (get-in (planning/create-task! *svc* pm pid {:version (:version proj) :wbs_code "A" :name "设计" :task_type "summary" :duration_days 0}) [:result :task_id])
        p1 (pms/project *svc* pm pid)
        _ (planning/create-task! *svc* pm pid {:version (:version p1) :parent_id t1 :wbs_code "A.01" :name "逾期任务" :task_type "task" :duration_days 5 :start_date "2026-11-01" :owner_id 9711})
        p2 (pms/project *svc* pm pid)
        _ (planning/create-task! *svc* pm pid {:version (:version p2) :parent_id t1 :wbs_code "A.02" :name "远期任务" :task_type "task" :duration_days 10 :start_date "2027-03-01" :owner_id 9711})
        p3 (pms/project *svc* pm pid)
        _ (gov/command! *svc* pm pid :risks :from-library nil {:version (:version p3) :template_key "supply-outage" :owner_id 9711 :due_date "2027-02-01"})
        pf (portfolio/portfolio *svc* pm)
        card (first (filter #(= pid (:project_id %)) (:projects pf)))
        ov (portfolio/project-overview *svc* pm pid)]
    (is (= 2 (:tasks_pending card)))
    (is (= 1 (:tasks_overdue card)))
    (is (= 0 (:tasks_done card)))
    (is (= 1 (:risks_high card)))
    (is (= 2 (get-in ov [:summary :total])))
    (is (= 1 (get-in ov [:summary :overdue_incomplete])))
    (is (seq (:weekly_plan ov)))
    (is (= 1 (count (:by_member_tasks ov))))
    (is (= 120.0 (:planned_hours (first (:by_member_hours ov)))))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"没有该项目的数据访问权限"
                          (portfolio/project-overview *svc* outsider pid)))))
