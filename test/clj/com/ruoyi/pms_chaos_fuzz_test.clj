(ns com.ruoyi.pms-chaos-fuzz-test
  "深度随机与对抗测试套件: 边界/XSS/SQLi fuzzing, 跨项目 IDOR 隔离, RBAC 与提审分离, 状态机/乐观锁/DAG 防环, Group A/B 边界."
  (:require
    [clojure.test :refer [deftest is testing use-fixtures]]
    [com.ruoyi.domain.pms.finance :as finance]
    [com.ruoyi.domain.pms.governance :as gov]
    [com.ruoyi.domain.pms.lifecycle :as lifecycle]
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
      Files)
    (java.util
      Random)))


(def ^:dynamic *svc* nil)


(defn- query-fn
  [db]
  (let [qs (:fns (apply conman/bind-connection-map db {} queries/filenames))]
    (fn
      ([n p] ((get-in qs [n :fn]) p))
      ([tx n p] ((get-in qs [n :fn]) tx p)))))


(defn- seed!
  [db]
  (jdbc/execute! db ["INSERT INTO sys_role(role_id,role_name,role_key,role_sort,status,del_flag) VALUES (9800,'Chaos Admin','pms-chaos-admin',70,'0','0')"])
  (jdbc/execute! db ["INSERT INTO sys_role_menu(role_id,menu_id) SELECT 9800,menu_id FROM sys_menu WHERE perms LIKE 'pms:%'"])
  (jdbc/execute! db ["INSERT INTO sys_role(role_id,role_name,role_key,role_sort,status,del_flag) VALUES (9801,'Chaos Viewer','pms-chaos-viewer',71,'0','0')"])
  (jdbc/execute! db ["INSERT INTO sys_role_menu(role_id,menu_id) SELECT 9801,menu_id FROM sys_menu WHERE perms IN ('pms:project:list','pms:project:query')"])
  (jdbc/execute! db ["INSERT INTO sys_role(role_id,role_name,role_key,role_sort,status,del_flag) VALUES (9802,'Chaos Outsider','pms-chaos-outsider',72,'0','0')"])
  (jdbc/execute! db ["INSERT INTO sys_role_menu(role_id,menu_id) SELECT 9802,menu_id FROM sys_menu WHERE perms IN ('pms:project:list','pms:project:query','pms:project:edit')"])
  (doseq [[id r] [[9811 9800] [9812 9801] [9813 9802] [9814 9800]]]
    (jdbc/execute! db ["INSERT INTO sys_user(user_id,dept_id,user_name,nick_name,status,del_flag) VALUES (?,1,?,?,'0','0')"
                       id (str "chaos-" id) (str "混沌测试" id)])
    (jdbc/execute! db ["INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)" id r])))


