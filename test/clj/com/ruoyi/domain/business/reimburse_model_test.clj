(ns com.ruoyi.domain.business.reimburse-model-test
  "报销内置审批模型的部署保障: 缺模型, 已部署, 需部署三档."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.bpm.core :as bpm]
    [com.ruoyi.domain.business.reimburse :as reimburse]))


(defn- =>var
  [sym]
  (or (ns-resolve (symbol (namespace sym)) (symbol (name sym)))
      (throw (ex-info (str "unresolved " sym) {}))))


(defn- model-svc
  [model calls]
  {:engine :fake-engine
   :query-fn (fn [q params]
               (swap! calls conj [q params])
               (case q
                 :bpm/find-model-by-key model
                 nil))})


(deftest missing-model-throws-test
  (testing "没有内置模型时抛出迁移提示"
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"缺少内置报销审批模型"
                          (reimburse/ensure-model-deployed!
                            (model-svc nil (atom [])))))))


(deftest already-deployed-reuses-deployment-test
  (testing "模型已部署且部署仍存在时直接复用, 不重复部署"
    (let [calls (atom [])
          deployed (atom false)
          result (with-redefs-fn
                   (hash-map (=>var 'com.ruoyi.bpm.core/deployment-exists?)
                             (fn [_ id] (= 42 id))
                             (=>var 'com.ruoyi.bpm.core/deploy!)
                             (fn [& _] (reset! deployed true) 99))
                   #(reimburse/ensure-model-deployed!
                      (model-svc {:model_id 1 :deployment_id 42} calls)))]
      (is (= 42 (:deployment-id result)))
      (is (false? @deployed))
      (is (not-any? #(= :bpm/update-model-deployment (first %)) @calls)))))


(deftest stale-deployment-redeploys-test
  (testing "模型存在但部署已失效时重新部署并回写部署号"
    (let [calls (atom [])
          query (atom [])
          result (with-redefs-fn
                   (hash-map (=>var 'com.ruoyi.bpm.core/deployment-exists?)
                             (fn [_ _] false)
                             (=>var 'com.ruoyi.bpm.core/deploy!)
                             (fn [_ xml key name] (reset! query [xml key name]) 77))
                   #(reimburse/ensure-model-deployed!
                      (model-svc {:model_id 5 :deployment_id 42 :version 3
                                  :bpmn_xml "<xml/>" :model_key "k" :model_name "n"}
                                 calls)))]
      (is (= 77 (:deployment-id result)))
      (is (= ["<xml/>" "k" "n"] @query))
      (is (= {:model_id 5 :deployment_id 77 :version 4 :status "1"}
             (some->> @calls (some #(when (= :bpm/update-model-deployment (first %)) (second %)))))))))
