(ns com.ruoyi.business.bpm-model-create-test
  "model-create 的校验与默认值: 纯函数级测试, 不需要引擎与 HTTP."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.domain.business.bpm :as biz]))


(defn- check-fn
  [existing params]
  (#'biz/validate-model-key! (fn [_ _] (when existing {:model_key "x"})) params))


(deftest validate-model-key-test
  (testing "合法 key 原样返回并去空白"
    (is (= "leave" (check-fn false {:model_key "  leave  "})))
    (is (= "_p1" (check-fn false {:model_key "_p1"})))
    (is (= "a-b.c$d_1" (check-fn false {:model_key "a-b.c$d_1"}))))
  (testing "空 key 报错"
    (is (thrown? Exception (check-fn false {})))
    (is (thrown? Exception (check-fn false {:model_key "   "}))))
  (testing "非法格式报错"
    (doseq [k ["1abc" "a b" "a/b" "a:b" "中文key"]]
      (is (thrown? Exception (check-fn false {:model_key k})) (str k " 应被拒"))))
  (testing "重名报冲突"
    (is (thrown? Exception (check-fn true {:model_key "leave"})))))


(deftest model-row-test
  (let [row #'biz/model-row]
    (testing "缺省值: 名称取 key, 版本 1, 状态启用, 允许撤销撤回"
      (let [r (row {} "leave" nil)]
        (is (= "leave" (:model_key r)))
        (is (= "leave" (:model_name r)))
        (is (= 1 (:version r)))
        (is (= "1" (:status r)))
        (is (= "1" (:allow_cancel r)))
        (is (= "1" (:allow_withdraw r)))
        (is (= "NONE" (:auto_approval_type r)))
        (is (= "" (:create_by r)))))
    (testing "未传 bpmn_xml 时生成默认骨架, 且引用 key"
      (let [xml (:bpmn_xml (row {} "leave" nil))]
        (is (string? xml))
        (is (clojure.string/includes? xml "leave"))))
    (testing "显式传值覆盖默认"
      (let [r (row {:model_name "请假" :status "0" :allow_cancel "0"
                    :auto_approval_type "APPROVE_ONCE" :order_num 7}
                   "leave" "admin")]
        (is (= "请假" (:model_name r)))
        (is (= "0" (:status r)))
        (is (= "0" (:allow_cancel r)))
        (is (= "APPROVE_ONCE" (:auto_approval_type r)))
        (is (= 7 (:order_num r)))
        (is (= "admin" (:create_by r)))))
    (testing "显式 bpmn_xml 不被骨架覆盖"
      (is (= "<x/>" (:bpmn_xml (row {:bpmn_xml "<x/>"} "leave" nil)))))
    (testing "P1 字段原样透传, 未传为 nil 交给 SQL COALESCE"
      (let [r (row {:start_user_ids "[1]" :manager_user_ids "[2]" :summary_fields "[3]"}
                   "leave" nil)]
        (is (= "[1]" (:start_user_ids r)))
        (is (= "[2]" (:manager_user_ids r)))
        (is (= "[3]" (:summary_fields r)))
        (is (nil? (:start_dept_ids (row {} "leave" nil))))))))


(defn- fake-store
  "极简模型存储: 内存 map + 按 key/按 id 查询, 记录 insert 的整行."
  [models]
  (let [state (atom models)]
    (fn [q p]
      (case q
        :bpm/find-model-by-id (get @state (:model_id p))
        :bpm/find-model-by-key (some #(when (= (:model_key p) (:model_key %)) %) (vals @state))
        :bpm/insert-model (let [id (str "new-" (:model_key p))]
                            (swap! state assoc id (assoc p :model_id id))
                            id)
        nil))))


(deftest model-copy-test
  (let [copy-fn #'biz/model-copy!
        src {:model_id "m1" :model_key "leave" :model_name "请假"
             :bpmn_xml "<proc/>" :form_json "{}" :deployment_id "dep-9"
             :start_user_ids "[1]" :webhooks "[]" :allow_cancel "0"}]
    (testing "未找到模型时报错"
      (is (thrown? Exception (copy-fn {:query-fn (fake-store {})} "nope" "admin"))))
    (testing "首次复制: key 加 _copy, 名称加副本, 配置照搬"
      (let [r (copy-fn {:query-fn (fake-store {"m1" src})} "m1" "admin")
            q (fake-store {"m1" src})]
        (is (= "leave_copy" (:model_key r)))
        (is (= "请假副本" (:model_name r)))
        (is (= "new-leave_copy" (:model_id r)))
        (is (= "leave" (:model_key (q :bpm/find-model-by-id {:model_id "m1"}))))))
    (testing "key 冲突时继续追加 _copy 直到不重名"
      (let [store (fake-store {"m1" src
                               "x1" {:model_key "leave_copy"}
                               "x2" {:model_key "leave_copy_copy"}})
            r (copy-fn {:query-fn store} "m1" "admin")]
        (is (= "leave_copy_copy_copy" (:model_key r)))))
    (testing "复制出的行: 版本重置为 1, 不继承部署 id, 状态启用"
      (let [seen (atom nil)
            q (fn [query p]
                (case query
                  :bpm/find-model-by-id src
                  :bpm/find-model-by-key (if (= "write" p) nil (when @seen @seen))
                  :bpm/insert-model (do (reset! seen p) "id")
                  nil))]
        (copy-fn {:query-fn q} "m1" "admin")
        (is (= 1 (:version @seen)))
        (is (nil? (:deployment_id @seen)))
        (is (= "1" (:status @seen)))
        (is (= "<proc/>" (:bpmn_xml @seen)))
        (is (= "0" (:allow_cancel @seen)) "源模型的非默认值一并保留")
        (is (= "leave_copy" (:model_key @seen)))))))

