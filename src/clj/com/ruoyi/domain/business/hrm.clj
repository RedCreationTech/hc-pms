(ns com.ruoyi.domain.business.hrm
  "HRM 人力资源领域服务."
  (:require
    [com.ruoyi.domain.business.paging :as paging]
    [integrant.core :as ig]))


(defmethod ig/init-key :app.business/hrm-service
  [_ {:keys [query-fn db]}]
  {:query-fn query-fn :db db})


(defn employee-list
  [{:keys [query-fn]} params]
  (let [{:keys [offset size]} (paging/params params)
        p {:name (get params :name)
           :dept_id (paging/optional-id (get params :dept_id))
           :status (get params :status)
           :page_size size :offset offset}]
    {:rows (query-fn :hrm/employee-list p)
     :total (:total (query-fn :hrm/employee-count p))}))


(defn employee-get
  [{:keys [query-fn]} id]
  (query-fn :hrm/find-employee-by-id {:employee_id id}))


(def ^:private employee-defaults
  "员工字段缺省值: 文本置空串, 部门/岗位/基本工资置 0, 性别与在职状态默认常规值."
  {:emp_no "" :name "" :dept_id 0 :post_id 0 :gender "0" :phone "" :email ""
   :id_card "" :status "1" :salary_base 0 :remark ""})


(defn- employee-row
  "员工存库行: 按缺省表补齐所选字段, 再挂入职日期与操作人(创建/更新键不同)."
  [params user op-key]
  (assoc (reduce-kv (fn [m k d] (assoc m k (or (get params k) d))) {} employee-defaults)
         :hire_date (:hire_date params)
         op-key (or user "")))


(defn employee-create
  [{:keys [query-fn]} params user]
  (query-fn :hrm/insert-employee (employee-row params user :create_by)))


(defn employee-update
  [{:keys [query-fn]} params user]
  (query-fn :hrm/update-employee (assoc (employee-row params user :update_by)
                                       :employee_id (:employee_id params))))


(defn employee-delete
  [{:keys [query-fn]} id]
  (query-fn :hrm/delete-employee {:employee_id id}))
