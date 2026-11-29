(ns com.ruoyi.domain.system.post
  "岗位领域服务."
  (:require
    [com.ruoyi.domain.system.crud :as crud]))


(defn list-posts
  "查询岗位列表."
  [svc params]
  (crud/list! svc :list-posts {:post_code nil :post_name nil :status nil} params))


(defn find-post-by-id
  "根据ID查询岗位."
  [svc post-id]
  (crud/find! svc :find-post-by-id :post_id post-id))


(defn create-post!
  "创建岗位."
  [svc params]
  (crud/create! svc :create-post!
                {:post_code nil :post_name nil :post_sort nil :status nil
                 :remark nil :create_by nil}
                params))


(defn update-post!
  "更新岗位."
  [svc params]
  (crud/update! svc :update-post!
                {:post_code nil :post_name nil :post_sort nil :status nil
                 :remark nil :update_by nil}
                params))


(defn delete-post!
  "删除岗位."
  [svc post-id]
  (crud/delete! svc :delete-post! :post_id post-id))