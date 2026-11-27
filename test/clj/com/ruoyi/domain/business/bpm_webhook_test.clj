(ns com.ruoyi.domain.business.bpm-webhook-test
  "模型级 Webhook 响应回写: 纯函数级验证, 用内存引擎实例变量作为观测点."
  (:require
[clojure.test :refer [deftest is testing]]
    [clj-http.client :as clj-http-client]
    [com.ruoyi.domain.business.webhook :as webhook]
    [com.ruoyi.bpm.core :as bpm])
  (:import
    (org.flowable.engine ProcessEngineConfiguration)))


(defn- with-engine
  [f]
  (let [cfg (ProcessEngineConfiguration/createStandaloneInMemProcessEngineConfiguration)
        _ (.setJdbcUrl cfg (str "jdbc:h2:mem:wh-" (System/nanoTime) ";DB_CLOSE_DELAY=-1"))
        _ (.setDatabaseSchemaUpdate cfg "true")
        _ (.setAsyncExecutorActivate cfg false)
        engine (.buildProcessEngine cfg)]
    (try (f engine) (finally (.close engine)))))


(defn- pid-of
  "起一个停在中间定时等待节点上的实例, 拿一个存活 pid 供回写.
   线性 start->end 的实例会立刻结束, 实例变量随之被清理."
  [engine]
  (:process-instance-id
    (bpm/start! engine "wh" "wh-1" {})))


(defn- deploy-minimal!
  "start -> 定时等待(24h) -> end: 实例保持在运行态, 变量可读可写."
  [engine]
  (bpm/deploy! engine
               (str "<?xml version=\"1.0\"?><definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\" "
                    "id=\"d\" targetNamespace=\"http://bpmn.io/schema/bpmn\">"
                    "<process id=\"wh\" isExecutable=\"true\"><startEvent id=\"s\"/>"
                    "<intermediateCatchEvent id=\"wait\"><timerEventDefinition>"
                    "<timeDuration>PT24H</timeDuration></timerEventDefinition></intermediateCatchEvent>"
                    "<endEvent id=\"e\"/>"
                    "<sequenceFlow id=\"f1\" sourceRef=\"s\" targetRef=\"wait\"/>"
                    "<sequenceFlow id=\"f2\" sourceRef=\"wait\" targetRef=\"e\"/></process></definitions>")
               "wh" "回写验证"))


(deftest writeback-response-test
  (with-engine
    (fn [engine]
      (deploy-minimal! engine)
      (let [wb #'webhook/writeback-response!
            pid (pid-of engine)
            get-var (fn [k] (.getVariable (.getRuntimeService engine) pid k))
            hook (fn [mappings] {:response-mappings mappings})
            resp (fn [body] {:status 200 :body body})]
        (testing "按 JSON 路径回写, 取不到或空 key/空 target 的映射跳过"
          (wb engine pid (hook [{:key "data.level" :value "level"}
                                {:key "data.missing" :value "nope"}
                                {:key "" :value "ignored"}
                                {:key "data.level" :value ""}])
              (resp "{\"data\":{\"level\":\"vip\"}}"))
          (is (= "vip" (get-var "level")))
          (is (nil? (get-var "nope"))
              "路径不存在时不写该变量")
          (is (nil? (get-var "ignored"))))
        (testing "没有 mappings 或 mappings 全为空 key 时直接返回, 不发解析"
          (wb engine pid {} (resp "{}"))
          (wb engine pid (hook [{:key "" :value "x"}]) (resp "{}"))
          (is (= "vip" (get-var "level"))))
        (testing "响应体不是 JSON: 只记日志不抛异常, 已有变量不变"
          (wb engine pid (hook [{:key "data.level" :value "level"}]) (resp "oops"))
          (is (= "vip" (get-var "level"))))))))


