(ns com.ruoyi.domain.system.data-scope-test
  "数据权限计算测试: 覆盖 long 转换与部门子树展开."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.domain.system.data-scope :as data-scope]))


(def ^:private depts
  [{:dept_id 1 :parent_id nil}
   {:dept_id 2 :parent_id 1}
   {:dept_id 3 :parent_id "1"}
   {:dept_id 4 :parent_id "2"}
   {:dept_id 5 :parent_id 99}])

(deftest ->long-test
  (let [->long #'data-scope/->long]
    (testing "nil 原样返回"
      (is (nil? (->long nil))))
    (testing "数字转 long"
      (is (= 7 (->long 7)))
      (is (= 7 (->long 7.9)))
      (is (= 3 (->long 3N))))
    (testing "数字字符串解析"
      (is (= 12 (->long "12"))))
    (testing "空串与非数字返回 nil"
      (is (nil? (->long "")))
      (is (nil? (->long "abc"))))))

(deftest descendant-ids-test
  (testing "根部门展开自身与全部下级, 兼容数字/字符串 parent_id"
    (is (= #{1 2 3 4} (data-scope/descendant-ids depts 1)))
    (is (= #{2 4} (data-scope/descendant-ids depts "2"))))
  (testing "不在列表中的部门也返回自身"
    (is (= #{50} (data-scope/descendant-ids depts 50))))
  (testing "只出现在 parent_id 的孤儿 id 也会展开其子部门"
    (is (= #{99 5} (data-scope/descendant-ids depts 99))))
  (testing "根为 nil 时返回 nil"
    (is (nil? (data-scope/descendant-ids depts nil)))))
