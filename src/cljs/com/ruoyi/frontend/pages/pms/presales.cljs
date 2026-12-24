(ns com.ruoyi.frontend.pages.pms.presales
  "售前资料交接 (A04): 按项目产品线选用生效的应交资料清单, 逐项登记已收资料与同项目文档版本证据;
   缺必交项阻断提交并可登记退回意见, 齐备后由指定独立审核人批准.
   来源 CRM/OA 只作来源标注, 外部回执未对接时如实显示待合同."
  (:require
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.pms.presales-forms :as pf]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [com.ruoyi.frontend.pages.pms.widgets :as w]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def status-labels
  {"pending" "待补交" "submitted" "已提交" "returned" "已退回" "approved" "已批准"})


(def status-colors
  {"pending" "blue" "submitted" "orange" "returned" "red" "approved" "green"})


(def source-labels
  {"local" "本地登记" "crm" "CRM 来源" "oa" "OA 来源"})


(defn- summary-row
  "交接汇总: 待补交/已提交/已退回/已批准与累计缺料."
  [{:keys [summary]}]
  (let [pending (:pending summary 0)
        submitted (get-in summary [:submitted] 0)
        returned (:returned summary 0)
        approved (:approved summary 0)]
    [antd/space {:size 24 :wrap true}
     [antd/tag {:color (if (pos? pending) "blue" "default")} (str "待补交 " pending)]
     [antd/tag {:color (if (pos? submitted) "orange" "default")} (str "已提交 " submitted)]
     [antd/tag {:color (if (pos? returned) "red" "default")} (str "已退回 " returned)]
     [antd/tag {:color (if (pos? approved) "green" "default")} (str "已批准 " approved)]
     (if (seq (:missing_all summary))
       [antd/tag {:color "red"} (str "累计缺料 " (str/join " / " (:missing_all summary)))]
       [antd/tag {:color "green"} "当前无缺料"])]))


