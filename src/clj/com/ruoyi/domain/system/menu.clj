(ns com.ruoyi.domain.system.menu
  "菜单领域服务,处理菜单树构建与 CRUD."
  (:require
    [clojure.walk :as walk]
    [com.ruoyi.domain.system.crud :as crud]))


(def ^:private list-defaults
  "菜单列表的缺省过滤字段."
  {:menu_name nil :status nil :menu_type nil})


(defn list-menus
  "查询菜单列表."
  [svc params]
  (crud/list! svc :list-menus list-defaults params))


(defn find-menu-by-id
  "根据ID查询菜单."
  [svc menu-id]
  (crud/find! svc :find-menu-by-id :menu_id menu-id))


(defn create-menu!
  "创建菜单."
  [svc params]
  (crud/create! svc :create-menu!
                {:menu_name nil :parent_id nil :order_num nil :path nil
                 :component nil :query nil :route_name nil :is_frame nil
                 :is_cache nil :menu_type nil :visible nil :status nil
                 :perms nil :icon nil :create_by nil}
                params))


(defn update-menu!
  "更新菜单."
  [svc params]
  (crud/update! svc :update-menu!
                {:menu_name nil :parent_id nil :order_num nil :path nil
                 :component nil :query nil :route_name nil :is_frame nil
                 :is_cache nil :menu_type nil :visible nil :status nil
                 :perms nil :icon nil :create_by nil :create_time nil :update_by nil}
                params))


(defn update-menu-order!
  "批量更新菜单排序."
  [{:keys [query-fn]} items]
  (doseq [{:keys [menu_id order_num]} items]
    (query-fn :update-menu-order! {:menu_id menu_id :order_num order_num})))


(defn delete-menu!
  "删除菜单."
  [svc menu-id]
  (crud/delete! svc :delete-menu! :menu_id menu-id))


(defn- build-tree
  "将扁平菜单列表构建为树形结构."
  [items parent-id]
  (let [children (filter #(= (:parent_id %) parent-id) items)]
    (mapv (fn [child]
            (assoc child :children (build-tree items (:menu_id child))))
          children)))


(defn menu-tree
  "获取菜单树."
  [svc]
  (build-tree (crud/list! svc :list-menus list-defaults nil) 0))


(defn menu-tree-by-roles
  "根据角色ID列表构建菜单树."
  [{:keys [query-fn]} role-ids]
  (if (seq role-ids)
    (let [menus (crud/find! {:query-fn query-fn} :list-menus-by-role-ids :role-ids role-ids)]
      (build-tree menus 0))
    []))


(defn menu-tree-for-actor
  "当前身份可见的菜单树: 超级管理员为全部启用菜单; 其他用户为有效角色授权的菜单及其完整祖先链.
  停用菜单 (及其下级) 不出现; 按钮 (F) 保留在树中供前端判断, 侧边栏只渲染目录与菜单."
  [svc actor]
  (let [{:keys [query-fn]} svc
        menus (crud/list! svc :list-menus list-defaults {:status "0"})
        by-id (into {} (map (juxt :menu_id identity)) menus)
        granted (if (:admin? actor)
                  (set (keys by-id))
                  (set (map :menu_id (query-fn :authz-user-menu-ids {:user_id (:user_id actor)}))))
        with-ancestors (reduce (fn [acc id]
                                 (loop [acc acc id id]
                                   (if-let [m (get by-id id)]
                                     (let [acc (conj acc id)]
                                       (if (pos? (or (:parent_id m) 0)) (recur acc (:parent_id m)) acc))
                                     acc)))
                               #{} granted)]
    (build-tree (filter #(contains? with-ancestors (:menu_id %)) menus) 0)))
