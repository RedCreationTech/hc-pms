(ns com.ruoyi.web.controllers.monitor-test
  "系统监控控制器测试."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.web.controllers.monitor :as monitor]
    [integrant.core :as ig]))


(defn- stub-query-fn
  "按 query id 返回固定结果, 其余返回 nil."
  [by-id]
  (fn [id _params]
    (get by-id id)))


(defn- body-data
  [response]
  (:data (:body response)))


(deftest sanitize-value-test
  (testing "标量原样返回"
    (is (nil? (#'monitor/sanitize-value nil)))
    (is (= 42 (#'monitor/sanitize-value 42)))
    (is (= "hi" (#'monitor/sanitize-value "hi"))))
  (testing "ig/ref 转成可序列化的 map"
    (is (= {:__ig_ref true :key ":foo/bar"}
           (#'monitor/sanitize-value (ig/ref :foo/bar)))))
  (testing "嵌套 map 递归处理"
    (is (= {:a 1 :b {:c 2}}
           (#'monitor/sanitize-value {:a 1 :b {:c 2}})))
    (is (= {:db {:__ig_ref true :key ":db/sql"}}
           (#'monitor/sanitize-value {:db (ig/ref :db/sql)}))))
  (testing "vector 递归处理"
    (is (= [1 {:x 2}]
           (#'monitor/sanitize-value [1 {:x 2}]))))
  (testing "set 递归处理"
    (is (= #{:a :b}
           (#'monitor/sanitize-value #{:a :b})))))


(deftest summarize-system-value-test
  (testing "map 摘要返回 kind 与 keys"
    (let [res (#'monitor/summarize-system-value {:a 1 :b 2})]
      (is (= "map" (:kind res)))
      (is (= #{"a" "b"} (set (:keys res))))))
  (testing "sequential 摘要返回 count"
    (let [res (#'monitor/summarize-system-value [1 2 3])]
      (is (= "seq" (:kind res)))
      (is (= 3 (:count res)))))
  (testing "函数摘要"
    (let [res (#'monitor/summarize-system-value identity)]
      (is (= "function" (:kind res)))
      (is (= "function" (:type res)))))
  (testing "普通对象摘要带 str 值"
    (let [res (#'monitor/summarize-system-value 42)]
      (is (= "object" (:kind res)))
      (is (= "42" (:value res)))))
  (testing "nil 落到 object 分支"
    (let [res (#'monitor/summarize-system-value nil)]
      (is (= "object" (:kind res)))
      (is (= "" (:value res))))))


(deftest sanitize-key-test
  (testing "keyword 去冒号"
    (is (= "db/sql" (#'monitor/sanitize-key :db/sql))))
  (testing "字符串原样"
    (is (= "abc" (#'monitor/sanitize-key "abc")))))


(deftest format-trace-log-test
  (testing "含 :error 标记为 error"
    (is (= "error" (:type (#'monitor/format-trace-log 0 {:error "boom" :time 1})))))
  (testing "含 :result 标记为 return"
    (is (= "return" (:type (#'monitor/format-trace-log 0 {:result 42 :time 2})))))
  (testing "普通调用标记为 call"
    (is (= "call" (:type (#'monitor/format-trace-log 0 {:time 3})))))
  (testing "id 由 time 与 idx 拼成"
    (is (= "5-2" (:id (#'monitor/format-trace-log 2 {:time 5})))))
  (testing "error 优先于 result"
    (is (= "error" (:type (#'monitor/format-trace-log 0 {:error "e" :result 1}))))))

(deftest format-trace-logs-test
  (testing "按 order 顺序返回并带下标 id"
    (is (= [{:type "error" :id "1-0"}
            {:type "call" :id "2-1"}]
           (mapv (fn [m] (select-keys m [:type :id]))
                 (#'monitor/format-trace-logs [{:time 1 :error "e"} {:time 2}]))))))


(deftest dashboard-stats-test
  (let [query-fn (stub-query-fn {:count-users {:total 12}
                                 :count-online-users {:total 3}
                                 :count-oper-logs {:total 99}
                                 :list-jobs [{:status "0"} {:status "0"} {:status "1"}]
                                 :list-oper-logs [{:title "登录" :oper_name "admin"
                                                   :oper_time "2026-01-01" :business_type "1"}]})]
    (testing "拥有全部权限时返回最近操作与系统信息"
      (let [data (body-data (monitor/dashboard-stats
                              {:query-fn query-fn}
                              {:actor {:admin? true}}))]
        (is (= 12 (:userCount data)))
        (is (= 3 (:onlineCount data)))
        (is (= 99 (:operLogCount data)))
        (is (= 3 (:jobTotal data)))
        (is (= 2 (:jobRunning data)))
        (is (= [{:title "登录" :oper_name "admin"
                 :oper_time "2026-01-01" :business_type "1"}]
               (:recentOps data)))
        (is (map? (:server data)))))
    (testing "无权限时最近操作为空, 系统信息为 nil"
      (let [data (body-data (monitor/dashboard-stats
                              {:query-fn query-fn}
                              {:actor {:permissions #{}}}))]
        (is (= [] (:recentOps data)))
        (is (nil? (:server data))))))
  (testing "query-fn 返回 nil 时计数回退为 0"
    (let [query-fn (stub-query-fn {})
          data (body-data (monitor/dashboard-stats
                            {:query-fn query-fn}
                            {:actor {:permissions #{}}}))]
      (is (= 0 (:userCount data)))
      (is (= 0 (:onlineCount data)))
      (is (= 0 (:operLogCount data)))
      (is (= 0 (:jobTotal data)))
      (is (= 0 (:jobRunning data))))))


(deftest datasource-info-test
  (testing "非 Hikari 数据源返回 unknown 占位"
    (let [data (body-data (monitor/datasource-info {:datasource nil} {}))]
      (is (= "unknown" (:db_name data)))
      (is (= "unknown" (:db_version data)))
      (is (= 0 (:active_connections data)))))
  (testing "非 Hikari 对象同样走占位分支"
    (let [data (body-data (monitor/datasource-info {:datasource (Object.)} {}))]
      (is (= "unknown" (:db_name data))))))


(deftest datasource-info-hikari-test
  (let [pool (reify com.zaxxer.hikari.HikariPoolMXBean
               (getActiveConnections [_] 3)
               (getIdleConnections [_] 4)
               (getTotalConnections [_] 7)
               (getThreadsAwaitingConnection [_] 0))
        ds (proxy [com.zaxxer.hikari.HikariDataSource] []
             (getHikariPoolMXBean [] pool)
             (getJdbcUrl [] "jdbc:sqlite:/tmp/x.db")
             (getMaximumPoolSize [] 7)
             (getMinimumIdle [] 2)
             (getConnectionTimeout [] 30000)
             (getIdleTimeout [] 600000)
             (getMaxLifetime [] 1800000))]
    (testing "Hikari 数据源返回池配置摘要"
      (let [data (body-data (monitor/datasource-info {:datasource ds} {}))]
        (is (= "sqlite:/tmp/x.db" (:db_name data)))
        (is (= "SQLite" (:db_version data)))
        (is (= 7 (:max_connections data)))
        (is (= 2 (:min_idle data)))
        (is (= 3 (:active_connections data)))
        (is (= 4 (:idle_connections data)))
        (is (= 7 (:total_connections data)))
        (is (= 0 (:threads_awaiting_connection data)))
        (is (= 30000 (:connection_timeout data)))
        (is (= 600000 (:idle_timeout data)))
        (is (= 1800000 (:max_lifetime data))))))
  (testing "非 Hikari 对象返回 unknown 占位"
    (let [data (body-data (monitor/datasource-info {:datasource "not-a-datasource"} {}))]
      (is (= "unknown" (:db_name data))))))
