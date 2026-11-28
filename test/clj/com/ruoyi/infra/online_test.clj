(ns com.ruoyi.infra.online-test
  "在线会话与令牌撤销测试 (模拟 query-fn)."
  (:require
    [buddy.sign.jwt]
    [clojure.test :refer [deftest is testing use-fixtures]]
    [com.ruoyi.infra.online :as online]
    [com.ruoyi.infra.security :as security]))


(defn- make-mock-query-fn
  "返回 [query-fn calls-atom store-atom]; store 模拟 sys_token_revoke 表."
  [& {:keys [list-return count-return update-return]
      :or {list-return [] count-return {:total 0} update-return 1}}]
  (let [calls (atom [])
        store (atom {})]
    [(fn [q params]
       (swap! calls conj [q params])
       (case q
         :create-online-user! 1
         :update-online-user! update-return
         :delete-online-user! 1
         :delete-online-users-by-name! 1
         :list-online-users list-return
         :count-online-users count-return
         :insert-token-revoke! (do (swap! store assoc (:revoke_key params) params) 1)
         :delete-token-revoke! (do (swap! store dissoc (:revoke_key params)) 1)
         :delete-expired-token-revokes! (do (swap! store #(into {} (remove (fn [[_ v]] (< (:expires_at v) (:now params)))) %)) 1)
         :list-token-revokes (vec (vals @store))
         nil))
     calls
     store]))


(use-fixtures :each
  (fn [f]
    (with-redefs [online/cleanup-executor (delay nil)]
      (online/set-query-fn! nil)
      (f)
      (online/set-query-fn! nil))))


(defn- calls-of
  [calls k]
  (filter #(= k (first %)) @calls))


(deftest valid-claims-and-legacy-tokens
  (testing "未注入 query-fn 时不做撤销检查, 有效令牌返回声明"
    (let [token (security/generate-token 7 "u7" [2])
          claims (online/valid-claims token)]
      (is (= 7 (:user-id claims)))
      (is (string? (:jti claims)))))
  (testing "无效或缺少会话编号的令牌无效"
    (is (nil? (online/valid-claims nil)))
    (is (nil? (online/valid-claims "not-a-token")))
    (is (nil? (online/valid-claims (buddy.sign.jwt/sign {:user-id 1 :exp (+ (quot (System/currentTimeMillis) 1000) 60)}
                                                        security/secret-key {:alg :hs256}))))))


(deftest register-uses-session-id-not-token
  (let [[q calls] (make-mock-query-fn)
        token (security/generate-token 1 "admin" [1])]
    (online/set-query-fn! q)
    (online/register! token "admin" "10.0.0.1")
    (let [[_ params] (first (calls-of calls :create-online-user!))]
      (is (= (:jti (security/parse-token token)) (:session_id params)))
      (is (not= token (:session_id params)))
      (is (= "admin" (:login_name params)))
      (is (= "10.0.0.1" (:ipaddr params))))))


(deftest register-swallows-failures-and-ignores-bad-tokens
  (testing "无效令牌不登记任何在线会话"
    (let [[q calls] (make-mock-query-fn)]
      (online/set-query-fn! q)
      (online/register! "not-a-token" "admin" "10.0.0.1")
      (is (empty? (calls-of calls :create-online-user!))
          "解析失败的令牌不得写入在线表")))
  (testing "写在线表失败只记日志, 不抛出"
    (let [calls (atom [])
          q (fn [name _]
              (swap! calls conj name)
              (if (= :create-online-user! name)
                (throw (java.sql.SQLException. "online table is down"))
                1))]
      (online/set-query-fn! q)
      (let [token (security/generate-token 1 "admin" [1])]
        ;; 登录主流程不能因为在线登记失败而失败
        (is (nil? (online/register! token "admin" "10.0.0.1")))
        (is (some #{:create-online-user!} @calls) "确实尝试过写入")))))


(deftest logout-and-force-logout-revoke-persistently
  (let [[q calls store] (make-mock-query-fn)
        token (security/generate-token 1 "admin" [1])
        other (security/generate-token 1 "admin" [1])
        jti (:jti (security/parse-token other))]
    (online/set-query-fn! q)
    (testing "退出撤销当前会话"
      (online/unregister! token)
      (is (nil? (online/valid-claims token)))
      (is (some? (online/valid-claims other)))
      (is (seq (calls-of calls :delete-online-user!))))
    (testing "强退按会话编号撤销, 并写入持久化存储"
      (online/force-logout! jti)
      (is (nil? (online/valid-claims other)))
      (is (contains? @store (str "jti:" jti))))
    (testing "重新加载 (模拟重启) 后撤销仍然有效"
      (online/set-query-fn! q)
      (is (nil? (online/valid-claims token)))
      (is (nil? (online/valid-claims other))))))


(deftest revoke-user-invalidates-earlier-tokens-only
  (let [[q calls] (make-mock-query-fn)
        before (security/generate-token 5 "u5" [2])]
    (online/set-query-fn! q)
    (Thread/sleep 5)
    (online/revoke-user! 5 "u5")
    (Thread/sleep 5)
    (let [after (security/generate-token 5 "u5" [2])]
      (is (nil? (online/valid-claims before)))
      (is (some? (online/valid-claims after)))
      (is (some? (online/valid-claims (security/generate-token 6 "u6" [2]))) "其他用户不受影响")
      (is (= [{:login_name "u5"}] (map second (calls-of calls :delete-online-users-by-name!)))))))


(deftest heartbeat-is-throttled-and-recreates-cleaned-session
  (let [[q calls] (make-mock-query-fn :update-return 0)
        claims (security/parse-token (security/generate-token 3 "u3" [2]))]
    (online/set-query-fn! q)
    (online/heartbeat! claims)
    (online/heartbeat! claims)
    (is (= 1 (count (calls-of calls :update-online-user!))) "60 秒内只写一次")
    (is (= 1 (count (calls-of calls :create-online-user!))) "记录已被清理时重新登记")))


(deftest list-online-exposes-session-id-only
  (let [[q] (make-mock-query-fn :list-return [{:session_id "abc" :login_name "admin" :ipaddr "1.1.1.1"
                                               :start_timestamp 1 :last_access_time 2}]
                                :count-return {:total 1})]
    (online/set-query-fn! q)
    (let [{:keys [rows total]} (online/list-online :page-num 1 :page-size 10)]
      (is (= 1 total))
      (is (= "abc" (:token-id (first rows))))
      (is (not (contains? (first rows) :token))))))


(deftest cleanup-removes-idle-sessions
  (let [now (System/currentTimeMillis)
        [q calls] (make-mock-query-fn :list-return [{:session_id "old" :last_access_time (- now (* 31 60 1000))}
                                                    {:session_id "new" :last_access_time now}])]
    (online/set-query-fn! q)
    (online/cleanup-expired-sessions!)
    (is (= [{:session_id "old"}] (map second (calls-of calls :delete-online-user!))))))


;; ── 异常分支: 单个会话删除失败/撤销记录清理失败都不影响整体清理 ──────

(defn- failing-query-fn
  "指定查询名抛异常, 其余走 make-mock-query-fn 的默认行为."
  [failing-kinds & {:keys [list-return] :or {list-return []}}]
  (let [calls (atom [])]
    [(fn [q params]
       (swap! calls conj [q params])
       (when (contains? failing-kinds q)
         (throw (ex-info "db down" {:q q})))
       (case q
         :list-online-users list-return
         :list-token-revokes []
         1))
     calls]))

(deftest cleanup-survives-per-session-and-revoke-failures
  (let [now (System/currentTimeMillis)
        [q calls] (failing-query-fn #{:delete-online-user! :delete-expired-token-revokes!}
                                     :list-return [{:session_id "old1" :last_access_time (- now (* 31 60 1000))}
                                                   {:session_id "old2" :last_access_time (- now (* 31 60 1000))}])]
    (testing "单条会话删除失败不中断, 其余会话仍逐条尝试"
      (online/set-query-fn! q)
      ;; set-query-fn! 内部会 load-revocations!, 先清空以免混入后续计数
      (reset! calls [])
      (is (nil? (online/cleanup-expired-sessions!)))
      (is (= ["old1" "old2"] (map (comp :session_id second) (calls-of calls :delete-online-user!)))))
    (testing "撤销记录清理失败同样被吞掉"
      (is (= 1 (count (calls-of calls :delete-expired-token-revokes!)))))))

(deftest cleanup-filters-by-last-access-time
  (let [now (System/currentTimeMillis)
        [q calls] (make-mock-query-fn :list-return [{:session_id "old" :last_access_time (- now (* 999 60 1000))}
                                                    {:session_id "fresh" :last_access_time now}
                                                    {:session_id "missing" }])]
    (online/set-query-fn! q)
    (online/cleanup-expired-sessions!)
    (is (= [{:session_id "old"} {:session_id "missing"}]
           (map second (calls-of calls :delete-online-user!)))
        "从未访问过的记录按 0 处理, 视为过期")))

(deftest revoke-user-handles-missing-name-and-delete-failure
  (testing "无 user-id 时什么也不做"
    (let [[q calls] (make-mock-query-fn)]
      (online/set-query-fn! q)
      (is (nil? (online/revoke-user! nil "u9")))
      (is (empty? (calls-of calls :delete-online-users-by-name!)))))
  (testing "无 user-name 时只撤销令牌, 不删在线记录"
    (let [[q calls] (make-mock-query-fn)]
      (online/set-query-fn! q)
      (is (nil? (online/revoke-user! 9 nil)))
      (is (empty? (calls-of calls :delete-online-users-by-name!)))))
  (testing "删除在线记录失败不影响撤销结果"
    (let [[q _] (failing-query-fn #{:delete-online-users-by-name!})]
      (online/set-query-fn! q)
      (let [before (security/generate-token 9 "u9" [2])]
        (online/revoke-user! 9 "u9")
        (is (nil? (online/valid-claims before)) "令牌仍被撤销")))))
