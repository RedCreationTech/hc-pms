(ns com.ruoyi.domain.business.crm
  "CRM 客户管理领域服务."
  (:require
    [com.ruoyi.domain.business.paging :as paging]
    [integrant.core :as ig]))


(defmethod ig/init-key :app.business/crm-service
  [_ {:keys [query-fn db]}]
  {:query-fn query-fn :db db})


(defn customer-list
  [{:keys [query-fn]} params]
  (let [{:keys [offset size]} (paging/params params)
        p {:name (get params :name)
           :level (get params :level)
           :owner_id (paging/optional-id (get params :owner_id))
           :page_size size :offset offset}]
    {:rows (query-fn :crm/customer-list p)
     :total (:total (query-fn :crm/customer-count p))}))


(defn customer-get
  [{:keys [query-fn]} id]
  (query-fn :crm/find-customer-by-id {:customer_id id}))


(def ^:private customer-defaults
  "客户字段缺省值: 文本置空串, 等级与状态默认 1, 负责人置 0."
  {:name "" :phone "" :email "" :company "" :level "1" :source "" :owner_id 0
   :status "1" :remark ""})


(defn- customer-row
  "客户存库行: 按缺省表补齐所选字段, 再挂操作人(创建/更新键不同)."
  [params user op-key]
  (assoc (reduce-kv (fn [m k d] (assoc m k (or (get params k) d))) {} customer-defaults)
         op-key (or user "")))


(defn customer-create
  [{:keys [query-fn]} params user]
  (query-fn :crm/insert-customer (customer-row params user :create_by)))


(defn customer-update
  [{:keys [query-fn]} params user]
  (query-fn :crm/update-customer (assoc (customer-row params user :update_by)
                                        :customer_id (:customer_id params))))


(defn customer-delete
  [{:keys [query-fn]} id]
  (query-fn :crm/delete-customer {:customer_id id}))
