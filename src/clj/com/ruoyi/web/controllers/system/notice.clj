(ns com.ruoyi.web.controllers.system.notice
  "通知公告控制器."
  (:require
   [clojure.string :as str]
   [com.ruoyi.web.controllers.common :as common]
   [ring.util.response :as response]))



(defn- parse-int
  "将字符串解析为整数."
  [v]
  (when v (Integer/parseInt v)))


(defn list-notices
  "查询通知公告列表."
  [{:keys [query-fn]} request]
  (let [params (:query-params request)
        page (or (parse-int (get params "page")) 1)
        size (or (parse-int (get params "size")) 10)
        offset (* (dec page) size)
        query-params {:notice_name (get params "notice_name")
                      :notice_type (get params "notice_type")
                      :create_by   (get params "create_by")
                      :page_size   size
                      :offset      offset}
        rows (query-fn :list-notices query-params)
        total (query-fn :count-notices query-params)]
    (common/ok {:rows rows :total (:total total)})))


(defn get-notice
  "获取通知公告详情."
  [{:keys [query-fn]} request]
  (let [notice-id (parse-int (get-in request [:path-params :id]))]
    (if-let [notice (query-fn :find-notice-by-id {:notice_id notice-id} {:result-set-fn first})]
      (common/ok notice)
      (common/fail "通知公告不存在"))))


(defn create-notice
  "新增通知公告."
  [{:keys [query-fn]} request]
  (try
    (let [body (:body-params request)
          identity (:identity request)
          ;; 空字符串表单值会被 muuntaja 解析为 nil,需用 or 兜底避免 NOT NULL 约束失败
          params {:notice_name (or (:notice_name body) "")
                  :notice_type (or (:notice_type body) "1")
                  :status      (or (:status body) "0")
                  :create_by   (or (:user-name identity) "")
                  :notice_content (or (:notice_content body) "")
                  :remark      (or (:remark body) "")}]
      ;; 标题只填空白 (如 "   ") 也不能落库, 与前端必填校验保持一致
      (if (str/blank? (:notice_name body))
        (common/fail "公告标题不能为空")
        (do
          (query-fn :create-notice! params)
          (common/ok "创建成功"))))
    (catch Exception e (common/fail (.getMessage e)))))


(defn update-notice
  "更新通知公告."
  [{:keys [query-fn]} request]
  (try
    (let [notice-id (parse-int (get-in request [:path-params :id]))
          body (:body-params request)
          params {:notice_id   notice-id
                  :notice_name (or (:notice_name body) "")
                  :notice_type (or (:notice_type body) "1")
                  :status      (or (:status body) "0")
                  :notice_content (or (:notice_content body) "")
                  :update_by   (or (get-in request [:identity :user-name]) "")
                  :remark      (or (:remark body) "")}]
      (if (and (contains? body :notice_name) (str/blank? (:notice_name body)))
        (common/fail "公告标题不能为空")
        (do
          (query-fn :update-notice! params)
          (common/ok "更新成功"))))
    (catch Exception e (common/fail (.getMessage e)))))


(defn delete-notice
  "删除通知公告."
  [{:keys [query-fn]} request]
  (let [notice-id (parse-int (get-in request [:path-params :id]))]
    (query-fn :delete-notice! {:notice_id notice-id})
    (common/ok 200 "删除成功" {})))
