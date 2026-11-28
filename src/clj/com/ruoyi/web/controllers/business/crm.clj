(ns com.ruoyi.web.controllers.business.crm
  "CRM 客户管理控制器."
  (:require
    [com.ruoyi.domain.business.crm :as crm]
    [com.ruoyi.web.controllers.business.util :as bu]
    [com.ruoyi.web.controllers.common :as common]
    [ring.util.response :as response]))


(defn- fail
  ([msg] (fail 500 msg))
  ([code msg]
   (-> (response/response {:code code :msg msg})
       (response/content-type "application/json"))))


(def wrap-err bu/wrap-err)


(defn- parse-id
  [request]
  (some-> (get-in request [:path-params :id]) Integer/parseInt))


(defn- current-user
  [request]
  (get-in request [:identity :user-name]))


(defn list-customers
  [{:keys [crm-service]} request]
  (wrap-err #(common/ok (crm/customer-list crm-service (bu/kquery request)))))


(defn get-customer
  [{:keys [crm-service]} request]
  (wrap-err #(if-let [c (crm/customer-get crm-service (parse-id request))]
               (common/ok c) (fail 404 "客户不存在"))))


(defn create-customer
  [{:keys [crm-service]} request]
  (wrap-err #(do (crm/customer-create crm-service (:body-params request) (current-user request)) (common/ok nil))))


(defn update-customer
  [{:keys [crm-service]} request]
  (wrap-err #(do (crm/customer-update crm-service (assoc (:body-params request) :customer_id (parse-id request)) (current-user request)) (common/ok nil))))


(defn delete-customer
  [{:keys [crm-service]} request]
  (wrap-err #(do (crm/customer-delete crm-service (parse-id request)) (common/ok nil))))
