(ns com.ruoyi.web.controllers.pms-delivery-test
  "交付工作台控制器: 校验路由参数到领域调用的接线."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.domain.pms.delivery :as delivery]
    [com.ruoyi.web.controllers.pms-delivery :as controller]))


(def ^:private identity {:user-id 7 :user-name "tester"})


(defn- svc
  []
  {:query-fn (fn [q _]
               (case q
                 :pms/user {:user_id 7 :user_name "tester"}
                 ()))})


(defn- req
  [params body]
  {:identity identity :path-params params :body-params body})


(defn- =>var
  [sym]
  (or (ns-resolve (symbol (namespace sym)) (symbol (name sym)))
      (throw (ex-info (str "unresolved " sym) {}))))


(defn- capture
  [target f]
  (let [seen (atom nil)
        resp (with-redefs-fn (hash-map (=>var target)
                                       (fn [& args] (reset! seen args) {:ok true}))
                             f)]
    {:seen @seen :resp resp}))


(deftest workspace-test
  (testing "工作台透传项目标识"
    (let [{:keys [seen resp]} (capture 'com.ruoyi.domain.pms.delivery/workspace
                                       #(controller/workspace (svc) (req {:id "p1"} nil)))]
      (is (= 200 (:status resp)))
      (is (= "p1" (nth seen 2))))))


(deftest command-test
  (testing "命令透传项目, 资源, 动作, 记录标识与请求体"
    (let [{:keys [seen resp]} (capture 'com.ruoyi.domain.pms.delivery/command!
                                       #(controller/command (svc) "materials" "submit"
                                                            (req {:id "p1" :record_id "r1"} {:qty 3})))]
      (is (= 200 (:status resp)))
      (is (= ["p1" "materials" "submit" "r1" {:qty 3}]
             [(nth seen 2) (nth seen 3) (nth seen 4) (nth seen 5) (nth seen 6)])))))


(deftest pms-error-passthrough-test
  (testing "领域异常按业务状态透传"
    (let [resp (with-redefs-fn (hash-map (=>var 'com.ruoyi.domain.pms.delivery/workspace)
                                         (fn [& _] (throw (ex-info "不存在" {:status 404 :pms-error true}))))
                                  #(controller/workspace (svc) (req {:id "p1"} nil)))]
      (is (= 404 (:status resp))))))
