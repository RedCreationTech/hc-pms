(ns com.ruoyi.frontend.pages.pms.presales-forms
  "售前资料交接表单弹窗: 新建/维护交接资料(绑定项目文档版本)与审核意见弹窗."
  (:require
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.pms.widgets :as w]
    [reagent.hooks :as hooks]))


(defn- checklist-doc-names
  "从生效清单提取必交与可选资料名称."
  [checklist]
  (let [req (vec (:required_docs checklist))
        opt (vec (:optional_docs checklist))]
    {:required req :optional opt :all (vec (distinct (concat req opt)))}))


(defn- initial-items-map
  "将现有交接记录的 items 列表转为 {资料名 [doc_id ...]} 映射."
  [record]
  (reduce (fn [acc item]
            (assoc acc (:name item) (vec (:document_ids item))))
          {} (:items record)))


(defn- build-items-payload
  "按清单顺序构建服务端要求的 items 向量."
  [doc-names checked-map]
  (vec (keep (fn [nm]
               (when (contains? checked-map nm)
                 {:name nm :document_ids (vec (get checked-map nm []))}))
             doc-names)))


(defn- doc-row
  "单条应交资料勾选及受控文档证据选择行."
  [doc-name required? checked-map set-checked! doc-opts]
  (let [checked? (contains? checked-map doc-name)
        selected-docs (get checked-map doc-name [])]
    [:div {:style {:display "grid" :gap 6 :padding "10px 12px"
                   :border "1px solid var(--ant-color-border-secondary)" :borderRadius 8}}
     [:div {:style {:display "flex" :alignItems "center" :gap 8 :justifyContent "space-between"}}
      [antd/checkbox {:checked checked?
                      :onChange (fn [e]
                                  (let [on? (.. e -target -checked)]
                                    (set-checked! #(if on? (assoc % doc-name (get % doc-name []))
                                                       (dissoc % doc-name)))))}
       [:span {:style {:fontWeight 500}} doc-name]]
      
      [antd/tag {:color (cond (and required? checked?) "green"
                              required? "red"
                              checked? "blue"
                              :else "default")}
       (cond (and required? checked?) "必交 · 已齐备"
             required? "必交 · 待补交"
             checked? "可选 · 已选"
             :else "可选")]]
     (when checked?
       [antd/select {:mode "multiple" :allowClear true :style {:width "100%"}
                     :value (clj->js selected-docs) :options (clj->js doc-opts)
                     :placeholder "选择同项目受控文档作为证据（可选）"
                     :optionFilterProp "label"
                     :onChange (fn [vals]
                                 (set-checked! #(assoc % doc-name (vec (js->clj vals)))))}])]))


(defn- doc-options
  "将项目受控文档转为下拉选项."
  [documents]
  (mapv (fn [d]
          {:value (:id d)
           :label (str (:code d) " · " (:title d) " (V" (or (:revision d) 1) ")")})
        documents))


(defn- handover-fields
  "交接单基础信息字段与应交资料清单勾选区域."
  [{:keys [form creating? record user-opts all req-set checked set-checked! doc-opts]}]
  [antd/form {:form form :layout "vertical"
              :initialValues (clj->js (if creating?
                                        {:source "local"}
                                        (select-keys record [:title :reference_no :owner_id])))}
   [antd/form-item {:name "title" :label "交接标题"
                    :rules [{:required true :whitespace true :message "请填写交接标题"}]}
    [antd/input {:maxLength 200 :placeholder "例如：合同与技术协议交接"}]]
   (when creating?
     [antd/form-item {:name "source" :label "资料来源" :rules [{:required true}]}
      [antd/select {:options (clj->js [{:value "local" :label "本地登记"}
                                       {:value "crm" :label "CRM 来源（待对接）"}
                                       {:value "oa" :label "OA 来源（待对接）"}])}]])
   [antd/form-item {:name "reference_no" :label "参考编号"}
    [antd/input {:maxLength 100 :placeholder "合同号或方案编号（选填）"}]]
   [antd/form-item {:name "owner_id" :label "交接负责人"
                    :rules [{:required true :message "请选择交接负责人"}]}
    [antd/select {:options (clj->js user-opts) :showSearch true :optionFilterProp "label"
                  :placeholder "选择项目内负责人"}]]
   [:div {:style {:marginBottom 8 :fontWeight 500}} "已收资料核对与文档证据绑定"]
   (if (empty? all)
     [antd/alert {:type "info" :showIcon true
                  :message "当前产品线尚未发布生效的应交资料清单，暂不可登记明细。"}]
     [:div {:style {:display "grid" :gap 8}}
      (for [nm all]
        ^{:key nm}
        [doc-row nm (contains? req-set nm) checked set-checked! doc-opts])])])


(defn handover-modal
  "新建或维护售前资料交接弹窗."
  [{:keys [record checklist users documents busy? on-submit on-close]}]
  (let [[form] (antd/form-use-form)
        {:keys [required all]} (checklist-doc-names checklist)
        [checked set-checked!] (hooks/use-state (if record (initial-items-map record) {}))
        creating? (nil? record)
        submit! (fn []
                  (-> (.validateFields form)
                      (.then (fn [values]
                               (let [v (js->clj values :keywordize-keys true)
                                     items (build-items-payload all checked)]
                                 (on-submit (cond-> {:title (:title v)
                                                     :reference_no (:reference_no v)
                                                     :owner_id (:owner_id v)
                                                     :items items}
                                              creating? (assoc :source (or (:source v) "local"))))))
                             (fn [_] nil))))]
    [antd/modal {:title (if creating? "新建售前资料交接" "维护交接资料")
                 :open true :centered true :width 680 :onCancel on-close
                 :okText (if creating? "创建" "保存") :cancelText "返回"
                 :confirmLoading busy? :destroyOnHidden true
                 :styles {:body {:maxHeight "65vh" :overflowY "auto" :paddingRight 6}}
                 :onOk submit!}
     [handover-fields {:form form :creating? creating? :record record
                       :user-opts (w/user-options users) :all all :req-set (set required)
                       :checked checked :set-checked! set-checked!
                       :doc-opts (doc-options documents)}]]))


(defn reason-modal
  "退回或批准交接单时填写审核意见弹窗."
  [{:keys [action busy? on-submit on-close]}]
  (let [[form] (antd/form-use-form)
        approve? (= :approve action)
        title (if approve? "批准售前资料交接" "退回补交售前资料")
        label (if approve? "批准意见" "退回原因")]
    [antd/modal {:title title :open true :centered true :onCancel on-close
                 :okText (if approve? "确认批准" "确认退回") :cancelText "返回"
                 :okButtonProps {:danger (not approve?)} :confirmLoading busy?
                 :destroyOnHidden true
                 :onOk (fn []
                         (-> (.validateFields form)
                             (.then (fn [values]
                                      (on-submit (:reason (js->clj values :keywordize-keys true))))
                                    (fn [_] nil))))}
     [antd/form {:form form :layout "vertical"}
      [antd/form-item {:name "reason" :label label
                       :rules [{:required true :whitespace true :message (str "请填写" label)}]}
       [antd/text-area {:rows 3 :maxLength 500 :showCount true
                        :placeholder (if approve? "例如：必交资料齐备，文档版本已核对通过"
                                         "例如：缺少客户厂房布局图签字版，请补交后再提审")}]]]]))
