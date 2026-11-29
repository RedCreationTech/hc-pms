(ns com.ruoyi.web.controllers.business.leave-test
  "请假控制器: 请求映射, 404 与业务异常状态透传."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.domain.business.leave :as leave]
    [com.ruoyi.web.controllers.business.leave :as controller]))


(def ^:private request
  {:identity {:user-id 7 :user-name "zhang"}
   :path-params {:id "12"}
   :body-params {:days 3 :reason "休息"}})


(defn- =>var
  [sym]
  (or (ns-resolve (symbol (namespace sym)) (symbol (name sym)))
      (throw (ex-info (str "unresolved " sym) {}))))


(defn- with-domain
  [sym impl f]
  (with-redefs-fn (hash-map (=>var sym) impl) f))


(deftest leave-get-test
  (testing "存在时返回单据"
    (let [resp (with-domain 'com.ruoyi.domain.business.leave/leave-get
                            (fn [_ id] {:leave_id id})
                            #(controller/get-leave {:leave-service nil} request))]
      (is (= 200 (:status resp)))
      (is (= {:leave_id 12} (:data (:body resp))))))
  (testing "不存在时返回 404"
    (let [resp (with-domain 'com.ruoyi.domain.business.leave/leave-get
                            (fn [_ _] nil)
                            #(controller/get-leave {:leave-service nil} request))]
      (is (= 404 (:code (:body resp))))
      (is (= "请假单不存在" (:msg (:body resp)))))))


(deftest start-leave-test
  (testing "透传用户标识, 用户名, 天数与事由"
    (let [seen (atom nil)
          resp (with-domain 'com.ruoyi.domain.business.leave/leave-start!
                            (fn [_ & args] (reset! seen args) :started)
                            #(controller/start-leave {:leave-service nil} request))]
      (is (= 200 (:status resp)))
      (is (= [7 "zhang" 3 "休息"] (vec @seen))))))
