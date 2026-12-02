(ns com.ruoyi.business.bpm-model-copy-e2e-test
  "模型复制的端到端回归 (2026-12-02).

  修复前: POST /bpm/model/copy 照搬原 bpmn_xml, 副本部署后 Flowable 里的流程定义
  key 仍是原模型的 key, 用副本 key 发起实例会报
      No process definition found for key '<原 key>_copy'
  修复: 复制时把 XML 内 <process id/key> 同步改写为副本 key.

  本测试走真实链路: 建模型 → 写 BPMN(原 key) → 复制 → 副本直接部署 → 用副本发起.
  若改写缺失, 部署后按副本 key 发起必然失败, 用例会红."
  (:require
    [clojure.data.json :as json]
    [clojure.string :as str]
    [clojure.test :refer [deftest is testing use-fixtures]]
    [com.ruoyi.test-utils :refer [system-state system-fixture GET]]
    [peridot.core :as p]))


(use-fixtures :once (system-fixture))


(defn- handler []
  (:handler/ring (system-state)))


(defn- parse-json [resp]
  (when (:body resp)
    (try (json/read-str (:body resp) :key-fn keyword)
         (catch Exception _ nil))))


(defn- login-token [username]
  (let [ctx (-> (p/session (handler))
                (p/request "/api/auth/login"
                           :request-method :post
                           :content-type "application/json"
                           :body (json/write-str {:username username :password "admin123"})))]
    (get-in (parse-json (:response ctx)) [:data :token])))


(defn- POST
  [app path body headers]
  (:response (-> (p/session app)
                 (p/request path
                            :request-method :post
                            :content-type "application/json"
                            :headers headers
                            :body (json/write-str body)))))


(defn- PUT
  [app path body headers]
  (:response (-> (p/session app)
                 (p/request path
                            :request-method :put
                            :content-type "application/json"
                            :headers headers
                            :body (json/write-str body)))))


(defn- one-task-bpmn
  "start → approve(admin) → end, process id 用给定 key."
  [key]
  (str "<?xml version=\"1.0\"?><definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\" "
       "xmlns:flowable=\"http://flowable.org/bpmn\" id=\"d\" targetNamespace=\"http://bpmn.io/schema/bpmn\">"
       "<process id=\"" key "\" name=\"复制回归\" isExecutable=\"true\">"
       "<startEvent id=\"start\"/>"
       "<userTask id=\"approve1\" name=\"审批\" flowable:candidateUsers=\"admin\"/>"
       "<endEvent id=\"end\"/>"
       "<sequenceFlow id=\"f1\" sourceRef=\"start\" targetRef=\"approve1\"/>"
       "<sequenceFlow id=\"f2\" sourceRef=\"approve1\" targetRef=\"end\"/>"
       "</process></definitions>"))


(defn- create-model!
  "新建模型, 返回 {:model-id :model-key}."
  [app h]
  (let [key (str "cp" (System/currentTimeMillis) (rand-int 1000))
        r (parse-json (POST app "/api/business/bpm/model"
                            {:model_key key :model_name "复制回归流程"} h))]
    (is (= 200 (:code r)) (str "创建模型失败: " (:msg r)))
    (let [lst (parse-json (GET app (str "/api/business/bpm/model?model_key=" key "&page=1&size=5") {} h))
          mid (get-in lst [:data :rows 0 :model_id])]
      (is (some? mid))
      {:model-id mid :model-key key})))


(defn- update-bpmn! [app h mid xml]
  (let [r (parse-json (PUT app (str "/api/business/bpm/model/" mid)
                           {:model_id mid :model_name "复制回归流程" :category_id 0
                            :form_type "0" :bpmn_xml xml :status "1" :remark ""} h))]
    (is (= 200 (:code r)) (str "更新模型失败: " (:msg r)))))


(deftest model-copy-rewrites-process-key-e2e-test
  (let [app (handler) h {"authorization" (str "Bearer " (login-token "admin"))}
        {:keys [model-id model-key]} (create-model! app h)
        _ (update-bpmn! app h model-id (one-task-bpmn model-key))
        ;; 复制
        cr (parse-json (POST app "/api/business/bpm/model/copy" {:id model-id} h))]
    (is (= 200 (:code cr)) (str "复制失败: " (:msg cr)))
    (let [copy-key (get-in cr [:data :model_key])
          copy-id (get-in cr [:data :model_id])]
      (testing "副本 key 为原 key + _copy"
        (is (= (str model-key "_copy") copy-key)))
      (testing "副本 BPMN 的 process id 已改写为副本 key"
        (let [m (parse-json (GET app (str "/api/business/bpm/model/" copy-id) {} h))
              xml (get-in m [:data :bpmn_xml] "")]
          (is (str/includes? xml (str "<process id=\"" copy-key "\"")))
          (is (not (str/includes? xml (str "<process id=\"" model-key "\""))))))
      (testing "副本可直接部署"
        (let [d (parse-json (POST app (str "/api/business/bpm/model/deploy/" copy-id) {} h))]
          (is (= 200 (:code d)) (str "部署失败: " (:msg d)))))
      (testing "部署后按副本 key 能发起实例(修复前此处报 No process definition found)"
        (let [st (parse-json (POST app "/api/business/bpm/instance"
                                   {:model_id copy-id :form_data {:reason "copy-e2e"}} h))]
          (is (= 200 (:code st)) (str "发起失败: " (:msg st)))
          (is (some? (get-in st [:data :process-instance-id]))))))))
