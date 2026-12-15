(ns com.ruoyi.web.controllers.system.user-test
  "用户管理控制器测试."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.web.controllers.system.user :as user]))


(def admin-identity
  {:user-id 1 :user-name "admin" :roles [{:role-key "admin" :data-scope 1}]})


(def mock-user-service
  {:query-fn (fn [q p]
               (case q
                 :list-users [{:user_id 1 :user_name "admin" :nick_name "管理员"
                               :email "admin@ruoyi.vip" :phonenumber "13800138000"
                               :sex "0" :status "0" :dept_id 1 :remark ""}]
                 :count-users {:total 1}
                 :find-user-by-id {:user_id 1 :user_name "admin" :nick_name "管理员"
                                   :dept_id 1 :user_type "00" :email "admin@ruoyi.vip"
                                   :phonenumber "13800138000" :sex "0" :avatar ""
                                   :status "0" :remark "" :password "hashed"}
                 :find-user-by-name nil
                 :find-user-by-phone nil
                 :find-user-by-email nil
                 :list-depts [{:dept_id 1 :parent_id 0 :ancestors "0"}]
                 :create-user! nil
                 :last-insert-rowid {:last_insert_rowid 2}
                 :update-user! nil
                 :delete-user! nil
                 :list-roles-by-user-id [{:role_id 1 :role_name "管理员"}]
                 :list-posts-by-user-id [{:post_id 1 :post_name "董事长"}]
                 :insert-user-role! nil
                 :insert-user-post! nil
                 :delete-user-roles! nil
                 :delete-user-posts! nil
                 nil))})


(deftest test-list-users
  (testing "查询用户列表"
    (let [request {:query-params {} :identity admin-identity}
          response (user/list-users {:user-service mock-user-service} request)]
      (is (map? response))
      (is (= 200 (:status response))))))


(deftest test-list-users-filter-query
  (testing "用户管理所有检索条件会传给领域 SQL 参数"
    (let [captured (atom nil)
          service {:query-fn (fn [q p]
                               (case q
                                 :find-user-by-id {:user_id 1 :user_name "admin" :roles [{:role_key "admin"}]}
                                 :list-depts [{:dept_id 4 :parent_id 2 :ancestors "0,1,2"}]
                                 :list-users (do (reset! captured p) [])
                                 :count-users {:total 0}
                                 []))}
          request {:query-params {"user_name" "admin"
                                  "phonenumber" "158"
                                  "status" "0"
                                  "dept_id" "4"
                                  "beginTime" "2026-06-02"
                                  "endTime" "2026-06-30"
                                  "page" "1"
                                  "size" "10"}
                   :identity admin-identity}
          response (user/list-users {:user-service service} request)]
      (is (= 200 (:status response)))
      (is (= "admin" (:user_name @captured)))
      (is (= "158" (:phonenumber @captured)))
      (is (= "0" (:status @captured)))
      (is (= 1 (:dept_filter_enabled @captured)))
      (is (= [4] (:dept_ids @captured)))
      (is (= "2026-06-02" (:begin_time @captured)))
      (is (= "2026-06-30 23:59:59" (:end_time @captured)))
      (is (= 0 (:scope_all @captured)) "无实时身份时数据范围为空 (fail closed)")
      (is (= [-1] (:scope_dept_ids @captured))))))


(deftest test-list-users-data-scope-params
  (testing "超级管理员不过滤; 本部门范围只查本部门"
    (let [captured (atom nil)
          service {:query-fn (fn [q p]
                               (case q
                                 :list-users (do (reset! captured p) [])
                                 :count-users {:total 0}
                                 []))}]
      (user/list-users {:user-service service} {:query-params {} :actor {:admin? true}})
      (is (= 1 (:scope_all @captured)))
      (user/list-users {:user-service service} {:query-params {} :actor {:user_id 7 :dept_id 4 :roles [{:role_id 3 :data_scope "3"}]}})
      (is (= 0 (:scope_all @captured)))
      (is (= [4] (:scope_dept_ids @captured)))
      (is (= -1 (:scope_user_id @captured))))))


(deftest test-get-user
  (testing "获取用户详情"
    (let [request {:path-params {:id "1"} :identity admin-identity}
          response (user/get-user {:user-service mock-user-service} request)]
      (is (map? response))
      (is (= 200 (:status response))))))


(deftest test-get-user-not-found
  (testing "获取用户详情不存在"
    (let [service {:query-fn (fn [q p]
                               (case q
                                 :find-user-by-id nil
                                 :list-roles-by-user-id []
                                 :list-posts-by-user-id []
                                 nil))}
          request {:path-params {:id "999"} :identity admin-identity}
          response (user/get-user {:user-service service} request)]
      (is (map? response))
      (is (= 200 (:status response))))))


(deftest test-create-user
  (testing "创建用户"
    (let [request {:body-params {:user_name "test" :nick_name "测试" :password "123456"}
                   :identity admin-identity}
          response (user/create-user {:user-service mock-user-service} request)]
      (is (map? response))
      (is (= 200 (:status response))))))


