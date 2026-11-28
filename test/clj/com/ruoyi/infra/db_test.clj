(ns com.ruoyi.infra.db-test
  "数据库抽象层测试."
  (:require
    [clojure.string :as str]
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.infra.datasource :as ds]
    [com.ruoyi.infra.db :as db]
    [next.jdbc :as jdbc]
    [next.jdbc.result-set :as rs]))


(defn- fake-db
  "构造一个带有伪数据库元数据的 db 规格."
  ([product-name]
   {:connectable (reify java.sql.Connection
                   (getMetaData
                     [_]
                     (reify java.sql.DatabaseMetaData
                       (getDatabaseProductName [_] product-name))))})
  ([]
   {:connectable nil}))


(deftest test-detect-db-type
  (testing "数据库类型检测"
    (is (= :sqlite (db/detect-db-type (fake-db "SQLite"))))
    (is (= :sqlite (db/detect-db-type (fake-db "SQLITE 3.45"))))
    (is (= :mysql  (db/detect-db-type (fake-db "MySQL"))))
    (is (= :unknown (db/detect-db-type (fake-db "MariaDB"))))
    (is (= :unknown (db/detect-db-type (fake-db "PostgreSQL"))))
    (is (= :unknown (db/detect-db-type (fake-db ""))))
    (is (= :unknown (db/detect-db-type
                      {:connectable (reify java.sql.Connection
                                      (getMetaData
                                        [_]
                                        (throw (Exception. "no metadata"))))})))
    (is (= :unknown (db/detect-db-type (fake-db))))))


(deftest test-sqlite->mysql
  (testing "SQLite SQL 转换为 MySQL"
    (is (= "AUTO_INCREMENT" (db/sqlite->mysql "AUTOINCREMENT")))
    (is (= "BIGINT PRIMARY KEY AUTO_INCREMENT" (db/sqlite->mysql "INTEGER PRIMARY KEY")))
    (is (= "NOW()" (db/sqlite->mysql "datetime('now')")))
    (is (= "CURDATE()" (db/sqlite->mysql "date('now')")))
    (is (= "DATEDIFF(a, b)" (db/sqlite->mysql "julianday(a) - julianday(b)")))
    (is (= "GROUP_CONCAT" (db/sqlite->mysql "group_concat")))
    (is (= "DESCRIBE sys_user" (db/sqlite->mysql "PRAGMA table_info(sys_user)")))
    (is (str/includes? (db/sqlite->mysql "sqlite_master") "information_schema.tables"))
    (is (str/includes? (db/sqlite->mysql "type='table'") "table_type='BASE TABLE'"))))


(deftest test-mysql->sqlite
  (testing "MySQL SQL 转换为 SQLite"
    (is (= "AUTOINCREMENT" (db/mysql->sqlite "AUTO_INCREMENT")))
    (is (= "BIGINT PRIMARY KEY AUTOINCREMENT" (db/mysql->sqlite "BIGINT PRIMARY KEY AUTO_INCREMENT")))
    (is (= "datetime('now')" (db/mysql->sqlite "NOW()")))
    (is (= "date('now')" (db/mysql->sqlite "CURDATE()")))
    (is (= "julianday(a) - julianday(b)" (db/mysql->sqlite "DATEDIFF(a, b)")))
    (is (= "PRAGMA table_info(sys_user)" (db/mysql->sqlite "DESCRIBE sys_user")))))


(deftest test-sql-conversion-roundtrip
  (testing "SQL 转换往返测试"
    (let [sqlite-sql "datetime('now')"
          mysql-sql (db/sqlite->mysql sqlite-sql)
          back-to-sqlite (db/mysql->sqlite mysql-sql)]
      (is (= sqlite-sql back-to-sqlite)))))


(deftest test-adapt-sql
  (testing "根据数据库类型适配 SQL"
    (is (= "SELECT AUTOINCREMENT FROM t" (db/adapt-sql (fake-db "SQLite") "SELECT AUTOINCREMENT FROM t")))
    (is (= "SELECT AUTO_INCREMENT FROM t" (db/adapt-sql (fake-db "MySQL") "SELECT AUTOINCREMENT FROM t")))
    (is (= "SELECT NOW() FROM t" (db/adapt-sql (fake-db "MySQL") "SELECT datetime('now') FROM t")))
    (is (= "SELECT NOW() FROM t" (db/adapt-sql (fake-db "PostgreSQL") "SELECT NOW() FROM t"))
        "未知数据库类型原样返回")))


