(ns com.ruoyi.domain.pms.delivery.unfreeze
  "B18 客户交期变更与项目解冻审批闭环 (本地侧).
   提交申请 -> 独立审批人批准后同事务更新项目计划完工日期, 并在勾选时恢复暂停项目.
   外部 OA 解冻回执仍待合同, 本地如实标注 not_configured."
  (:require
    [com.ruoyi.domain.pms.delivery.store :as d]
    [com.ruoyi.domain.pms.governance.store :as g]
    [com.ruoyi.domain.pms.kernel :as k]
    [com.ruoyi.domain.pms.rules :as r]))


(def kind
  "交付对象类型: 交期变更与项目解冻申请."
  "unfreeze")


(defn create!
  "创建交期变更/项目解冻申请 (允许在暂停状态下发起)."
  [svc actor id _ body]
  (k/mutate! svc actor id "pms:project:edit" body "delivery.unfreeze.created"
             {:allow-paused? true}
             (fn [q project]
               (g/input! body [:code :title :new_end_date :resume_project :reason :owner_id :evidence_ids])
               (let [new-end (g/date! body :new_end_date)]
                 (when (and (:start_date project) (neg? (compare new-end (:start_date project))))
                   (r/fail! 400 "新计划完工日期不能早于项目开始日期"))
                 (d/insert! q project actor kind
                            {:code (g/text! body :code 100)
                             :title (g/text! body :title 200)
                             :previous_end_date (:end_date project)
                             :new_end_date new-end
                             :previous_status (:status project)
                             :resume_project (boolean (:resume_project body))
                             :reason (g/text! body :reason 1000)
                             :owner_id (d/owner! q project (:owner_id body))
                             :evidence_ids (g/evidence! q project (vec (:evidence_ids body)) false)
                             :oa_sync_status "not_configured"}
                            "draft")))))


(defn submit!
  "提交独立审核 (允许在暂停状态下操作)."
  [svc actor id rid body]
  (k/mutate! svc actor id "pms:project:edit" body "delivery.unfreeze.submitted"
             {:allow-paused? true}
             (fn [q project]
               (g/input! body [:reviewer_id :evidence_ids])
               (d/submit! q project actor (d/record! q project kind rid) body))))


(defn- apply-project-update!
  "批准后同步更新项目完工日期, 并按需恢复暂停项目."
  [q project record reason]
  (let [cur (q :pms/project {:project_id (:project_id project)})]
    (q :pms/update-project!
       (assoc (select-keys cur [:project_id :project_no :name :customer :contract_no
                                :project_type :manager_id :dept_id :start_date :version])
              :end_date (:new_end_date record)))
    (when (and (:resume_project record) (= "paused" (:status cur)))
      (let [state (q :lifecycle/state {:project_id (:project_id cur)})
            target (or (:resume_status state) "execution")]
        (q :lifecycle/update-state! {:project_id (:project_id cur) :resume_status nil :paused_reason reason})
        (q :lifecycle/set-status! {:project_id (:project_id cur) :status target})))))


(defn decide!
  "独立审批人批准或驳回解冻申请; 批准后同事务生效并留存审计."
  [svc actor id rid body]
  (k/mutate! svc actor id "pms:quality:approve" body "delivery.unfreeze.decided"
             {:write? false :allow-paused? true}
             (fn [q project]
               (g/input! body [:decision :reason])
               (let [record (d/record! q project kind rid)
                     updated (d/decide! q project actor record body "approved")]
                 (when (= "approved" (:status updated))
                   (apply-project-update! q project record (:reason body)))
                 updated))))


(defn summary
  "只读统计交期变更与项目解冻申请状态分布."
  [rows]
  {:total (count rows)
   :draft (count (filter #(= "draft" (:status %)) rows))
   :in_review (count (filter #(= "in_review" (:status %)) rows))
   :approved (count (filter #(= "approved" (:status %)) rows))
   :rejected (count (filter #(= "rejected" (:status %)) rows))
   :oa_sync_status "not_configured"})