(defn- fixture
  [f]
  (let [file (Files/createTempFile "pms-chaos-test-" ".db" (make-array java.nio.file.attribute.FileAttribute 0))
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


(defn- pms-err-status
  "执行操作, 若抛出业务异常 (:pms-error) 返回其 HTTP 状态码; 否则返回 :ok. 非预期异常直接抛出 (视为 500 bug)."
  [f]
  (try
    (f)
    :ok
    (catch clojure.lang.ExceptionInfo e
      (if (:pms-error (ex-data e))
        (:status (ex-data e))
        (throw e)))))


(defn- mk-proj!
  [pm no name-str]
  (pms/create-project! *svc* pm
                       {:project_no no
                        :name name-str
                        :project_type "line"
                        :manager_id (:user_id pm)
                        :dept_id 1
                        :start_date "2027-01-04"
                        :end_date "2027-06-30"}))


(deftest fuzz-adversarial-inputs-no-500-test
  (let [pm (actor 9811)
        proj (mk-proj! pm "FZ-BASE-01" "基准项目")
        pid (:project_id proj)
        rng (Random. 20261225)
        nasty-strings ["" "   " "<script>alert(1)</script>" "'; DROP TABLE pms_project; --"
                       (apply str (repeat 6000 "超")) "null" "NaN" "undefined" "../etc/passwd"
                       "a\nb\rc\t0" "🚀🎉🔥"]
        pick (fn [xs] (nth xs (.nextInt rng (count xs))))]
    (testing "随机恶意/越界输入创建项目不会触发 500/NPE"
      (dotimes [i 15]
        (let [st (pms-err-status
                   #(pms/create-project! *svc* pm
                                         {:project_no (if (zero? (mod i 3)) (pick nasty-strings) (str "FZ-P-" i))
                                          :name (pick nasty-strings)
                                          :project_type (pick ["line" "equipment" "invalid" "" nil])
                                          :manager_id 9811
                                          :dept_id 1
                                          :start_date (pick ["2027-06-01" "2027-01-01" "not-a-date" "" nil])
                                          :end_date (pick ["2027-01-01" "2027-12-31" "bad-date" nil])
                                          :procurement_cycle_days (pick [-10 0 999999 "abc" nil])}))]
          (is (or (= :ok st) (<= 400 st 499)) (str "project fuzz #" i " returned " st)))))
    (testing "随机恶意输入批量建任务 / batch-action 不触发 500"
      (dotimes [i 12]
        (let [p (pms/project *svc* pm pid)
              st (pms-err-status
                   #(builder/batch-action-tasks! *svc* pm pid
                                                 {:version (:version p)
                                                  :action (pick ["pause" "resume" "cancel" "reassign" "delete_all" "" nil])
                                                  :task_ids (pick [[] ["no-such-task"] [(pick nasty-strings)]])
                                                  :reason (pick nasty-strings)
                                                  :owner_id (pick [9811 999999 -1 "abc" nil])}))]
          (is (<= 400 st 499) (str "batch-action fuzz #" i " returned " st))))
      (dotimes [i 8]
        (let [p (pms/project *svc* pm pid)
              st (pms-err-status
                   #(builder/batch-create-plan! *svc* pm pid
                                                {:version (:version p)
                                                 :tasks (pick [[] "not-vec" [{:wbs_code (pick nasty-strings)
                                                                              :name (pick nasty-strings)
                                                                              :task_type (pick ["task" "summary" "milestone" "bogus"])
                                                                              :duration_days (pick [-5 0 99999 "xyz"])}]])
                                                 :dependencies (pick [[] "bad-deps"])}))]
          (is (or (= :ok st) (<= 400 st 499)) (str "batch-create fuzz #" i " returned " st)))))))


