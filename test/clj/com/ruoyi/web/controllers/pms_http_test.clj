(ns com.ruoyi.web.controllers.pms-http-test
  "PMS 扩展控制器共享认证与安全HTTP响应测试."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.web.controllers.pms-http :as pms-http]))


(def ^:private internal-message "内部数据库口令泄露")


(defn- fake-svc
  "构造一个能返回固定用户的假服务, 用于驱动 actor 解析."
  []
  {:query-fn (fn [query _params]
               (case query
                 :pms/user {:user_id 7 :user_name "tester"}
                 :pms/user-roles []
                 :pms/user-perms []
                 nil))})


(defn- body-of
  [resp]
  (get-in resp [:body :data]))


(deftest invoke-success-test
  (testing "成功时返回 200 信封, 数据透传且 f 收到解析后的 actor"
    (let [seen (atom nil)
          resp (pms-http/invoke (fake-svc) {:identity {:user-id 7}}
                                (fn [svc actor]
                                  (reset! seen {:svc svc :actor actor})
                                  {:ok true}))]
      (is (= 200 (:status resp)))
      (is (= 200 (get-in resp [:body :code])))
      (is (= {:ok true} (body-of resp)))
      (is (= "tester" (get-in @seen [:actor :user_name]))))))


(deftest invoke-pms-error-passthrough-test
  (testing "可预期业务异常按 :status 透传, 不吞成 500"
    (let [resp (pms-http/invoke (fake-svc) {:identity {:user-id 7}}
                                (fn [_svc _actor]
                                  (throw (ex-info "没有权限" {:status 403 :pms-error true}))))]
      (is (= 403 (:status resp)))
      (is (= 403 (get-in resp [:body :code])))
      (is (= "没有权限" (get-in resp [:body :msg]))))))


(deftest invoke-unauthorized-test
  (testing "身份缺失时 actor 抛 401 并安全透传"
    (let [resp (pms-http/invoke (fake-svc) {:identity {}}
                                (fn [_svc _actor] {:ok true}))]
      (is (= 401 (:status resp)))
      (is (= "请先登录" (get-in resp [:body :msg]))))))


(deftest invoke-plain-exception-test
  (testing "未知异常返回 500 且不泄露内部消息"
    (let [resp (pms-http/invoke (fake-svc) {:identity {:user-id 7}}
                                (fn [_svc _actor]
                                  (throw (RuntimeException. internal-message))))]
      (is (= 500 (:status resp)))
      (is (= "服务暂时不可用,请稍后重试" (get-in resp [:body :msg])))
      (is (not (clojure.string/includes? (pr-str resp) internal-message))))))


(deftest invoke-non-pms-ex-info-test
  (testing "不带 pms-error 标记的 ExceptionInfo 也按 500 处理且不泄露消息"
    (let [resp (pms-http/invoke (fake-svc) {:identity {:user-id 7}}
                                (fn [_svc _actor]
                                  (throw (ex-info internal-message {:status 404}))))]
      (is (= 500 (:status resp)))
      (is (= "服务暂时不可用,请稍后重试" (get-in resp [:body :msg])))
      (is (not (clojure.string/includes? (pr-str resp) internal-message))))))