(deftest test-paginate-query
  (testing "分页查询适配"
    (let [calls (atom [])]
      (with-redefs [jdbc/execute! (fn [db sql-vec opts]
                                    (swap! calls conj {:db db :sql sql-vec :opts opts})
                                    [{:id 1}])]
        (let [db (fake-db "SQLite")
              result (db/paginate-query db "SELECT * FROM sys_user WHERE status = :status" {:status "0"} 2 10)]
          (is (= [{:id 1}] result))
          (is (= 1 (count @calls)))
          (let [{:keys [sql opts]} (first @calls)
                called-db (:db (first @calls))]
            (is (= (:connectable db) called-db))
            (is (= ["0"] (rest sql)))
            (is (str/starts-with? (first sql) "SELECT * FROM sys_user WHERE status = :status LIMIT 10 OFFSET 10"))
            (is (= rs/as-unqualified-kebab-maps (:builder-fn opts)))))))
    (let [calls (atom [])]
      (with-redefs [jdbc/execute! (fn [db sql-vec opts]
                                    (swap! calls conj {:db db :sql sql-vec :opts opts})
                                    [{:id 2}])]
        (let [db (fake-db "MySQL")
              result (db/paginate-query db "SELECT * FROM sys_user" {} 1 20)]
          (is (= [{:id 2}] result))
          (is (str/starts-with? (first (:sql (first @calls))) "SELECT * FROM sys_user LIMIT 20 OFFSET 0"))
          (is (= "MySQL" (-> (first @calls) :db (.getMetaData) (.getDatabaseProductName)))))))))


(deftest test-get-table-columns
  (testing "获取表列信息"
    (let [calls (atom [])]
      (with-redefs [jdbc/execute! (fn [db sql-vec opts]
                                    (swap! calls conj {:db db :sql sql-vec :opts opts})
                                    [{:name "id" :type "INTEGER" :notnull 1 :dflt_value nil :pk 1}])]
        (is (= [{:column_name "id" :data_type "INTEGER" :is_nullable "NO"
                 :column_default nil :dflt_value nil :column_comment ""
                 :character_maximum_length nil :numeric_precision nil :numeric_scale nil
                 :is_pk "YES" :pk 1}]
               (db/get-table-columns (fake-db "SQLite") "sys_user")))
        (is (= ["PRAGMA table_info(sys_user)"]
               (-> @calls first :sql)))
        (is (= rs/as-unqualified-lower-maps (-> @calls first :opts :builder-fn)))))
    (let [calls (atom [])]
      (with-redefs [jdbc/execute! (fn [db sql-vec opts]
                                    (swap! calls conj {:db db :sql sql-vec :opts opts})
                                    [{:column_name "id" :data_type "int" :is_nullable "NO"
                                      :column_default nil :column_comment ""
                                      :character_maximum_length nil :numeric_precision nil
                                      :numeric_scale nil :is_pk "YES"}])]
        (is (= [{:column_name "id" :data_type "int" :is_nullable "NO"
                 :column_default nil :column_comment ""
                 :character_maximum_length nil :numeric_precision nil
                 :numeric_scale nil :is_pk "YES"}]
               (db/get-table-columns (fake-db "MySQL") "sys_user")))
        (let [sql (first (-> @calls first :sql))]
          (is (str/starts-with? sql "SELECT c.column_name"))
          (is (str/includes? sql "information_schema.columns")))
        (is (= rs/as-unqualified-lower-maps (-> @calls first :opts :builder-fn)))))
    (testing "未知数据库类型返回空列表"
      (is (= [] (db/get-table-columns (fake-db "PostgreSQL") "sys_user"))))))


