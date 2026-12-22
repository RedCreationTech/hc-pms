(ns com.ruoyi.domain.pms.delivery
  "交付执行工作台,受控业务命令及收尾阻塞检查."
  (:require
    [com.ruoyi.domain.pms.delivery.direct-ship :as direct-ship]
    [com.ruoyi.domain.pms.delivery.export-request :as export-request]
    [com.ruoyi.domain.pms.delivery.fieldwork :as fieldwork]
    [com.ruoyi.domain.pms.delivery.materials :as materials]
    [com.ruoyi.domain.pms.delivery.order-match :as order-match]
    [com.ruoyi.domain.pms.delivery.procurement :as procurement]
    [com.ruoyi.domain.pms.delivery.production :as production]
    [com.ruoyi.domain.pms.delivery.shipping :as shipping]
    [com.ruoyi.domain.pms.delivery.unfreeze :as unfreeze]
    [com.ruoyi.domain.pms.delivery.store :as d]
    [com.ruoyi.domain.pms.governance.store :as g]
    [com.ruoyi.domain.pms.kernel :as k]
    [com.ruoyi.domain.pms.rules :as r])
  (:import
    (java.time
      LocalDate)))


(def sections
  "交付工作台类型集合."
  {:material_requests "material" :direct_ships "direct-ship" :boms "bom" :assemblies "assembly"
   :tests "test" :shipments "shipment" :service_cases "service"
   :surveys "survey" :handovers "handover" :site_tasks "site-task"
   :order_matches "order-match" :procurements "procurement"
   :export_requests "export-request" :unfreezes "unfreeze"})


(defn- quality-blockers
  "逐装配和适用试验类型检查正式批准结果."
  [q project config assemblies]
  (for [assembly assemblies type (:required_test_types config)
        :when (not (production/type-approved? q project (:id assembly) type))]
    (str "装配 " (:code assembly) " 缺少已批准 " type " 试验")))


