(ns com.ruoyi.pms-subplan-transition-test
  "验证多层级分权子计划、时间窗冲突、自动卷积、ERP齐套禁报工、三大CSV过渡导入及大项目群向上卷积."
  (:require
    [clojure.test :refer [deftest is testing use-fixtures]]
    [com.ruoyi.domain.pms.lifecycle :as lifecycle]
    [com.ruoyi.domain.pms.planning :as planning]
    [com.ruoyi.domain.pms.portfolio :as portfolio]
    [com.ruoyi.domain.pms.queries :as queries]
    [com.ruoyi.domain.pms.service :as pms]
    [com.ruoyi.domain.pms.transition-import :as transition]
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
  (jdbc/execute! db ["INSERT INTO sys_role(role_id,role_name,role_key,role_sort,status,del_flag) VALUES (9750,'Subplan PM','pms-sp-main',80,'0','0')"])
  (jdbc/execute! db ["INSERT INTO sys_role_menu(role_id,menu_id) SELECT 9750,menu_id FROM sys_menu WHERE perms LIKE 'pms:%'"])
  (jdbc/execute! db ["INSERT INTO sys_role(role_id,role_name,role_key,role_sort,status,del_flag) VALUES (9751,'Subplan Only','pms-sp-only',81,'0','0')"])
  (jdbc/execute! db ["INSERT INTO sys_role_menu(role_id,menu_id) SELECT 9751,menu_id FROM sys_menu WHERE perms IN ('pms:project:list','pms:project:query')"])
  (doseq [[id r uname nick] [[9761 9750 "sp_main" "主PM张工"]
                             [9762 9751 "sp_design" "设计PM林工"]
                             [9763 9751 "sp_mfg" "制造PM吴工"]
                             [9764 9751 "sp_eng" "工程师赵工"]]]
    (jdbc/execute! db ["INSERT INTO sys_user(user_id,dept_id,user_name,nick_name,status,del_flag) VALUES (?,1,?,?,'0','0')"
                       id uname nick])
    (jdbc/execute! db ["INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)" id r])))


(defn- fixture
  [f]
  (let [file (Files/createTempFile "pms-subplan-test-" ".db" (make-array java.nio.file.attribute.FileAttribute 0))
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
(defn- ver [pid] (:version (pms/project *svc* (actor 9761) pid)))


(defn- err-status
  [f]
  (try (f) :ok
       (catch clojure.lang.ExceptionInfo e
         (if (:pms-error (ex-data e)) (:status (ex-data e)) (throw e)))))


(defn- setup-program-and-order!
  []
  (let [pm (actor 9761)
        pgm (pms/create-project! *svc* pm
                                 {:project_no "PGM-SS-T01" :name "尚水干法电极大项目群"
                                  :project_type "line" :project_level "program"
                                  :manager_id 9761 :dept_id 1 :start_date "2026-01-05" :end_date "2026-12-31"})
        order1 (pms/create-project! *svc* pm
                                    {:project_no "SS-T01" :name "宁德整线订单(6台单机)"
                                     :project_type "line" :project_level "order"
                                     :parent_project_id (:project_id pgm)
                                     :manager_id 9761 :dept_id 1 :start_date "2026-02-01" :end_date "2026-06-30"})
        order2 (pms/create-project! *svc* pm
                                    {:project_no "SS-T02" :name "辅线配套订单"
                                     :project_type "equipment" :project_level "order"
                                     :parent_project_id (:project_id pgm)
                                     :manager_id 9761 :dept_id 1 :start_date "2026-02-01" :end_date "2026-06-30"})]
    (doseq [uid [9762 9763 9764]]
      (pms/set-member! *svc* pm (:project_id order1) {:user_id uid :role "viewer"}))
    {:pgm pgm :order1 order1 :order2 order2}))


(deftest subplan-rbac-rollup-conflict-and-drilldown-test
  (let [{:keys [order1]} (setup-program-and-order!)
        pid (:project_id order1)
        main-pm (actor 9761)
        design-pm (actor 9762)
        mfg-pm (actor 9763)
        eng (actor 9764)
        ;; 建主计划容器、设计子计划(红线 2026-02-28)、制造子计划、ERP齐套节点
        main-root (:result (planning/create-task! *svc* main-pm pid
                                                  {:version (ver pid) :wbs_code "M1" :name "主机#1"
                                                   :task_type "summary" :duration_days 0 :start_date "2026-02-01"}))
        des-sp (:result (planning/create-task! *svc* main-pm pid
                                               {:version (ver pid) :parent_id (:task_id main-root)
                                                :wbs_code "M1-DES" :name "主机#1设计子计划"
                                                :task_type "summary" :duration_days 0 :start_date "2026-02-01"
                                                :subplan_flag 1 :subplan_owner_id 9762 :window_end_date "2026-02-28"
                                                :data_source_mode "plm_release"}))
        mfg-sp (:result (planning/create-task! *svc* main-pm pid
                                               {:version (ver pid) :parent_id (:task_id main-root)
                                                :wbs_code "M1-MFG" :name "主机#1制造子计划"
                                                :task_type "summary" :duration_days 0 :start_date "2026-03-01"
                                                :subplan_flag 1 :subplan_owner_id 9763
                                                :data_source_mode "erp_wo_receipt"}))
        kit-task (:result (planning/create-task! *svc* main-pm pid
                                                 {:version (ver pid) :parent_id (:task_id main-root)
                                                  :wbs_code "M1-KIT" :name "主机#1 ERP齐套监控"
                                                  :task_type "task" :duration_days 5 :start_date "2026-02-20"
                                                  :data_source_mode "erp_kitting"}))]
    (testing "设计 PM 无法修改主计划或他人子计划，仅能在所辖子计划内拆解"
      (is (= 403 (err-status #(planning/create-task! *svc* design-pm pid
                                                     {:version (ver pid) :wbs_code "HACK-1" :name "越权主任务"
                                                      :task_type "task" :duration_days 3 :start_date "2026-02-01"}))))
      (is (= 403 (err-status #(planning/create-task! *svc* design-pm pid
                                                     {:version (ver pid) :parent_id (:task_id mfg-sp)
                                                      :wbs_code "HACK-2" :name "越权制造任务"
                                                      :task_type "task" :duration_days 3 :start_date "2026-03-01"}))))
      (is (= 403 (err-status #(planning/update-task! *svc* design-pm pid (:task_id des-sp)
                                                     {:version (ver pid) :window_end_date "2026-12-31"})))))

    (let [t1 (:result (planning/create-task! *svc* design-pm pid
                                             {:version (ver pid) :parent_id (:task_id des-sp)
                                              :wbs_code "M1-DES.01" :name "机架设计"
                                              :task_type "task" :duration_days 5 :start_date "2026-02-02" :owner_id 9764}))
          t2 (:result (planning/create-task! *svc* design-pm pid
                                             {:version (ver pid) :parent_id (:task_id des-sp)
                                              :wbs_code "M1-DES.02" :name "传动设计"
                                              :task_type "task" :duration_days 5 :start_date "2026-02-02" :owner_id 9764}))
          t3 (:result (planning/create-task! *svc* design-pm pid
                                             {:version (ver pid) :parent_id (:task_id des-sp)
                                              :wbs_code "M1-DES.03" :name "电气设计"
                                              :task_type "task" :duration_days 5 :start_date "2026-02-02" :owner_id 9762}))
          t4 (:result (planning/create-task! *svc* design-pm pid
                                             {:version (ver pid) :parent_id (:task_id des-sp)
                                              :wbs_code "M1-DES.04" :name "管道设计(故意超窗)"
                                              :task_type "task" :duration_days 10 :start_date "2026-02-25" :owner_id 9762}))
          _ (:result (planning/create-task! *svc* mfg-pm pid
                                            {:version (ver pid) :parent_id (:task_id mfg-sp)
                                             :wbs_code "M1-MFG.01" :name "主机机加装配"
                                             :task_type "task" :duration_days 10 :start_date "2026-03-02"
                                             :data_source_mode "erp_wo_receipt"
                                             :external_work_order "WO-ERP-20260301"}))]
      ;; 推进项目到 execution 以测报工与齐套拦截
      (jdbc/execute! (:db *svc*) ["UPDATE pms_project SET status='execution' WHERE project_id=?" pid])

      (testing "子计划时间窗超窗自动检测"
        (let [model (planning/read-plan *svc* main-pm pid)
              conflicts (filter #(= "subplan_window" (:conflict_type %)) (:plan_conflicts model))]
          (is (seq conflicts))
          (is (= (:task_id t4) (:task_id (first conflicts))))))

      (testing "ERP齐套节点严禁手工报工 (409)"
        (is (= 409 (err-status #(planning/task-feedback! *svc* main-pm pid (:task_id kit-task)
                                                         {:version (ver pid) :status "in_progress"
                                                          :percent_complete 50 :remaining_days 2})))))

      (testing "工程师/设计PM报工自动卷积 (等权重100+100+40+0 / 4 = 60%, 按工期5/5/5/10校验)"
        (planning/task-feedback! *svc* eng pid (:task_id t1)
                                 {:version (ver pid) :status "done" :percent_complete 100 :remaining_days 0 :comment "机架定型"})
        (planning/task-feedback! *svc* eng pid (:task_id t2)
                                 {:version (ver pid) :status "done" :percent_complete 100 :remaining_days 0 :comment "传动定型"})
        (planning/task-feedback! *svc* design-pm pid (:task_id t3)
                                 {:version (ver pid) :status "in_progress" :percent_complete 40 :remaining_days 3 :comment "PLC选型"})
        (let [des-model (planning/read-plan *svc* design-pm pid)
              sp-info (first (filter #(= (:task_id des-sp) (:task_id %)) (:subplans des-model)))
              t-row (first (filter #(= (:task_id t1) (:task_id %)) (:tasks des-model)))
              m-row (first (filter #(= (:task_id main-root) (:task_id %)) (:tasks des-model)))]
          (is (false? (:is_main_plan_editor des-model)))
          (is (true? (:can_manage sp-info)))
          (is (true? (:can_edit t-row)))
          (is (false? (:can_edit m-row)))
          ;; (100*5 + 100*5 + 40*5 + 0*10) / 25 = 1200 / 25 = 48%
          (is (= 48 (:rollup_percent sp-info))))))))


(deftest transition-imports-and-program-rollup-test
  (let [{:keys [pgm order1 order2]} (setup-program-and-order!)
        pid (:project_id order1)
        main-pm (actor 9761)
        mfg-pm (actor 9763)
        kit (:result (planning/create-task! *svc* main-pm pid
                                            {:version (ver pid) :wbs_code "M1-KIT" :name "ERP齐套"
                                             :task_type "task" :duration_days 5 :start_date "2026-02-01"
                                             :data_source_mode "erp_kitting"}))
        mfg-sp (:result (planning/create-task! *svc* main-pm pid
                                               {:version (ver pid) :wbs_code "M1-MFG" :name "制造子计划"
                                                :task_type "summary" :duration_days 0 :start_date "2026-03-01"
                                                :subplan_flag 1 :subplan_owner_id 9763
                                                :data_source_mode "erp_wo_receipt"}))
        _ (:result (planning/create-task! *svc* mfg-pm pid
                                          {:version (ver pid) :parent_id (:task_id mfg-sp)
                                           :wbs_code "M1-MFG.01" :name "主机装配工单"
                                           :task_type "task" :duration_days 10 :start_date "2026-03-01"
                                           :data_source_mode "erp_wo_receipt"
                                           :external_work_order "WO-ERP-001"}))]
    (jdbc/execute! (:db *svc*) ["UPDATE pms_project SET status='execution' WHERE project_id=?" pid])

    (testing "ERP 齐套 CSV 导入同步更新 BOM 与 erp_kitting 节点进度"
      (let [res (:result (transition/import-erp-kitting!
                           *svc* main-pm pid
                           {:version (ver pid) :batch_no "KIT-B01" :reason "测试"
                            :rows [{:bom_code "BOM-01" :material_code "M1" :material_name "主辊" :required_qty 2 :available_qty 2 :unit "件" :task_wbs "M1-KIT"}
                                   {:bom_code "BOM-01" :material_code "M2" :material_name "PLC" :required_qty 2 :available_qty 1 :unit "套" :task_wbs "M1-KIT"}]}))]
        (is (= 1 (:bom_count res)))
        (is (= 50 (:kit_percent (first (:boms res)))))
        (is (= 50 (:percent_complete (first (:updated_tasks res)))))
        ;; 重复批次号幂等拦截 409
        (is (= 409 (err-status #(transition/import-erp-kitting!
                                  *svc* main-pm pid
                                  {:version (ver pid) :batch_no "KIT-B01" :rows [{:bom_code "BOM-01" :material_code "M1" :material_name "主辊" :required_qty 2 :available_qty 2 :unit "件"}]}))))))

    (testing "ERP 生产工单入库多行批量导入推进任务完工 (支持子计划PM导入且不撞 UNIQUE(project_id,project_version))"
      (planning/create-task! *svc* mfg-pm pid
                             {:version (ver pid) :parent_id (:task_id mfg-sp)
                              :wbs_code "M1-MFG.02" :name "辊系装配工单"
                              :task_type "task" :duration_days 10 :start_date "2026-03-10"
                              :data_source_mode "erp_wo_receipt"
                              :external_work_order "WO-ERP-002"})
      (let [res (:result (transition/import-erp-work-orders!
                           *svc* mfg-pm pid
                           {:version (ver pid) :batch_no "WO-B01"
                            :rows [{:work_order_no "WO-ERP-001" :planned_qty 1 :completed_qty 1 :receipt_status "completed"}
                                   {:work_order_no "WO-ERP-002" :planned_qty 2 :completed_qty 1 :receipt_status "partial"}]}))]
        (is (= 2 (:updated_count res)))
        (is (= 100 (:percent_complete (first (:updated_tasks res)))))
        (is (= "done" (:status (first (:updated_tasks res)))))
        (is (= 50 (:percent_complete (second (:updated_tasks res)))))))

    (testing "OA/汇联易报销费用归集导入并按单号去重"
      (let [r1 (:result (transition/import-oa-expenses!
                          *svc* main-pm pid
                          {:version (ver pid) :period "2026-12" :batch_no "HLY-B01"
                           :rows [{:voucher_no "HLY-001" :source_system "汇联易" :category "travel" :label "差旅" :amount "1000.00"}
                                  {:voucher_no "HLY-002" :source_system "OA" :category "other" :label "外协" :amount "500.50"}]}))
            r2 (:result (transition/import-oa-expenses!
                          *svc* main-pm pid
                          {:version (ver pid) :period "2026-12" :batch_no "HLY-B02"
                           :rows [{:voucher_no "HLY-001" :source_system "汇联易" :category "travel" :label "差旅" :amount "1000.00"}
                                  {:voucher_no "HLY-003" :source_system "汇联易" :category "travel" :label "住宿" :amount "300.00"}]}))]
        (is (= 2 (:imported_count r1)))
        (is (= "1500.50" (:total_amount r1)))
        (is (= 1 (:imported_count r2)))
        (is (= 1 (:skipped_count r2)))
        (is (= "300.00" (:total_amount r2)))))

    (testing "大项目群自动汇总旗下多个订单项目进度"
      (let [pf (portfolio/portfolio *svc* main-pm)
            p (first (filter #(= (:project_id pgm) (:project_id %)) (:programs pf)))]
        (is (some? p))
        (is (= 2 (:child_count p)))
        (is (pos? (:overall_percent p)))))))
