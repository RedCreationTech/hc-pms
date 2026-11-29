(ns com.ruoyi.web.routes.pms-config-test
  "配置与跨项目只读路由: 查询参数映射, CSV 导出与错误出口."
  (:require
    [clojure.string :as str]
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.web.routes.pms-config :as routes]))


(def ^:private who {:user-id 7 :user-name "tester"})


(defn- svc
  []
  {:query-fn (fn [q _]
               (case q
                 :pms/user {:user_id 7 :user_name "tester"}
                 ()))})


(defn- handler
  "从路由表中取出指定路径 + 方法的处理器."
  [path method]
  (some (fn [[p m]] (when (= p path) (get-in m [method :handler])))
        (routes/config-routes (svc))))


(defn- req
  [params query body]
  {:identity who :path-params params :query-params query :body-params body})


(defn- =>var
  [sym]
  (or (ns-resolve (symbol (namespace sym)) (symbol (name sym)))
      (throw (ex-info (str "unresolved " sym) {}))))


(deftest search-maps-query-params-test
  (testing "检索把 q 与 classification 透传给组合领域"
    (let [seen (atom nil)
          h (handler "/search" :get)
          resp (with-redefs-fn (hash-map (=>var 'com.ruoyi.domain.pms.portfolio/search)
                                         (fn [_ _ params] (reset! seen params) {:hits []}))
                               #(h (req nil {:q "alpha" :classification "product"} nil)))]
      (is (= 200 (:status resp)))
      (is (= {:q "alpha" :classification "product"} @seen)))))


(deftest knowledge-maps-query-params-test
  (testing "知识检索把 q, stage, category 透传"
    (let [seen (atom nil)
          h (handler "/knowledge" :get)
          resp (with-redefs-fn (hash-map (=>var 'com.ruoyi.domain.pms.portfolio/knowledge)
                                         (fn [_ _ params] (reset! seen params) {:items []}))
                               #(h (req nil {:q "x" :stage "执行" :category "风险"} nil)))]
      (is (= 200 (:status resp)))
      (is (= {:q "x" :stage "执行" :category "风险"} @seen)))))


(deftest next-code-maps-query-params-test
  (testing "预览下一编号把 keyword 键的 object_type/project_id/type 透传给领域"
    (let [seen (atom nil)
          h (handler "/coding-rules/next" :get)
          resp (with-redefs-fn (hash-map (=>var 'com.ruoyi.domain.pms.config/next-code)
                                         (fn [_ _ ot pid ty]
                                           (reset! seen {:object_type ot :project_id pid :type ty})
                                           {:object_type ot :code "HCE-2026-0001"}))
                               #(h (req nil {:object_type "project" :project_id "p1" :type "equipment"} nil)))]
      (is (= 200 (:status resp)))
      (is (= {:object_type "project" :project_id "p1" :type "equipment"} @seen))
      (is (= "HCE-2026-0001" (get-in resp [:body :data :code]))))))


(deftest report-csv-builds-utf8-download-test
  (testing "导出带 BOM 的 CSV, 表头取列定义标题"
    (let [h (handler "/reports/export" :get)
          resp (with-redefs-fn (hash-map (=>var 'com.ruoyi.domain.pms.report/reports)
                                         (fn [_ _] {:columns [{:title "指标"} {:title "值"}]
                                                    :rows [[:a 1]]})
                                         (=>var 'com.ruoyi.domain.pms.report/csv-cells)
                                         (fn [row] (map str row)))
                               #(h (req nil nil nil)))
          body (:body resp)]
      (is (= 200 (:status resp)))
      (is (= "text/csv; charset=utf-8" (get-in resp [:headers "Content-Type"])))
      (is (= "attachment; filename=pms-report.csv"
             (get-in resp [:headers "Content-Disposition"])))
      (is (str/starts-with? body "\uFEFF"))
      (is (str/includes? body "指标,值")))))


(deftest report-csv-error-branches-test
  (testing "领域异常返回 JSON 信封而非空 CSV"
    (let [h (handler "/reports/export" :get)
          resp (with-redefs-fn (hash-map (=>var 'com.ruoyi.domain.pms.report/reports)
                                         (fn [_ _] (throw (ex-info "无权" {:status 403}))))
                               #(h (req nil nil nil)))]
      (is (= 403 (:status resp)))
      (is (= "无权" (get-in resp [:body :msg])))))
  (testing "未知异常返回 500 且不泄露内部消息"
    (let [h (handler "/reports/export" :get)
          resp (with-redefs-fn (hash-map (=>var 'com.ruoyi.domain.pms.report/reports)
                                         (fn [_ _] (throw (RuntimeException. "boom-secret"))))
                               #(h (req nil nil nil)))]
      (is (= 500 (:status resp)))
      (is (= "服务暂时不可用,请稍后重试" (get-in resp [:body :msg]))))))


(deftest scan-defaults-to-today-test
  (testing "未传日期时使用当天"
    (let [seen (atom nil)
          h (handler "/scan" :post)
          resp (with-redefs-fn (hash-map (=>var 'com.ruoyi.domain.pms.scan/run-all!)
                                         (fn [_ _ date _opts] (reset! seen date) {:scanned 0}))
                               #(h (req nil nil {})))]
      (is (= 200 (:status resp)))
      (is (= (str (java.time.LocalDate/now)) @seen)))))


(deftest scan-maps-keyword-params-test
  (testing "扫描把入口已解析的 keyword 键 date/project_id 透传给领域 (解析后查询串是关键字键)"
    (let [seen (atom nil)
          h (handler "/scan" :post)
          resp (with-redefs-fn (hash-map (=>var 'com.ruoyi.domain.pms.scan/run-all!)
                                         (fn [_ _ date opts] (reset! seen {:date date :opts opts}) {:results []}))
                               #(h {:identity who :path-params {} :body-params {:date "2026-11-30" :project_id "p1"}}))]
      (is (= 200 (:status resp)))
      (is (= {:date "2026-11-30" :opts {:project-id "p1"}} @seen)))))