(deftest test-get-tables
  (testing "获取数据库所有表"
    (let [calls (atom [])]
      (with-redefs [jdbc/execute! (fn [db sql-vec opts]
                                    (swap! calls conj {:db db :sql sql-vec :opts opts})
                                    [{:table_name "sys_user"}])]
        (is (= [{:table_name "sys_user"}] (db/get-tables (fake-db "SQLite"))))
        (let [sql (first (-> @calls first :sql))]
          (is (str/starts-with? sql "SELECT name as table_name"))
          (is (str/includes? sql "sqlite_master"))
          (is (str/includes? sql "type='table'")))
        (is (= rs/as-unqualified-lower-maps (-> @calls first :opts :builder-fn)))))
    (let [calls (atom [])]
      (with-redefs [jdbc/execute! (fn [db sql-vec opts]
                                    (swap! calls conj {:db db :sql sql-vec :opts opts})
                                    [{:table_name "sys_user"}])]
        (is (= [{:table_name "sys_user"}] (db/get-tables (fake-db "MySQL"))))
        (let [sql (first (-> @calls first :sql))]
          (is (str/starts-with? sql "SELECT table_name, IFNULL"))
          (is (str/includes? sql "information_schema.tables"))
          (is (str/includes? sql "table_type = 'BASE TABLE'")))))
    (testing "未知数据库类型返回空列表"
      (is (= [] (db/get-tables (fake-db "PostgreSQL")))))))


(deftest test-swap-db!
  (testing "不可热切换的 DataSource 直接抛错, 不做任何副作用"
    (let [migrated (atom nil)
          swapped (atom nil)]
      (with-redefs [ds/swappable? (constantly false)
                    db/make-hikari-datasource (fn [& _] (do (reset! swapped :created) nil))
                    db/run-migrations! (fn [& args] (reset! migrated args))]
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"可热切换"
                              (db/swap-db! {:db.sql/connection :plain-ds} "jdbc:sqlite:x.db")))
        (is (nil? @migrated) "不应运行迁移")
        (is (nil? @swapped) "不应创建连接池"))))
  (testing "可切换路径: 建池 -> 迁移 -> 换代理 -> 关旧池 -> 重绑 query-fn"
    (let [conn {:proxy true}
          closed? (atom false)
          old-ds (reify java.io.Closeable (close [_] (reset! closed? true)))
          new-ds :new-pool
          migrated (atom nil)
          set-dyn (atom nil)]
      (with-redefs [ds/swappable? (constantly true)
                    db/make-hikari-datasource (fn [url opts] (reset! migrated {:url url :opts opts}) new-ds)
                    db/run-migrations! (fn [d dir] (swap! migrated assoc :ds d :dir dir))
                    ds/swap-delegate! (fn [_conn nds] (is (= new-ds nds)) old-ds)
                    db/detect-db-type (constantly "SQLite")
                    resolve (fn [sym] (case sym
                                        com.ruoyi.integrant.trace/set-dynamic! (fn [k f] (reset! set-dyn [k f]))
                                        conman.core/bind-connection-map (fn [_conn _opts & _files] {:fns {}})
                                        nil))]
        (let [r (db/swap-db! {:db.sql/connection conn} "jdbc:sqlite:new.db" {:pool-size 3})]
          (is (= {:db-type "SQLite" :jdbc-url "jdbc:sqlite:new.db" :migration-dir "migrations-sqlite"} r))
          (is (= "jdbc:sqlite:new.db" (:url @migrated)))
          (is (= {:pool-size 3} (:opts @migrated)))
          (is (= new-ds (:ds @migrated)))
          (is (= "migrations-sqlite" (:dir @migrated)))
          (is (true? @closed?) "旧连接池应被关闭")
          (is (= :db.sql/query-fn (first @set-dyn)) "应重绑 query-fn")
          (is (fn? (second @set-dyn))))))))


(deftest swap-db-closes-new-pool-when-migration-fails
  "迁移失败时新连接池必须关闭, 且不换代理不重绑 query-fn.
   否则每次失败的切换都泄漏一个连接池, 反复重试会耗尽数据库连接."
  (let [closed (atom [])
        pooled (atom nil)
        swapped (atom false)
        rebound (atom false)]
    (with-redefs [ds/swappable? (constantly true)
                  db/make-hikari-datasource
                  (fn [& _] (let [p (reify java.io.Closeable (close [_] (swap! closed conj :new-pool)))]
                              (reset! pooled p) p))
                  db/run-migrations! (fn [& _] (throw (ex-info "migration boom" {})))
                  ds/swap-delegate! (fn [_ _] (reset! swapped true) nil)
                  resolve (fn [_] (fn [& _] (reset! rebound true)))]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"migration boom"
                            (db/swap-db! {:db.sql/connection {:proxy true}} "jdbc:sqlite:new.db")))
      (is (some? @pooled) "应先建新池再迁移")
      (is (= [:new-pool] @closed) "迁移失败后必须关闭新池")
      (is (false? @swapped) "未成功迁移不得换代理")
      (is (false? @rebound) "未成功迁移不得重绑 query-fn"))))


