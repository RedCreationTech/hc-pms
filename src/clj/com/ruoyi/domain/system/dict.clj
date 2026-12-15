(ns com.ruoyi.domain.system.dict
  "字典领域服务."
  (:require
    [com.ruoyi.domain.system.crud :as crud]))


(defn list-dict-types
  "查询字典类型列表."
  [svc params]
  (crud/list! svc :list-dict-types
              {:dict_name nil :dict_type nil :status nil}
              params))


(defn find-dict-type-by-id
  "根据ID查询字典类型."
  [svc dict-id]
  (crud/find! svc :find-dict-type-by-id :dict_id dict-id))


(defn create-dict-type!
  "创建字典类型."
  [svc params]
  (crud/create! svc :create-dict-type!
                {:dict_name nil :dict_type nil :status nil :remark nil :create_by nil}
                params))


(defn update-dict-type!
  "更新字典类型."
  [svc params]
  (crud/update! svc :update-dict-type!
                {:dict_id nil :dict_name nil :dict_type nil :status nil
                 :remark nil :update_by nil}
                params))


(defn delete-dict-type!
  "删除字典类型. 类型下还有字典数据时不允许删除, 否则数据成孤儿, 下拉框取不到值."
  [svc dict-id]
  (let [dict-type (:dict_type (crud/find! svc :find-dict-type-by-id :dict_id dict-id))]
    (when (and dict-type
               (seq (crud/list! svc :list-dict-data {:dict_type nil :dict_label nil :status nil}
                                {:dict_type dict-type})))
      (throw (ex-info "该字典类型下存在字典数据, 不允许删除" {:status 400})))
    (crud/delete! svc :delete-dict-type! :dict_id dict-id)))


(defn list-dict-data
  "查询字典数据列表."
  [svc params]
  (crud/list! svc :list-dict-data
              {:dict_type nil :dict_label nil :status nil}
              params))


(defn find-dict-data-by-id
  "根据ID查询字典数据."
  [svc dict-code]
  (crud/find! svc :find-dict-data-by-id :dict_code dict-code))


(defn create-dict-data!
  "创建字典数据."
  [svc params]
  (crud/create! svc :create-dict-data!
                {:dict_sort nil :dict_label nil :dict_value nil :dict_type nil
                 :css_class nil :list_class nil :is_default nil :status nil
                 :remark nil :create_by nil}
                params))


(defn update-dict-data!
  "更新字典数据."
  [svc params]
  (crud/update! svc :update-dict-data!
                {:dict_code nil :dict_sort nil :dict_label nil :dict_value nil :dict_type nil
                 :css_class nil :list_class nil :is_default nil :status nil
                 :remark nil :update_by nil}
                params))


(defn delete-dict-data!
  "删除字典数据."
  [svc dict-code]
  (crud/delete! svc :delete-dict-data! :dict_code dict-code))