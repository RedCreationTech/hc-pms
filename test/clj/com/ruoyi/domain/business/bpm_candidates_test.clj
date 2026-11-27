(ns com.ruoyi.domain.business.bpm-candidates-test
  "抄送候选人展开与子流程多实例变量生成测试."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.domain.business.bpm :as biz])
  (:import
    (org.flowable.identitylink.api IdentityLink)
    (org.flowable.task.service.delegate DelegateTask)))


(defn- link
  [uid gid]
  (reify IdentityLink
    (getUserId [_] uid)
    (getGroupId [_] gid)))


(defn fake-task
  [links]
  (let [links (vec links)]
    (proxy [DelegateTask] []
      (getCandidates [] (java.util.LinkedHashSet. links)))))


(def ^:private users
  [{:user_id 1 :user_name "alice" :dept_id 10}
   {:user_id 2 :user_name "bob" :dept_id 20}
   {:user_id 3 :user_name "carol" :dept_id 10}])

(def ^:private depts
  [{:dept_id 10 :leader_id 3}
   {:dept_id 20 :leader 1}
   {:dept_id 30}])

(def ^:private user-roles
  [{:user_id 1 :user_name "alice" :role_id 5}
   {:user_id 2 :user_name "bob" :role_id 5}
   {:user_id 3 :user_name "carol" :role_id 6}])

(def ^:private user-posts
  [{:user_id 1 :post_id 100}
   {:user_id 2 :post_id 101}
   {:user_id 3 :post_id 100}])

(deftest candidates-from-links-test
  (let [expand #'biz/candidates-from-links
        run (fn [& links] (expand (fake-task links) users depts user-roles user-posts))]
    (testing "无候选人返回空"
      (is (= [] (run))))
    (testing "userId 直取, 重复去重"
      (is (= ["alice" "bob"] (run (link "alice" nil) (link "bob" nil) (link "alice" nil)))))
    (testing "role: 前缀按角色展开"
      (is (= ["alice" "bob"] (run (link nil "role:5")))))
    (testing "dept: 前缀按部门展开"
      (is (= ["alice" "carol"] (run (link nil "dept:10")))))
    (testing "post: 前缀按岗位展开"
      (is (= ["alice" "carol"] (run (link nil "post:100")))))
    (testing "dept-leader: 优先 :leader_id"
      (is (= ["carol"] (run (link nil "dept-leader:10")))))
    (testing "dept-leader: 回退 :leader"
      (is (= ["alice"] (run (link nil "dept-leader:20")))))
    (testing "部门无负责人时展开为空"
      (is (= [] (run (link nil "dept-leader:30")))))
    (testing "未知前缀忽略"
      (is (= [] (run (link nil "unknown:1") (link nil "role:99")))))
    (testing "无 userId 也无 groupId 的候选忽略"
      (is (= [] (run (link nil nil)))))
    (testing "多来源混合, 结果去重且保持首次出现顺序"
      (is (= ["alice" "bob" "carol"]
             (run (link "alice" nil) (link nil "role:5") (link nil "dept:10")))))))


(deftest child-multi-vars-test
  (let [mi-vars #'biz/child-multi-vars
        node (fn [id cfg] {:type "CHILD_PROCESS_NODE" :id id :config cfg})
        tree {:type "ROOT" :child-node (node "c1" {:mi-enable true :mi-source "FIXED" :mi-count 3})
              :condition-nodes [(node "c2" {:mi-enable true :mi-source "NUMERIC_FIELD" :mi-field "n"})
                                {:type "CHILD_PROCESS_NODE" :id "c3"
                                 :config {:mi-enable true :mi-source "MULTI_FIELD" :mi-field "tags"}}
                                (node "c4" {:mi-source "FIXED"})]}]
    (testing "FIXED 生成固定数量列表"
      (is (= [1 1 1] (get (mi-vars tree {}) "miList_c1"))))
    (testing "FIXED 数量小于 1 时至少生成一个"
      (is (= [1] (get (mi-vars {:type "ROOT" :child-node (node "f" {:mi-enable true :mi-source "FIXED" :mi-count 0})} {}) "miList_f"))))
    (testing "NUMERIC_FIELD 按表单字段取数量, 关键字与字符串键都能取到"
      (is (= [1 1 1 1] (get (mi-vars tree {"n" 4}) "miList_c2")))
      (is (= [1 1] (get (mi-vars tree {:n 2}) "miList_c2"))))
    (testing "NUMERIC_FIELD 缺字段回退为 1"
      (is (= [1] (get (mi-vars tree {}) "miList_c2"))))
    (testing "MULTI_FIELD 直接透传表单多选列表"
      (is (= [{:k 1} {:k 2}] (get (mi-vars tree {"tags" [{:k 1} {:k 2}]}) "miList_c3")))
      (is (= [] (get (mi-vars tree {}) "miList_c3"))))
    (testing "未启用 mi-enable 的节点不参与"
      (is (not (contains? (mi-vars tree {}) "miList_c4"))))))


(deftest expr-users-test
  (let [expr-users #'biz/expr-users]
    (testing "非空集合逐元素转字符串"
      (is (= ["a" "b"] (expr-users ["a" "b"])))
      (is (= ["1" "2"] (expr-users [1 2]))))
    (testing "非空字符串整体作为一项"
      (is (= ["admin"] (expr-users "admin"))))
    (testing "空值视为无人"
      (is (nil? (expr-users nil))))
    (testing "其他标量转字符串"
      (is (= ["42"] (expr-users 42))))))
