(ns com.ruoyi.pms-blueprint-gaps-test
  "蓝图偏差追平真实数据库测试: A06 订单行物料匹配, D07 采购分类追踪, E06 国际项目出口申请,
   B18 交期变更与项目解冻, B14 项目交底 Gate (G7) 联动."
  (:require
    [clojure.test :refer [deftest is testing use-fixtures]]
    [com.ruoyi.domain.pms.delivery :as delivery]
    [com.ruoyi.domain.pms.delivery.procurement :as procurement]
    [com.ruoyi.domain.pms.governance :as gov]
    [com.ruoyi.domain.pms.lifecycle :as lifecycle]
    [com.ruoyi.domain.pms.queries :as queries]
    [com.ruoyi.domain.pms.service :as pms]
    [conman.core :as conman]
    [migratus.core :as migratus]
    [next.jdbc :as jdbc])
  (:import
    (java.nio.file
      Files)
    (java.nio.file.attribute
      FileAttribute)
    (java.time
      LocalDate)))


(def ^:dynamic *service* nil)
(def ^:dynamic *jdbc-url* (System/getenv "PMS_TEST_JDBC_URL"))


(defn- query-function
  [db]
  (let [queries (:fns (apply conman/bind-connection-map db {} queries/filenames))]
    (fn
      ([name params] ((get-in queries [name :fn]) params))
      ([tx name params] ((get-in queries [name :fn]) tx params)))))


(defn- seed!
  [db]
  (jdbc/execute! db ["INSERT INTO sys_role(role_id,role_name,role_key,role_sort,status,del_flag) VALUES (9750,'Blueprint test','pms-bp-test',70,'0','0')"])
  (jdbc/execute! db ["INSERT INTO sys_role_menu(role_id,menu_id) SELECT 9750,menu_id FROM sys_menu WHERE perms LIKE 'pms:%'"])
  (doseq [id [9751 9752]]
    (jdbc/execute! db ["INSERT INTO sys_user(user_id,dept_id,user_name,nick_name,status,del_flag) VALUES (?,1,?,?,'0','0')"
                       id (str "bp-test-" id) (str "蓝图测试" id)])
    (jdbc/execute! db ["INSERT INTO sys_user_role(user_id,role_id) VALUES (?,9750)" id])))


(defn- database-fixture
  [f]
  (let [file (when-not *jdbc-url* (Files/createTempFile "pms-bp-test-" ".db" (make-array FileAttribute 0)))
        url (or *jdbc-url* (str "jdbc:sqlite:" file))
        db (jdbc/get-datasource {:jdbcUrl url})]
    (try
      (migratus/migrate {:store :database :db {:datasource db}
                         :migration-dir (if (.contains url "mysql") "migrations" "migrations-sqlite")})
      (seed! db)
      (binding [*service* {:db db :query-fn (query-function db)}] (f))
      (finally (when file (Files/deleteIfExists file))))))


(use-fixtures :once database-fixture)


(defn- actor [uid] (pms/actor *service* {:user-id uid}))
(defn- ver [pid] (:version (pms/project *service* (actor 9751) pid)))


(defn- make-project!
  [no]
  (let [p (pms/create-project! *service* (actor 9751)
                                {:project_no no :name (str "蓝图测试-" no) :customer "测试客户"
                                 :contract_no (str "HT-" no) :project_type "equipment"
                                 :manager_id 9751 :dept_id 1
                                 :start_date "2026-10-01" :end_date "2026-12-31"})]
    (pms/set-member! *service* (actor 9751) (:project_id p) {:user_id 9752 :role "viewer"})
    (:project_id p)))


(defn- make-doc!
  [pid code]
  (-> (gov/command! *service* (actor 9751) pid :documents :create nil
                    {:version (ver pid) :code code :title (str "证据-" code)
                     :filename (str code ".txt") :content "测试证据内容"})
      :result :id))


(defn- cmd!
  [uid pid resource action rid body]
  (delivery/command! *service* (actor uid) pid resource action rid (assoc body :version (ver pid))))


(deftest order-match-auto-spawns-and-completes-task
  (let [pid (make-project! "BP-A06-01")
        om (:result (cmd! 9751 pid :order-matches :create nil
                          {:order_no "SO-2026-01" :customer_po "PO-88" :product_line "整线"
                           :source "sap" :owner_id 9751
                           :items [{:line_no "10" :material_code "M-1" :material_name "主机" :quantity 1 :unit "台"}
                                   {:line_no "20" :material_code "M-2" :material_name "电柜" :quantity 2 :unit "套"}]}))
        tid (:match_task_id om)]
    (is (= "open" (:status om)))
    (is (some? tid))
    (is (= "not_configured" (:erp_sync_status om)))
    (testing "全部行确认匹配后自动闭环任务"
      (let [res (:result (cmd! 9751 pid :order-matches :confirm (:id om)
                               {:matches [{:line_no "10" :matched_code "M-1" :match_status "matched"}
                                          {:line_no "20" :matched_code "M-2" :match_status "substitute"}]}))
            task ((:query-fn *service*) :planning/task {:project_id pid :task_id tid})]
        (is (= "approved" (:status res)))
        (is (= "done" (:status task)))
        (is (= 100 (:percent_complete task)))))
    (testing "空订单行返回 400"
      (is (thrown? clojure.lang.ExceptionInfo
                   (cmd! 9751 pid :order-matches :create nil
                         {:order_no "SO-BAD" :product_line "整线" :owner_id 9751 :items []}))))))