(deftest writeback-response-camel-case-test
  (testing "前端保存的 responseMappings 驼峰键同样生效"
    (with-engine
      (fn [engine]
        (deploy-minimal! engine)
        (let [wb #'webhook/writeback-response!
              pid (pid-of engine)]
          (wb engine pid {:responseMappings [{:key "id" :value "ext-id"}]}
              {:status 200 :body "{\"id\":\"A1\"}"})
          (is (= "A1" (.getVariable (.getRuntimeService engine) pid "ext-id"))))))))


;; ── fire-webhooks!: 模型级钩子的触发与守卫 ─────────────────────────────

(defn- qf
  "假 query-fn: pid 命中返回实例(带 model_id), 模型按 webhooks 配置返回;
   throw-model? 让模型查询抛异常; no-inst? 让实例查询恒空."
  [{:keys [model-id webhooks throw-model? no-inst?]}]
  (fn [k _]
    (case k
      :bpm/find-instance-by-pid (when-not no-inst? {:model_id model-id})
      :bpm/find-model-by-id (if throw-model? (throw (ex-info "boom" {})) {:webhooks webhooks})
      nil)))

(deftest fire-webhooks-posts-and-writes-back-test
  (with-engine
    (fn [engine]
      (deploy-minimal! engine)
      (let [pid (pid-of engine)
            posted (atom nil)
            request {:url "http://hook.test/a"
                     :headers [{:key "X-Id" :value "${processInstanceId}"}]
                     :bodyParams [{:key "ev" :value "${event}"}]
                     :response-mappings [{:key "id" :value "ext-id"}]}]
        (with-redefs [clj-http.client/post (fn [url opts] (reset! posted [url opts]) {:status 200 :body "{\"id\":\"R9\"}"})]
          (webhook/fire-webhooks! "task_end"
                                  {:engine engine :query-fn (qf {:model-id 1 :webhooks {"task_end" request}})}
                                  {:task-id "t1" :process-instance-id pid :task-name "审批"}))
        (testing "按钩子配置 POST 到 url, headers/body 做占位符替换"
          (is (some? @posted))
          (is (= "http://hook.test/a" (first @posted)))
          (is (= pid (get-in @posted [1 :headers "X-Id"])))
          (is (= "task_end" (get-in @posted [1 :form-params :ev]))))
        (testing "2xx 响应按 response-mappings 回写流程变量"
          (is (= "R9" (.getVariable (.getRuntimeService engine) pid "ext-id"))))))))

(deftest fire-webhooks-guards-test
  (with-engine
    (fn [engine]
      (deploy-minimal! engine)
      (let [pid (pid-of engine)
            posted (atom 0)]
        (with-redefs [clj-http.client/post (fn [_ _] (swap! posted inc) {:status 200 :body "{}"})]
          (testing "无 query-fn / 空 pid: 不触发"
            (webhook/fire-webhooks! "task_end" {:engine engine :query-fn nil} {:process-instance-id pid})
            (webhook/fire-webhooks! "task_end" {:engine engine :query-fn (qf {:model-id 1 :webhooks {}})} {:process-instance-id ""}))
          (testing "实例不存在: 不触发"
            (webhook/fire-webhooks! "task_end"
                                    {:engine engine :query-fn (qf {:model-id 1 :webhooks {"task_end" {:url "http://x"}} :no-inst? true})}
                                    {:process-instance-id pid}))
          (testing "模型查询抛异常: 不触发"
            (webhook/fire-webhooks! "task_end"
                                    {:engine engine :query-fn (qf {:model-id 1 :throw-model? true})}
                                    {:process-instance-id pid}))
          (testing "无对应事件钩子: 不触发"
            (webhook/fire-webhooks! "task_end"
                                    {:engine engine :query-fn (qf {:model-id 1 :webhooks {"process_start" {:url "http://x"}}})}
                                    {:process-instance-id pid}))
          (testing "钩子缺 url: 不触发"
            (webhook/fire-webhooks! "task_end"
                                    {:engine engine :query-fn (qf {:model-id 1 :webhooks {"task_end" {:headers []}}})}
                                    {:process-instance-id pid})))
        (is (= 0 @posted))))))
