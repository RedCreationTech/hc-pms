(ns com.ruoyi.web.controllers.ai
  "AI 工作台与 MCP 管理控制器."
  (:require
    [com.ruoyi.domain.ai.provider :as provider]
    [com.ruoyi.domain.ai.service :as ai-service]
    [com.ruoyi.web.controllers.common :as common]))


(defn- actor-of
  [request]
  (:actor request))


(defn- user-id-of
  [request]
  (or (get-in request [:actor :user_id])
      (get-in request [:identity :user-id])))


(defn- run-guarded
  [f]
  (try
    (common/ok (f))
    (catch clojure.lang.ExceptionInfo e
      (let [st (or (:status (ex-data e)) 400)]
        (common/fail st (.getMessage e))))
    (catch Exception e
      (common/fail 500 (.getMessage e)))))


(defn- request-endpoint
  [request]
  (let [scheme (name (or (:scheme request) :http))
        host (or (get-in request [:headers "host"])
                 (str (:server-name request "localhost") ":" (:server-port request 3000)))]
    (str scheme "://" host "/api/mcp")))


(defn list-sessions
  [{:keys [ai-service]} request]
  (run-guarded #(ai-service/list-sessions ai-service (user-id-of request))))


(defn create-session
  [{:keys [ai-service]} request]
  (run-guarded #(ai-service/create-session! ai-service (user-id-of request) (or (:body-params request) {}))))


(defn delete-session
  [{:keys [ai-service]} request]
  (run-guarded (fn []
                 (let [sid (parse-long (get-in request [:path-params :id]))]
                   (ai-service/delete-session! ai-service (user-id-of request) sid)
                   "删除成功"))))


(defn list-messages
  [{:keys [ai-service]} request]
  (run-guarded (fn []
                 (let [sid (parse-long (get-in request [:path-params :id]))]
                   (ai-service/list-messages ai-service (user-id-of request) sid)))))


(defn chat
  [{:keys [ai-service]} request]
  (run-guarded #(ai-service/chat! ai-service (actor-of request) (or (:body-params request) {}))))


(defn confirm-action
  [{:keys [ai-service]} request]
  (run-guarded (fn []
                 (let [mid (parse-long (get-in request [:path-params :id]))]
                   (ai-service/confirm-action! ai-service (actor-of request) mid)))))


(defn reject-action
  [{:keys [ai-service]} request]
  (run-guarded (fn []
                 (let [mid (parse-long (get-in request [:path-params :id]))]
                   (ai-service/reject-action! ai-service (actor-of request) mid)))))


(defn active-provider
  [{:keys [ai-service]} _request]
  (run-guarded #(let [p (provider/resolve-active-provider (:query-fn ai-service) (:llm-defaults ai-service) nil)]
                  (provider/sanitize-provider p))))


(defn list-tools
  [{:keys [ai-service]} request]
  (run-guarded #(ai-service/list-visible-tools ai-service (actor-of request))))


(defn guide
  [{:keys [ai-service]} request]
  (run-guarded #(ai-service/mcp-guide ai-service (actor-of request) (request-endpoint request))))


(defn debug-invoke
  [{:keys [ai-service]} request]
  (run-guarded (fn []
                 (let [{:keys [tool_name arguments]} (:body-params request)]
                   (ai-service/debug-invoke-tool! ai-service (actor-of request) tool_name arguments)))))


(defn list-logs
  [{:keys [ai-service]} request]
  (run-guarded #(ai-service/list-tool-logs ai-service (or (:params request) {}))))


(defn list-providers
  [{:keys [ai-service]} _request]
  (run-guarded #(provider/list-providers (:query-fn ai-service))))


(defn create-provider
  [{:keys [ai-service]} request]
  (run-guarded #(provider/create-provider! (:query-fn ai-service) (:db ai-service)
                                           (:identity request) (or (:body-params request) {}))))


(defn update-provider
  [{:keys [ai-service]} request]
  (run-guarded (fn []
                 (let [pid (parse-long (get-in request [:path-params :id]))]
                   (provider/update-provider! (:query-fn ai-service) (:identity request)
                                              pid (or (:body-params request) {}))))))


(defn delete-provider
  [{:keys [ai-service]} request]
  (run-guarded (fn []
                 (let [pid (parse-long (get-in request [:path-params :id]))]
                   (provider/delete-provider! (:query-fn ai-service) pid)
                   "删除成功"))))


(defn test-provider
  [{:keys [ai-service]} request]
  (run-guarded (fn []
                 (let [pid (parse-long (get-in request [:path-params :id]))]
                   (provider/test-provider! (:query-fn ai-service) pid)))))
