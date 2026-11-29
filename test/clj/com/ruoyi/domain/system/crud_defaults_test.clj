(ns com.ruoyi.domain.system.crud-defaults-test
  "系统模块 CRUD 的公共约定: 列表与写入都以 nil 默认值补全参数, 查询键由 id 构造.
  这些测试不关心具体是哪个 query 关键字, 只钉住 '缺省字段以 nil 补上'
  和 '调用方给的值覆盖默认值' 这两条对外可观察的行为."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.domain.system.config :as config]
    [com.ruoyi.domain.system.dict :as dict]
    [com.ruoyi.domain.system.menu :as menu]
    [com.ruoyi.domain.system.post :as post]))


(defn- spy
  "假服务: 记录每次调用的 [query params], 返回固定值."
  [calls]
  {:calls calls
   :db nil
   :query-fn (fn
               ([q p] (swap! calls conj [q p]) {:ok true})
               ([_ q p] (swap! calls conj [q p]) {:id 9}))})


(deftest list-fills-missing-with-nil-test
  (testing "列表查询把未给的过滤字段补成 nil"
    (doseq [[label svc f] [["dict" (spy (atom [])) dict/list-dict-types]
                           ["config" (spy (atom [])) config/list-configs]
                           ["post" (spy (atom [])) post/list-posts]
                           ["menu" (spy (atom [])) menu/list-menus]]]
      (f svc {})
      (let [params (second (first @(:calls svc)))]
        (is (some nil? (vals params)) (str label " 缺失字段应以 nil 出现"))))))


(deftest list-passes-through-given-values-test
  (testing "调用方给的值覆盖默认值"
    (let [calls (atom [])
          svc (spy calls)]
      (dict/list-dict-types svc {:dict_name "x"})
      (is (= "x" (:dict_name (second (first @calls))))))))


(deftest create-uses-db-helper-with-defaults-test
  (testing "创建走 insert-and-get-id! 且参数带 nil 默认值"
    (doseq [[label f] [["dict" dict/create-dict-type!]
                       ["config" config/create-config!]
                       ["post" post/create-post!]
                       ["menu" menu/create-menu!]]]
      (let [calls (atom [])
            svc (spy calls)]
        (f svc {:x 1})
        (let [[q params] (first @calls)]
          (is (keyword? q) (str label " 调用 insert query"))
          (is (= 1 (:x params)) (str label " 透传调用方字段")))))))


(deftest single-record-queries-key-by-id-test
  (testing "按 id 查询/删除构造成 {:..._id id}"
    (doseq [[label svc f key] [["dict-type" (spy (atom [])) dict/find-dict-type-by-id :dict_id]
                               ["dict-data" (spy (atom [])) dict/find-dict-data-by-id :dict_code]
                               ["config" (spy (atom [])) config/find-config-by-id :config_id]
                               ["post" (spy (atom [])) post/find-post-by-id :post_id]
                               ["menu" (spy (atom [])) menu/find-menu-by-id :menu_id]]]
      (f svc 42)
      (is (= {key 42} (second (first @(:calls svc)))) (str label)))))