(defn- checklist-panel
  "当前产品线生效的应交资料清单; 按当前交接记录已收资料动态翻转为绿色齐备或红色必交缺料."
  [{:keys [product_line checklist checklist_missing required_docs rows]}]
  (let [received-set (set (mapcat #(map :name (:items %)) rows))
        total-req (count required_docs)
        done-req (count (filter #(contains? received-set %) required_docs))
        all-ready? (and (pos? total-req) (= done-req total-req))]
    [shared/panel "产品线应交资料"
     (if checklist
       (str "产品线 " product_line " 生效清单 " (:code checklist) " 第 " (:revision checklist) " 版")
       (str "产品线 " (or product_line "未填写合同号") " 尚未发布应交清单, 不臆造必交项"))
     (when checklist
       [antd/space {:size 8}
        (when (pos? total-req)
          [antd/tag {:color (if all-ready? "green" (if (pos? done-req) "orange" "red"))}
           (if all-ready?
             (str "必交已齐备 " done-req "/" total-req)
             (str "已收 " done-req "/" total-req))])
        [antd/tag (str "清单 " (:code checklist))]])
     [:div {:style {:display "flex" :gap 8 :flexWrap "wrap"}}
      (if (seq required_docs)
        (for [doc required_docs]
          (let [got? (contains? received-set doc)]
            ^{:key doc}
            [antd/tag {:color (if got? "green" "red")}
             (str (if got? "✓ 已齐备: " "必交: ") doc)]))
        [antd/tag {:color "default"} (if checklist_missing "未发布清单" "清单未要求必交资料")])]]))


(defn- row-actions
  "按记录状态与当前账号权限决定可执行操作."
  [row {:keys [can-edit? can-review? current-user-id]}]
  (let [status (:status row)
        self-submitted? (and current-user-id (= (str current-user-id) (str (:submitted_by row))))
        reviewer-match? (or (nil? (:reviewer_id row))
                            (nil? current-user-id)
                            (= (str current-user-id) (str (:reviewer_id row))))]
    (cond
      (and can-edit? (= "pending" status)) [["维护资料" :update] ["提交评审" :submit]]
      (and can-edit? (= "returned" status)) [["补交资料" :update] ["提交评审" :submit]]
      (and can-review? (= "submitted" status) (not self-submitted?) reviewer-match?)
      [["批准" :approve] ["退回" :return]]
      :else [])))


(defn- rows-table
  "交接记录表: 缺料与齐套由服务端只读派生, 操作按状态与权限放出."
  [rows busy? ctx on-action]
  (let [columns
        [{:title "标题" :dataIndex "title" :width 220}
         {:title "来源" :dataIndex "source" :width 110
          :render (fn [v] (r/as-element [antd/tag (get source-labels v v)]))}
         {:title "外部回执" :dataIndex "source_sync" :width 120
          :render (fn [v] (r/as-element
                            (if (= "not_configured" v)
                              [antd/tag {:color "orange"} "待合同"]
                              [antd/tag {:color "default"} "本地"])))}
         {:title "已收/应交" :width 120
          :render (fn [_ row] (str (count (aget row "items")) " / " (aget row "required_count")))}
         {:title "缺料" :dataIndex "rule_missing" :width 180
          :render (fn [v]
                    (let [missing (js->clj v)]
                      (r/as-element (if (seq missing)
                                      [antd/tag {:color "red"} (str/join ", " missing)]
                                      [antd/tag {:color "green"} "齐备"]))))}
         {:title "状态" :dataIndex "status" :width 100
          :render (fn [v] (r/as-element [antd/tag {:color (get status-colors v "default")}
                                         (get status-labels v v)]))}
         {:title "操作" :width 260
          :render (fn [_ raw]
                    (let [row (js->clj raw :keywordize-keys true)
                          btns (row-actions row ctx)]
                      (r/as-element
                        (into [:div {:style {:display "flex" :gap 4 :flexWrap "wrap"}}]
                              (for [[label act] btns]
                                ^{:key label}
                                 [antd/button {:size "small" :disabled busy?
                                              :type (when (or (and (= :submit act) (:rule_complete row))
                                                              (and (= :update act) (not (:rule_complete row)))
                                                              (= :approve act))
                                                      "primary")
                                              :on-click #(on-action row act)}
                                 label])))))}]]
    [antd/table {:size "small" :pagination false :rowKey "id" :scroll {:x 900}
                 :locale {:emptyText "暂无交接记录"}
                 :dataSource (clj->js (vec rows))
                 :columns (clj->js columns)}]))


(defn- submit-form
  "提交评审表单: 选择独立审核人并附说明 (自动排除当前提交人本人)."
  [users current-user-id on-submit on-close busy?]
  (let [[form] (antd/form-use-form)
        user-opts (w/user-options (remove #(= (str (:user_id %)) (str current-user-id)) users))]
    [antd/modal {:title "提交交接评审" :open true :onCancel on-close :okText "提交"
                 :cancelText "返回" :confirmLoading busy?
                 :onOk (fn []
                         (-> (.validateFields form)
                             (.then (fn [values]
                                      (on-submit (js->clj values :keywordize-keys true)))
                                    (fn [_] nil))))}
     [antd/form {:form form :layout "vertical"}
      [antd/form-item {:name "reviewer_id" :label "独立审核人"
                       :rules [{:required true :message "请选择独立审核人"}]}
       (if (seq user-opts)
         [antd/select {:options user-opts :showSearch true :optionFilterProp "label"
                       :placeholder "选择独立审核人"}]
         [antd/input-number {:min 1 :style {:width "100%"}}])]
      [antd/form-item {:name "reason" :label "说明"}
       [antd/text-area {:rows 3 :maxLength 500}]]]]))


(defn- presales-modals
  "根据弹窗状态渲染新建/维护、提审或审核意见弹窗."
  [{:keys [dialog set-dialog! data users docs busy? run-url!]}]
  (let [close! #(set-dialog! nil)
        ver (:version data)]
    (case (:type dialog)
      :create [pf/handover-modal {:record nil :checklist (:checklist data) :users users :documents docs :busy? busy?
                                  :on-close close!
                                  :on-submit (fn [payload] (run-url! "" (assoc payload :version ver) close! "交接记录已创建"))}]
      :update [pf/handover-modal {:record (:row dialog) :checklist (:checklist data) :users users :documents docs :busy? busy?
                                  :on-close close!
                                  :on-submit (fn [payload] (run-url! (str "/" (:id (:row dialog))) (assoc payload :version ver) close! "交接资料已更新"))}]
      :submit [submit-form users (:current-user-id dialog)
               (fn [{:keys [reviewer_id reason]}]
                 (run-url! (str "/" (:id (:row dialog)) "/submit")
                           {:reviewer_id reviewer_id :reason reason :version ver} close! "已提交独立评审"))
               close! busy?]
      (:approve :return) [pf/reason-modal {:action (:type dialog) :busy? busy? :on-close close!
                                           :on-submit (fn [reason]
                                                        (let [suffix (if (= :approve (:type dialog)) "/approve" "/return")
                                                              msg (if (= :approve (:type dialog)) "已批准交接" "已退回补交")]
                                                          (run-url! (str "/" (:id (:row dialog)) suffix)
                                                                    {:reason reason :version ver} close! msg)))}]
      nil)))


(defn- presales-view
  "售前资料交接主界面; project 提供项目标识, 版本随每次写入携带."
  [resource id users current-user-id]
  (let [{:keys [data refresh!]} resource
        gov-res (shared/use-resource (when id (str "/projects/" id "/governance")) {} [id (:version data)])
        docs (get-in gov-res [:data :documents] [])
        can-edit? (shared/use-permission "pms:project:edit")
        can-review? (shared/use-permission "pms:project:query")
        [busy? set-busy!] (hooks/use-state false)
        [error set-error!] (hooks/use-state nil)
        [dialog set-dialog!] (hooks/use-state nil)
        run-url! (fn [suffix payload on-ok msg]
                   (set-busy! true)
                   (shared/request! :post (str "/projects/" id "/presales" suffix) payload
                                    (fn [_] (set-busy! false) (set-error! nil) (when on-ok (on-ok))
                                      (antd/success! msg) (refresh!))
                                    (fn [err] (set-busy! false) (set-error! err))))
        ctx {:can-edit? can-edit? :can-review? can-review? :current-user-id current-user-id}]
    [:div
     (when error [antd/alert {:type "error" :showIcon true :message error :style {:marginBottom 16}}])
     [w/resource-view resource
      (fn [d]
        [:div
         [summary-row d] [:div {:style {:height 12}}]
         [checklist-panel d] [:div {:style {:height 12}}]
         [shared/panel "交接记录" "已收资料须绑定同项目文档版本作为证据; 清单外资料不接受登记"
          (when can-edit?
            [antd/button {:type "primary" :on-click #(set-dialog! {:type :create})} "新建交接记录"])
          [rows-table (:rows d) busy? ctx (fn [row act] (set-dialog! {:type act :row row}))]]])]
     [presales-modals {:dialog (when dialog (assoc dialog :current-user-id current-user-id))
                       :set-dialog! set-dialog! :data data
                       :users users :docs docs :busy? busy? :run-url! run-url!}]]))


(defn presales-workspace
  "项目工作台内的售前资料交接页签; 成功写入后刷新项目统一版本."
  [project revision changed! & [options]]
  (let [id (:project_id project)
        resource (shared/use-resource (str "/projects/" id "/presales") {} [(:status project) revision])]
    [presales-view (assoc resource :refresh! #(do ((:refresh! resource)) (changed!)))
     id (:users options) (:currentUserId options)]))


(defn- project-presales-body
  [project options refresh-projects!]
  (let [id (:project_id project)
        resource (shared/use-resource (str "/projects/" id "/presales") {} [id (:version project)])]
    [presales-view (assoc resource :refresh! #(do ((:refresh! resource)) (refresh-projects!)))
     id (:users options) (:currentUserId options)]))


(defn presales-page
  "侧边栏独立入口: 选择授权项目查看并办理售前资料交接."
  []
  (let [projects-res (shared/use-resource "/projects" {:page 1 :size 50} [])
        options-res (shared/use-resource "/options" {} [])
        rows (get-in projects-res [:data :rows] [])
        [selected-id set-selected-id!] (hooks/use-state nil)
        active-project (or (some #(when (= selected-id (:project_id %)) %) rows) (first rows))]
    [:div {:style {:padding 24}}
     [shared/page-heading "PROJECT MANAGEMENT" "售前资料交接"
      "按项目产品线核对售前应交资料清单、缺料退回补交与独立审批"
      [antd/button {:on-click #((:refresh! projects-res))} "刷新"]]
     [w/resource-view projects-res
      (fn [_]
        (if (empty? rows)
          [shared/empty-state "当前暂无可管理的项目，请先在项目台账创建项目" nil]
          [:div {:style {:display "grid" :gap 16}}
           [shared/panel "选择项目" "切换查看不同项目的售前资料交接状态" nil
            [antd/select {:value (:project_id active-project)
                          :showSearch true :optionFilterProp "label"
                          :style {:width "min(460px, 100%)"}
                          :options (mapv #(hash-map :value (:project_id %)
                                                    :label (str (:name %) " (" (:project_no %) ")")) rows)
                          :onChange set-selected-id!}]]
           (when active-project
             [project-presales-body active-project (:data options-res) (:refresh! projects-res)])]))]]))
