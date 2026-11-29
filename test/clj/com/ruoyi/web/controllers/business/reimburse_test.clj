(ns com.ruoyi.web.controllers.business.reimburse-test
  "报销控制器: 请求映射, 404 与业务异常状态透传."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.web.controllers.business.reimburse :as controller]))


(def ^:private request
  {:identity {:user-id 7 :user-name "zhang"}
   :path-params {:id "12"}
   :body-params {:amount 300 :reason "差旅"}})


(defn- =>var
  [sym]
  (or (ns-resolve (symbol (namespace sym)) (symbol (name sym)))
      (throw (ex-info (str "unresolved " sym) {}))))


(defn- with-domain
  [sym impl f]
  (with-redefs-fn (hash-map (=>var sym) impl) f))


(deftest reimburse-get-test
  (testing "存在时返回单据"
    (let [resp (with-domain 'com.ruoyi.domain.business.reimburse/reimburse-get
                            (fn [_ id] {:reimburse_id id})
                            #(controller/get-reimburse {:reimburse-service nil} request))]
      (is (= 200 (:status resp)))
      (is (= {:reimburse_id 12} (:data (:body resp))))))
  (testing "不存在时返回 404"
    (let [resp (with-domain 'com.ruoyi.domain.business.reimburse/reimburse-get
                            (fn [_ _] nil)
                            #(controller/get-reimburse {:reimburse-service nil} request))]
      (is (= 404 (:code (:body resp))))
      (is (= "报销单不存在" (:msg (:body resp)))))))


(deftest start-reimburse-test
  (testing "透传用户标识, 用户名, 金额与事由"
    (let [seen (atom nil)
          resp (with-domain 'com.ruoyi.domain.business.reimburse/reimburse-start!
                            (fn [_ & args] (reset! seen args) :started)
                            #(controller/start-reimburse {:reimburse-service nil} request))]
      (is (= 200 (:status resp)))
      (is (= [7 "zhang" 300 "差旅"] (vec @seen))))))
