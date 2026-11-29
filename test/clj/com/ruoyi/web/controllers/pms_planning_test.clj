(ns com.ruoyi.web.controllers.pms-planning-test
  "规划工作台控制器: 校验路由参数到领域调用的接线."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.domain.pms.planning :as planning]
    [com.ruoyi.web.controllers.pms-planning :as controller]))
(def ^:private identity {:user-id 7 :user-name "tester"})
(defn- svc
  "构造只支持 actor 解析的假服务, 领域调用由 with-redefs 拦截."
  []
  {:query-fn (fn [q _]
               (case q
                 :pms/user {:user_id 7 :user_name "tester"}
                 ()))})
(defn- req
  [params body]
  {:identity identity :path-params params :body-params body})
(defn- ->var
  "把限定的符号解析为 var, 兼容 def 别名."
  [sym]
  (or (ns-resolve (symbol (namespace sym)) (symbol (name sym)))
      (throw (ex-info (str "unresolved " sym) {}))))


(defn- capture
  "用 with-redefs 拦截领域函数, 记录调用参数并返回固定结果."
  [target f]
  (let [seen (atom nil)
        resp (with-redefs-fn (hash-map (->var target) (fn [& args] (reset! seen args) {:ok true}))
               f)]
    {:seen @seen :resp resp}))
(deftest delegates-to-domain-with-routed-args-test
  (testing "读接口透传项目标识"
    (let [{:keys [seen resp]} (capture 'com.ruoyi.domain.pms.planning/read-plan
                                       #(controller/read-plan (svc) (req {:id "p1"} nil)))]
      (is (= 200 (:status resp)))
      (is (= "p1" (nth seen 2)))))
  (testing "带子标识的接口同时传递路径参数"
    (let [{:keys [seen]} (capture 'com.ruoyi.domain.pms.planning/read-baseline
                                  #(controller/read-baseline (svc) (req {:id "p1" :baseline_id "b1"} nil)))]
      (is (= ["p1" "b1"] [(nth seen 2) (nth seen 3)]))))
  (testing "写接口透传请求体"
    (let [{:keys [seen]} (capture 'com.ruoyi.domain.pms.planning/create-task!
                                  #(controller/create-task (svc) (req {:id "p1"} {:name "T"})))]
      (is (= {:name "T"} (nth seen 3)))))
  (testing "更新/删除接口按各自键读取子标识"
    (is (= "t1" (nth (:seen (capture 'com.ruoyi.domain.pms.planning/update-task!
                                    #(controller/update-task (svc) (req {:id "p1" :task_id "t1"} {:x 1})))) 3)))
    (is (= "d1" (nth (:seen (capture 'com.ruoyi.domain.pms.planning/delete-dependency!
                                    #(controller/delete-dependency (svc) (req {:id "p1" :dependency_id "d1"} {})))) 3)))
    (is (= "r1" (nth (:seen (capture 'com.ruoyi.domain.pms.planning/set-capacity!
                                    #(controller/set-capacity (svc) (req {:id "p1" :resource_id "r1"} {})))) 3)))
    (is (= "a1" (nth (:seen (capture 'com.ruoyi.domain.pms.planning/delete-allocation!
                                    #(controller/delete-allocation (svc) (req {:id "p1" :allocation_id "a1"} {})))) 3)))
    (is (= "n1" (nth (:seen (capture 'com.ruoyi.domain.pms.planning/reschedule-node!
                                    #(controller/reschedule-node (svc) (req {:id "p1" :node_id "n1"} {})))) 3)))))
(deftest all-delegators-are-reachable-test
  (testing "每个控制器入口都能执行到并返回 200 信封"
    (doseq [[handler dest] [[controller/read-plan ['com.ruoyi.domain.pms.planning/read-plan]]
                            [controller/read-baseline ['com.ruoyi.domain.pms.planning/read-baseline]]
                            [controller/baseline-diff ['com.ruoyi.domain.pms.planning/baseline-diff]]
                            [controller/create-task ['com.ruoyi.domain.pms.planning/create-task!]]
                            [controller/update-task ['com.ruoyi.domain.pms.planning/update-task!]]
                            [controller/delete-task ['com.ruoyi.domain.pms.planning/delete-task!]]
                            [controller/create-dependency ['com.ruoyi.domain.pms.planning/create-dependency!]]
                            [controller/delete-dependency ['com.ruoyi.domain.pms.planning/delete-dependency!]]
                            [controller/task-feedback ['com.ruoyi.domain.pms.planning/task-feedback!]]
                            [controller/update-calendar ['com.ruoyi.domain.pms.planning/update-calendar!]]
                            [controller/create-resource ['com.ruoyi.domain.pms.planning/create-resource!]]
                            [controller/update-resource ['com.ruoyi.domain.pms.planning/update-resource!]]
                            [controller/delete-resource ['com.ruoyi.domain.pms.planning/delete-resource!]]
                            [controller/set-capacity ['com.ruoyi.domain.pms.planning/set-capacity!]]
                            [controller/create-allocation ['com.ruoyi.domain.pms.planning/create-allocation!]]
                            [controller/delete-allocation ['com.ruoyi.domain.pms.planning/delete-allocation!]]
                            [controller/submit-plan ['com.ruoyi.domain.pms.planning/submit-plan!]]
                            [controller/review-plan ['com.ruoyi.domain.pms.planning/review-plan!]]
                            [controller/derive-network ['com.ruoyi.domain.pms.planning/derive-network!]]
                            [controller/reschedule-node ['com.ruoyi.domain.pms.planning/reschedule-node!]]
                            [controller/set-stage-weights ['com.ruoyi.domain.pms.planning/set-stage-weights!]]
                            [controller/snapshot-now ['com.ruoyi.domain.pms.planning/snapshot-now!]]]]
      (let [resp (with-redefs-fn (hash-map (->var (first dest)) (fn [& _] {:ok true}))
                                  #(handler (svc) (req {:id "p1"} {})))]
        (is (= 200 (:status resp))
            (str "handler should reach domain: " (-> handler meta :name)))))))
(deftest pms-error-still-returns-business-status-test
  (testing "领域异常按业务状态透传, 而非统一 500"
    (let [resp (with-redefs-fn (hash-map (->var 'com.ruoyi.domain.pms.planning/read-plan)
                                (fn [& _] (throw (ex-info "无权限" {:status 403 :pms-error true}))))
               #(controller/read-plan (svc) (req {:id "p1"} nil)))]
      (is (= 403 (:status resp))))))