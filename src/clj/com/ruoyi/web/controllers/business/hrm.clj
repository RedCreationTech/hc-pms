(ns com.ruoyi.web.controllers.business.hrm
  "HRM 人力资源控制器."
  (:require
    [com.ruoyi.domain.business.hrm :as hrm]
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


(defn list-employees
  [{:keys [hrm-service]} request]
  (wrap-err #(common/ok (hrm/employee-list hrm-service (bu/kquery request)))))


(defn get-employee
  [{:keys [hrm-service]} request]
  (wrap-err #(if-let [e (hrm/employee-get hrm-service (parse-id request))]
               (common/ok e) (fail 404 "员工不存在"))))


(defn create-employee
  [{:keys [hrm-service]} request]
  (wrap-err #(do (hrm/employee-create hrm-service (:body-params request) (current-user request))
                 (common/ok nil))))


(defn update-employee
  [{:keys [hrm-service]} request]
  (wrap-err #(do (hrm/employee-update hrm-service (assoc (:body-params request) :employee_id (parse-id request)) (current-user request))
                 (common/ok nil))))


(defn delete-employee
  [{:keys [hrm-service]} request]
  (wrap-err #(do (hrm/employee-delete hrm-service (parse-id request)) (common/ok nil))))