(defn- material-blockers
  "未配置 BOM 齐套阶段, 或没有已冻结并就绪的 BOM."
  [stages boms]
  (when (and (stages "materials") (not-any? #(= "ready" (:status %)) boms))
    ["缺少已冻结并实际齐套的BOM"]))


(defn- assembly-blockers
  "装配/质量阶段缺记录, 与未独立交检通过的装配 (逐条提示不受 stage 门控)."
  [stages assemblies]
  (concat
    (when (and (or (stages "assembly") (stages "quality")) (empty? assemblies))
      ["缺少实际装配交检记录"])
    (for [assembly assemblies :when (not= "approved" (:status assembly))]
      (str "装配尚未独立交检通过: " (:code assembly)))))


(defn- shipment-blockers
  "发运阶段缺记录, 未完整签收的发运单, 与未随单交付的装配 (逐条签收提示不受 stage 门控)."
  [stages assemblies shipments received]
  (concat
    (when (and (stages "shipment") (empty? shipments)) ["缺少真实发运及签收记录"])
    (for [shipment shipments :when (not= "received" (:status shipment))]
      (str "发运单尚未完整签收: " (:code shipment)))
    (when (stages "shipment")
      (for [assembly assemblies :when (not-any? #(some #{(:id assembly)} (:assembly_ids %)) received)]
        (str "装配范围尚未完整交付: " (:code assembly))))))


(defn- service-blockers
  "尚未独立关闭的售后异常."
  [services]
  (for [service services :when (not= "closed" (:status service))]
    (str "售后异常尚未独立关闭: " (:title service))))


(defn- handover-g7-info
  "读取项目内 G7 交底关口模板与实例状态 (B14 联动)."
  [q project]
  (let [tpls (filterv #(= "handover" (:gate_type %)) (g/records q project "gate-template"))
        tpl-ids (set (map :id tpls))
        gates (filterv #(or (= "handover" (:gate_type %)) (contains? tpl-ids (:template_id %)))
                       (g/records q project "gate"))
        passed? (boolean (some #(contains? #{"approved" "waived"} (:status %)) gates))
        latest (last (sort-by :updated_at gates))]
    {:has_template (boolean (seq tpls))
     :required (boolean (some :required tpls))
     :status (cond passed? "approved" latest (:status latest) (seq tpls) "not_started" :else "none")
     :passed passed?}))


(defn- handover-blockers
  "配置要求交底时仍未完成的交底记录及未放行的必填 G7 交底关口."
  [q project config]
  (let [g7 (handover-g7-info q project)]
    (concat
      (when (:handover_required config)
        (for [handover (d/records q project "handover") :when (= "open" (:status handover))]
          (str "交底尚未完成: " (:code handover))))
      (when (and (:has_template g7) (:required g7) (not (:passed g7)))
        ["项目交底 Gate (G7) 尚未批准放行"]))))


(defn closure-blockers
  "返回完整交付链仍未完成的必要事实,不把未接入外部系统算作已同步."
  [q project]
  (let [config (d/configuration q project) stages (set (:required_stages config))
        boms (d/records q project "bom") assemblies (d/records q project "assembly")
        shipments (d/records q project "shipment") services (d/records q project "service")
        received (filter #(= "received" (:status %)) shipments)]
    (vec (concat
           (material-blockers stages boms)
           (assembly-blockers stages assemblies)
           (when (stages "quality") (quality-blockers q project config assemblies))
           (shipment-blockers stages assemblies shipments received)
           (service-blockers services)
           (fieldwork/survey-blockers q project config)
           (handover-blockers q project config)))))


(defn member-removal-blockers
  "保护尚在执行或等待确认的责任人与指定审批人."
  [q project uid]
  (let [active (remove #(contains? #{"approved" "ready" "received" "closed"} (:status %))
                       (mapcat #(d/records q project %) (vals sections)))]
    (cond-> []
      (some #(= uid (:owner_id %)) active) (conj "该成员仍负责未完成的交付执行记录")
      (some #(= uid (:reviewer_id %)) active) (conj "该成员仍是未完成交付执行记录的指定审批人"))))


(defn- task-links
  "按来源任务归集其发起的申请/交付记录状态, 供任务侧回看结果 (D03 回到来源任务)."
  [data]
  (->> (concat (:material_requests data) (:direct_ships data) (:surveys data)
               (:assemblies data) (:tests data) (:shipments data))
       (filter :task_id)
       (group-by :task_id)
       (map (fn [[task-id rows]] [task-id (mapv #(select-keys % [:id :kind :code :title :status :request_type]) rows)]))
       (into {})))


(defn- attach-blueprint-summaries
  "挂接 A06/D07/E06/B18/B14 只读汇总与 G7 联动状态."
  [m q project g7]
  (assoc m
         :order_match_summary (order-match/summary (:order_matches m))
         :procurement_summary (procurement/summary (:procurements m))
         :export_request_summary (export-request/summary (:export_requests m))
         :unfreeze_summary (unfreeze/summary (:unfreezes m))
         :handover_g7 g7
         :handovers (mapv #(assoc % :gate_g7_status (:status g7) :gate_g7_passed (:passed g7))
                          (:handovers m))))


(defn- enrich-delivery
  "富化各交付集合的只读派生指标与汇总."
  [data q project config today]
  (let [issues (g/records q project "issue")
        blocker-free? (not-any? #(and (= "blocker" (:severity %)) (not= "closed" (:status %))) issues)
        remediation (fieldwork/remediation-rollup-by-test issues)
        types (remove #{"SAT"} (:required_test_types config))
        fat-ok? (fn [s] (every? (fn [rid] (every? #(production/type-approved? q project rid %) types)) (:assembly_ids s)))
        g7 (handover-g7-info q project)]
    (-> data
        (update :surveys #(mapv (partial fieldwork/survey-read-model today) %))
        (update :assemblies #(mapv fieldwork/assembly-read-model %))
        (update :shipments #(mapv (fn [s] (fieldwork/shipment-read-model config (fat-ok? s) blocker-free? s)) %))
        (update :handovers #(mapv (partial fieldwork/handover-read-model today) %))
        (update :service_cases #(mapv (partial fieldwork/service-read-model today) %))
        (update :site_tasks #(mapv (partial fieldwork/site-task-read-model today) %))
        (update :procurements #(mapv (partial procurement/read-model today) %))
        (update :tests #(mapv (comp (partial fieldwork/test-remediation-read-model remediation)
                                    fieldwork/test-execution-read-model) %))
        fieldwork/attach-site-task-progress fieldwork/attach-assembly-execution-progress
        fieldwork/attach-preship-readiness fieldwork/attach-shipment-closure
        fieldwork/attach-handover-timeliness fieldwork/attach-survey-closure
        fieldwork/attach-service-closure fieldwork/attach-service-turnaround
        fieldwork/attach-test-execution fieldwork/attach-test-remediation-closure
        (attach-blueprint-summaries q project g7))))


(defn workspace
  "读取实际交付对象, 只读派生指标和明确的未接入外部同步状态."
  [svc actor id]
  (k/read! svc actor id "pms:project:query"
           (fn [q project]
             (let [config (d/configuration q project)
                   data (into {} (for [[section kind] sections] [section (d/records q project kind)]))
                   tasks (vec (q :planning/tasks {:project_id (:project_id project)}))
                   nodes (vec (q :pms/nodes {:project_id (:project_id project)}))]
               (-> (enrich-delivery data q project config (LocalDate/now))
                   (assoc :configuration config :project_version (:version project)
                          :blockers (closure-blockers q project) :external_sync_status "not_configured"
                          :kitting_rollup (materials/kitting-rollup (:boms data) tasks nodes)
                          :material_approval_summary (materials/material-approval-summary (:material_requests data) (:boms data))
                          :direct_ship_summary (direct-ship/direct-ship-summary q project (:direct_ships data))
                          :direct_ship_ledgers (direct-ship/ledgers q project (:direct_ships data))
                          :task_links (task-links data)
                          :assembly_steps fieldwork/assembly-steps))))))


(def commands
  "交付工作流固定命令,没有任意payload CRUD入口."
  {[:material-requests :create] materials/create-request! [:material-requests :submit] materials/submit-request!
   [:material-requests :decision] materials/decide-request! [:boms :create] materials/create-bom!
   [:boms :freeze] materials/freeze! [:boms :decision] materials/decide-bom! [:boms :kit] materials/kit!
   [:assemblies :create] production/create-assembly! [:assemblies :start] production/start!
   [:assemblies :submit] production/submit-assembly! [:assemblies :decision] production/decide-assembly!
   [:tests :create] production/create-test! [:tests :results] production/record-results!
   [:tests :submit] production/submit-test! [:tests :decision] production/decide-test!
   [:shipments :create] shipping/create-shipment! [:shipments :submit] shipping/submit-shipment!
   [:shipments :decision] shipping/decide-shipment! [:shipments :dispatch] shipping/dispatch!
   [:shipments :receipt] shipping/receipt! [:service-cases :create] shipping/create-service!
   [:direct-ships :create] direct-ship/create! [:direct-ships :update] direct-ship/update!
   [:direct-ships :submit] direct-ship/submit! [:direct-ships :decision] direct-ship/decide!
   [:service-cases :resolve] shipping/resolve-service! [:service-cases :decision] shipping/decide-service!
   [:surveys :create] fieldwork/create-survey! [:surveys :submit] fieldwork/submit-survey!
   [:surveys :decision] fieldwork/decide-survey!
   [:assemblies :steps] fieldwork/record-step!
   [:shipments :conditions] fieldwork/confirm-conditions!
   [:handovers :complete] fieldwork/complete-handover!
   [:site-tasks :start] fieldwork/start-site-task! [:site-tasks :complete] fieldwork/complete-site-task!
   [:order-matches :create] order-match/create! [:order-matches :confirm] order-match/confirm!
   [:procurements :create] procurement/create! [:procurements :feedback] procurement/feedback!
   [:export-requests :create] export-request/create! [:export-requests :submit] export-request/submit!
   [:export-requests :decision] export-request/decide!
   [:unfreezes :create] unfreeze/create! [:unfreezes :submit] unfreeze/submit!
   [:unfreezes :decision] unfreeze/decide!})


(defn command!
  "将明确HTTP动作分派给相应业务状态机."
  [svc actor id resource action rid body]
  (if (= [resource action] [:configuration :update]) (d/configure! svc actor id body)
      (if-let [command (get commands [resource action])] (command svc actor id rid body)
              (r/fail! 404 "交付命令不存在"))))