(deftest procurement-tracking-and-delayed-alert
  (let [pid (make-project! "BP-D07-01")
        past (str (.minusDays (LocalDate/now) 5))
        proc (:result (cmd! 9751 pid :procurements :create nil
                            {:code "PR-01" :title "长周期电机" :category "long_lead"
                             :supplier "西门子" :po_no "PO-100" :owner_id 9751
                             :promised_date past
                             :items [{:code "MTR-1" :name "防爆电机" :quantity 2 :unit "台"}]}))
        rm (procurement/read-model (LocalDate/now) proc)]
    (is (= true (:delayed rm)))
    (is (= 0 (:received_pct rm)))
    (testing "超量到货被 400 拒绝"
      (is (thrown? clojure.lang.ExceptionInfo
                   (cmd! 9751 pid :procurements :feedback (:id proc)
                         {:received_items [{:code "MTR-1" :received_quantity 3}]}))))
    (testing "全额到齐后转 received 且不再延期"
      (let [done (:result (cmd! 9751 pid :procurements :feedback (:id proc)
                                {:received_items [{:code "MTR-1" :received_quantity 2}]
                                 :actual_arrival_date (str (LocalDate/now)) :note "全额入库"}))
            done-rm (procurement/read-model (LocalDate/now) done)]
        (is (= "received" (:status done)))
        (is (= 100 (:received_pct done-rm)))
        (is (= false (:delayed done-rm)))))))


(deftest export-request-independent-approval
  (let [pid (make-project! "BP-E06-01")
        ev (make-doc! pid "PK-01")
        exp (:result (cmd! 9751 pid :export-requests :create nil
                           {:code "EXP-01" :title "海外出口申请" :customer_name "Global Pharma"
                            :sap_order_no "SAP-9901" :planned_factory_date "2026-12-28"
                            :equipment_detail "双行星整线 1 套" :business_units ["整线装备BU"]
                            :owner_id 9751}))]
    (cmd! 9751 pid :export-requests :submit (:id exp) {:reviewer_id 9752 :evidence_ids [ev]})
    (testing "提交人不可自批"
      (is (thrown? clojure.lang.ExceptionInfo
                   (cmd! 9751 pid :export-requests :decision (:id exp) {:decision "approved" :reason "自批"}))))
    (testing "独立审核人批准"
      (let [ok (:result (cmd! 9752 pid :export-requests :decision (:id exp)
                              {:decision "approved" :reason "包装箱明细核验通过"}))]
        (is (= "approved" (:status ok)))))))


(deftest unfreeze-updates-project-end-date-and-enforces-sod
  (let [pid (make-project! "BP-B18-01")
        ev (make-doc! pid "UF-01")
        req (:result (cmd! 9751 pid :unfreezes :create nil
                           {:code "UF-01" :title "客户延期变更" :new_end_date "2027-02-28"
                            :resume_project true :reason "客户厂房延期" :owner_id 9751}))]
    (cmd! 9751 pid :unfreezes :submit (:id req) {:reviewer_id 9752 :evidence_ids [ev]})
    (is (thrown? clojure.lang.ExceptionInfo
                 (cmd! 9751 pid :unfreezes :decision (:id req) {:decision "approved" :reason "自批"})))
    (let [ok (:result (cmd! 9752 pid :unfreezes :decision (:id req)
                            {:decision "approved" :reason "同意顺延交期"}))
          updated (pms/project *service* (actor 9751) pid)]
      (is (= "approved" (:status ok)))
      (is (= "2027-02-28" (:end_date updated))))))


(deftest handover-g7-gate-linked-to-workspace-and-blockers
  (let [pid (make-project! "BP-B14-01")]
    (gov/command! *service* (actor 9751) pid :gate-templates :from-catalog nil
                  {:version (ver pid) :gate_type "handover" :required true})
    (let [ws (delivery/workspace *service* (actor 9751) pid)]
      (is (= true (get-in ws [:handover_g7 :has_template])))
      (is (= false (get-in ws [:handover_g7 :passed])))
      (is (some #(= "项目交底 Gate (G7) 尚未批准放行" %) (:blockers ws))))))