(deftest idor-cross-project-isolation-test
  (let [pmA (actor 9811)
        pmB (actor 9814)
        outsider (actor 9813)
        projA (mk-proj! pmA "IDOR-A" "隔离项目A")
        projB (mk-proj! pmB "IDOR-B" "隔离项目B")
        pidA (:project_id projA)
        pidB (:project_id projB)
        taskB (get-in (planning/create-task! *svc* pmB pidB
                                             {:version (:version projB) :wbs_code "B1" :name "B机密任务"
                                              :task_type "task" :duration_days 5 :owner_id 9814})
                      [:result :task_id])
        docB (get-in (gov/command! *svc* pmB pidB :documents :create nil
                                   {:version (:version (pms/project *svc* pmB pidB))
                                    :code "B-SEC-01" :title "B项目机密图纸" :filename "b.txt"
                                    :content "TOP SECRET B" :classification "confidential"})
                     [:result :id])
        docA (get-in (gov/command! *svc* pmA pidA :documents :create nil
                                   {:version (:version (pms/project *svc* pmA pidA))
                                    :code "A-PUB-01" :title "A项目公开说明" :filename "a.txt"
                                    :content "PUBLIC A" :classification "public"})
                     [:result :id])]
    (testing "batch-action 传入其他项目 task_id 必须拒绝且不得修改 B 项目任务"
      (let [pA (pms/project *svc* pmA pidA)
            st (pms-err-status
                 #(builder/batch-action-tasks! *svc* pmA pidA
                                               {:version (:version pA) :action "pause" :task_ids [taskB]}))]
        (is (= 404 st))
        (let [tb (first (:tasks (planning/read-plan *svc* pmB pidB)))]
          (is (not= "paused" (:status tb))))))
    (testing "documents/batch-download 边界与跨项目 IDOR 隔离 (使用真实字段 :record_ids)"
      (is (contains? #{400 403 404} (pms-err-status #(gov/document-batch *svc* pmA pidA {:record_ids [docA docB]}))))
      (is (contains? #{400 404} (pms-err-status #(gov/document-batch *svc* pmA pidA {:record_ids []}))))
      (is (contains? #{400 404} (pms-err-status #(gov/document-batch *svc* pmA pidA {:record_ids ["../etc/passwd"]}))))
      (is (= 400 (pms-err-status #(gov/document-batch *svc* pmA pidA {:document_ids [docA]})))
          "非法字段 :document_ids 必须被拒绝")
      (let [viewer (actor 9812)
            _ (pms/set-member! *svc* pmB pidB {:user_id 9812 :role "viewer"})]
        (is (contains? #{403 404} (pms-err-status #(gov/document-batch *svc* viewer pidB {:record_ids [docB]})))
            "无密级权限成员不得通过 batch-download 读取机密文档")))
    (testing "planning/clone 传入无权限访问的源项目必须拒绝"
      (let [projC (mk-proj! pmA "IDOR-C" "越权测试C")
            _ (pms/set-member! *svc* pmA (:project_id projC) {:user_id 9813 :role "editor"})
            st (pms-err-status
                 #(builder/clone-plan! *svc* outsider (:project_id projC)
                                       {:version (:version (pms/project *svc* outsider (:project_id projC))) :source_project_id pidB}))]
        (is (contains? #{403 404} st) (str "expected 403/404, got " st))))))


(deftest rbac-and-state-machine-chaos-test
  (let [pm (actor 9811)
        viewer (actor 9812)
        proj (mk-proj! pm "SM-01" "状态机与权限混沌项目")
        pid (:project_id proj)
        _ (pms/set-member! *svc* pm pid {:user_id 9812 :role "viewer"})
        t1 (get-in (planning/create-task! *svc* pm pid
                                          {:version (:version (pms/project *svc* pm pid))
                                           :wbs_code "S1" :name "核心任务" :task_type "task" :duration_days 5 :owner_id 9811})
                   [:result :task_id])]
    (testing "只读成员执行写操作一律 403"
      (let [p (pms/project *svc* viewer pid)]
        (is (= 403 (pms-err-status #(builder/batch-action-tasks! *svc* viewer pid {:version (:version p) :action "pause" :task_ids [t1]}))))
        (is (= 403 (pms-err-status #(builder/save-as-template! *svc* viewer pid {:code "HACK-TPL" :title "Hack"}))))
        (is (= 403 (pms-err-status #(pms/set-member! *svc* viewer pid {:user_id 9813 :role "editor"}))))
        (is (= 403 (pms-err-status #(lifecycle/transition! *svc* viewer pid {:version (:version p) :status "initiated"}))))
        (is (= 403 (pms-err-status #(finance/overview *svc* viewer pid))))))
    (testing "非法状态跳转一律 409"
      (doseq [target ["planning" "execution" "closing" "closed" "paused" "bogus"]]
        (let [p (pms/project *svc* pm pid)
              st (pms-err-status #(lifecycle/transition! *svc* pm pid {:version (:version p) :status target :reason "chaos"}))]
          (is (contains? #{400 409} st) (str "illegal draft->" target " got " st)))))
    (testing "乐观锁陈旧版本返回 409 (version=0 返回 400, 陈旧正整数返回 409)"
      (is (= 400 (pms-err-status #(builder/batch-action-tasks! *svc* pm pid {:version 0 :action "pause" :task_ids [t1]}))))
      (is (= 409 (pms-err-status #(builder/batch-action-tasks! *svc* pm pid {:version 1 :action "pause" :task_ids [t1]})))))
    (testing "并发乐观锁竞争: 双线程同 version 恰好 1 成功 1 个 409"
      (let [cur-v (:version (pms/project *svc* pm pid))
            f1 (future (pms-err-status #(builder/batch-action-tasks! *svc* pm pid {:version cur-v :action "pause" :task_ids [t1]})))
            f2 (future (pms-err-status #(builder/batch-action-tasks! *svc* pm pid {:version cur-v :action "cancel" :task_ids [t1]})))
            results (sort-by str [@f1 @f2])]
        (is (= [409 :ok] results) (str "expected [409 :ok], got " results))))
    (testing "batch-create 循环依赖 / 自引用父项 / 缺父项原子回滚"
      (let [p (pms/project *svc* pm pid)
            before (count (:tasks (planning/read-plan *svc* pm pid)))
            st-cyc (pms-err-status
                     #(builder/batch-create-plan! *svc* pm pid
                                                  {:version (:version p)
                                                   :tasks [{:wbs_code "C1" :name "A" :task_type "task" :duration_days 2}
                                                           {:wbs_code "C2" :name "B" :task_type "task" :duration_days 2}]
                                                   :dependencies [{:predecessor_code "C1" :successor_code "C2"}
                                                                  {:predecessor_code "C2" :successor_code "C1"}]}))
            st-self (pms-err-status
                      #(builder/batch-create-plan! *svc* pm pid
                                                   {:version (:version (pms/project *svc* pm pid))
                                                    :tasks [{:wbs_code "SELF" :name "Self" :parent_code "SELF" :task_type "summary"}]}))
            st-miss (pms-err-status
                      #(builder/batch-create-plan! *svc* pm pid
                                                   {:version (:version (pms/project *svc* pm pid))
                                                    :tasks [{:wbs_code "ORPHAN" :name "Orphan" :parent_code "NOPE" :task_type "task"}]}))
            after (count (:tasks (planning/read-plan *svc* pm pid)))]
        (is (= 409 st-cyc))
        (is (= 409 st-self))
        (is (= 400 st-miss))
        (is (= before after) "failed batch must roll back atomically")))))


(deftest group-ab-edge-cases-test
  (let [pm (actor 9811)
        empty-proj (mk-proj! pm "EDGE-EMPTY" "零数据空项目")
        eid (:project_id empty-proj)]
    (testing "零任务/零成员/零风险空项目 overview 与 portfolio 不崩溃且无 NaN/nil"
      (let [ov (portfolio/project-overview *svc* pm eid)]
        (is (= eid (get-in ov [:project :project_id])))
        (is (number? (get-in ov [:summary :total])))
        (is (= 0 (get-in ov [:summary :total]))))
      (let [pf (portfolio/portfolio *svc* pm)
            card (first (filter #(= eid (:project_id %)) (:projects pf)))]
        (is (some? card))
        (is (= 0 (:tasks_pending card)))
        (is (= 0 (:risks_high card)))))
    (testing "clone-plan 自克隆/空源/不存在源边界"
      (let [p (pms/project *svc* pm eid)]
        (is (= 400 (pms-err-status #(builder/clone-plan! *svc* pm eid {:version (:version p) :source_project_id eid}))))
        (is (= 404 (pms-err-status #(builder/clone-plan! *svc* pm eid {:version (:version p) :source_project_id "no-such-id"}))))))
    (testing "空项目 save-as-template 及重复编码处理"
      (let [st1 (pms-err-status #(builder/save-as-template! *svc* pm eid {:code "EMPTY-TPL" :title "空项目模板" :publish false}))
            st2 (pms-err-status #(builder/save-as-template! *svc* pm eid {:code "EMPTY-TPL" :title "重复编码" :publish false}))]
        (is (or (= :ok st1) (<= 400 st1 499)) (str "empty save-as-template returned " st1))
        (when (= :ok st1)
          (is (<= 400 st2 499) (str "duplicate code should return 4xx, got " st2)))))))