(deftest test-create-user-validation
  (testing "创建用户缺少用户名"
    (let [request {:body-params {:nick_name "测试" :password "123456"}
                   :identity admin-identity}
          response (user/create-user {:user-service mock-user-service} request)]
      (is (map? response))
      (is (= 200 (:status response))))))


(defn- create-user-code
  "发起创建请求并返回业务码."
  [body]
  (let [request {:body-params body :identity admin-identity :actor {:admin? true :user-id 1 :roles []}}
        response (user/create-user {:user-service mock-user-service} request)]
    (:code (:body response))))


(deftest test-create-user-field-validation
  (testing "合法账号可创建"
    (is (= 200 (create-user-code {:user_name "test_user2" :nick_name "测试" :password "123456"}))))
  (testing "账号字符集: 只许 2-30 位字母数字下划线"
    (is (= 500 (create-user-code {:user_name "a" :nick_name "测试" :password "123456"})))
    (is (= 500 (create-user-code {:user_name "has space" :nick_name "测试" :password "123456"})))
    (is (= 500 (create-user-code {:user_name "bad'name" :nick_name "测试" :password "123456"})))
    (is (= 500 (create-user-code {:user_name "表情u2600" :nick_name "测试" :password "123456"})))
    (is (re-find #"2-30"
                 (:msg (:body (user/create-user {:user-service mock-user-service}
                                                {:body-params {:user_name "bad'name" :nick_name "测试" :password "123456"}
                                                 :identity admin-identity
                                                 :actor {:admin? true :user-id 1 :roles []}}))))))
  (testing "昵称最长 30 字"
    (is (= 500 (create-user-code {:user_name "testuser" :nick_name (apply str (repeat 31 "长")) :password "123456"})))))


(deftest test-update-user-field-validation
  (testing "更新时校验昵称长度与联系方式格式"
    (let [request (fn [body]
                    (user/update-user {:user-service mock-user-service}
                                      {:path-params {:id "2"}
                                       :body-params body
                                       :identity admin-identity
                                       :actor {:admin? true :user-id 1 :roles []}}))]
      (is (= 500 (:code (:body (request {:nick_name (apply str (repeat 31 "长"))})))))
      (is (= 500 (:code (:body (request {:phonenumber "123"})))))
      (is (= 500 (:code (:body (request {:email "not-an-email"})))))
      (is (= 200 (:code (:body (request {:nick_name "正常昵称" :phonenumber "13800138000" :email "a@b.com"}))))))))


(deftest test-update-user
  (testing "更新用户"
    (let [request {:path-params {:id "1"}
                   :body-params {:nick_name "更新后" :email "new@ruoyi.vip"}
                   :identity admin-identity}
          response (user/update-user {:user-service mock-user-service} request)]
      (is (map? response))
      (is (= 200 (:status response))))))


(deftest test-update-user-with-roles-posts
  (testing "更新用户带角色岗位"
    (let [request {:path-params {:id "1"}
                   :body-params {:nick_name "更新后" :roles [1 2] :posts [1]}
                   :identity admin-identity}
          response (user/update-user {:user-service mock-user-service} request)]
      (is (map? response))
      (is (= 200 (:status response))))))


(deftest test-delete-user
  (testing "删除用户"
    (let [request {:path-params {:id "1"} :identity admin-identity}
          response (user/delete-user {:user-service mock-user-service} request)]
      (is (map? response))
      (is (= 200 (:status response))))))


(deftest test-change-status
  (testing "修改用户状态"
    (let [request {:path-params {:id "1" :status "1"} :identity admin-identity}
          response (user/change-status {:user-service mock-user-service} request)]
      (is (map? response))
      (is (= 200 (:status response))))))


(deftest test-reset-password
  (testing "重置用户密码"
    (let [request {:path-params {:id "1"}
                   :body-params {:password "admin123"}
                   :identity admin-identity}
          response (user/reset-password {:user-service mock-user-service} request)]
      (is (map? response))
      (is (= 200 (:status response))))))


(deftest test-auth-role
  (testing "获取用户角色列表"
    (let [request {:path-params {:id "1"} :identity admin-identity}
          response (user/auth-role {:user-service mock-user-service} request)]
      (is (map? response))
      (is (= 200 (:status response))))))


(deftest test-update-auth-role
  (testing "分配用户角色"
    (let [request {:path-params {:id "1"}
                   :body-params {:role_ids [1 2]}
                   :identity admin-identity}
          response (user/update-auth-role {:user-service mock-user-service} request)]
      (is (map? response))
      (is (= 200 (:status response))))))


(deftest init-password-test
  (testing "读取系统配置的初始密码"
    (is (= "Abc12345"
           (#'user/init-password
             {:query-fn (fn [_q _p] {:config_value "Abc12345"})}))))
  (testing "配置为空回退到 123456"
    (is (= "123456"
           (#'user/init-password
             {:query-fn (fn [_q _p] {:config_value ""})}))))
  (testing "配置缺失回退到 123456"
    (is (= "123456"
           (#'user/init-password
             {:query-fn (fn [_q _p] nil)}))))
)