(deftest swap-db-close-failure-does-not-mask-migration-error
  "关闭新池本身报错时, 调用方仍应看到迁移失败的原始异常, 而不是关闭异常."
  (with-redefs [ds/swappable? (constantly true)
                db/make-hikari-datasource
                (fn [& _] (reify java.io.Closeable
                            (close [_] (throw (java.io.IOException. "close boom")))))
                db/run-migrations! (fn [& _] (throw (ex-info "migration boom" {})))]
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"migration boom"
                          (db/swap-db! {:db.sql/connection {:proxy true}} "jdbc:sqlite:new.db")))))


(deftest swap-db-query-fn-resolves-after-rebind
  "换池后重绑的 query-fn 必须能查到查询; 查不到时给出明确错误.
   这是换库后所有业务查询的唯一入口, 绑错就等于换完库查不到任何数据."
  (let [set-dyn (atom nil)
        fns {:find-user {:fn (fn [& args] (into [:ok] args))}}]
    (with-redefs [ds/swappable? (constantly true)
                  db/make-hikari-datasource (fn [& _] :new-pool)
                  db/run-migrations! (fn [& _] nil)
                  ds/swap-delegate! (fn [_ _] (reify java.io.Closeable (close [_] nil)))
                  db/default-migration-dir (constantly "migrations-sqlite")
                  db/detect-db-type (constantly "SQLite")
                  resolve (fn [sym] (case sym
                                      com.ruoyi.integrant.trace/set-dynamic!
                                      (fn [k f] (reset! set-dyn [k f]))
                                      conman.core/bind-connection-map
                                      (fn [& _] {:fns fns})
                                      nil))]
      (db/swap-db! {:db.sql/connection {:proxy true}} "jdbc:sqlite:new.db")
      (let [qf (second @set-dyn)]
        (testing "两参形式按查询名取函数并传参"
          (is (= [:ok {:id 1}] (qf :find-user {:id 1}))))
        (testing "三参形式把 conn 与 opts 原样透传"
          (is (= [:ok :tx {:id 2} :opt] (qf :tx :find-user {:id 2} :opt))))
        (testing "查询不存在时报 Query not found, 而不是静默返回 nil"
          (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Query not found"
                                (qf :missing {}))))))))


(deftest make-hikari-datasource-test
  (testing "sqlite 连接池固定为 1 连接"
    (let [ds (db/make-hikari-datasource "jdbc:sqlite::memory:" {:pool-size 10})]
      (try
        (is (= 1 (.getMaximumPoolSize ^com.zaxxer.hikari.HikariDataSource ds)))
        (is (= 1 (.getMinimumIdle ^com.zaxxer.hikari.HikariDataSource ds)))
        (is (= "SELECT 1" (.getConnectionTestQuery ^com.zaxxer.hikari.HikariDataSource ds)))
        (finally (.close ^com.zaxxer.hikari.HikariDataSource ds)))))
  (testing "非 sqlite 连接池使用指定 pool-size"
    (let [ds (db/make-hikari-datasource "jdbc:h2:mem:x" {:pool-size 7})]
      (try
        (is (= 7 (.getMaximumPoolSize ^com.zaxxer.hikari.HikariDataSource ds)))
        (finally (.close ^com.zaxxer.hikari.HikariDataSource ds)))))
  (testing "缺省 pool-size 为 5"
    (let [ds (db/make-hikari-datasource "jdbc:h2:mem:y")]
      (try
        (is (= 5 (.getMaximumPoolSize ^com.zaxxer.hikari.HikariDataSource ds)))
        (finally (.close ^com.zaxxer.hikari.HikariDataSource ds))))))
