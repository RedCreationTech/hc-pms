(ns com.ruoyi.frontend.pages.pms.form
  "项目基本信息编辑抽屉."
  (:require
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(defn user-options
  "把组织用户映射成表单选项."
  [users]
  (mapv #(hash-map :value (:user_id %) :label (str (or (:nick_name %) (:user_name %))
                                                   " / " (:user_name %))) users))


(defn- text-field
  "标准文本输入项."
  [name label required? placeholder]
  [antd/form-item {:name name :label label
                   :rules (when required? [{:required true :whitespace true :message (str "请输入" label)}])}
   [antd/input {:placeholder placeholder :maxLength 200}]])


(defn- generate-code!
  "按生效编码规则请求建议编号并写入表单 (A10)."
  [form set-hint!]
  (let [type (or (.getFieldValue form "project_type") "equipment")]
    (shared/request! :get "/coding-rules/next" {:object_type "project" :type type}
                     (fn [data]
                       (if (:code data)
                         (do (.setFieldsValue form #js {:project_no (:code data)})
                             (set-hint! (str "按规则 " (get-in data [:rule :pattern]) " 生成" (when (get-in data [:rule :enforced]) " (强制校验)"))))
                         (set-hint! "当前没有生效的项目编码规则, 请手工填写")))
                     set-hint!)))


(defn- identity-fields
  "项目唯一标识与业务来源."
  [form program-options]
  (let [[hint set-hint!] (hooks/use-state nil)]
    [:<>
     [:div {:style {:display "grid" :gridTemplateColumns "minmax(0, 1fr) auto" :gap 12 :alignItems "end"}}
      [text-field "project_no" "项目编号" true "例如 HC-2026-001"]
      [antd/form-item {:label " "}
       [antd/button {:on-click #(generate-code! form set-hint!)} "按规则生成编号"]]]
     (when hint [:p {:style {:margin "-12px 0 12px" :fontSize 12 :color "#718096"}} hint])
     [text-field "name" "项目名称" true "填写便于团队识别的项目名称"]
     [:div {:style {:display "grid" :gridTemplateColumns "repeat(2, minmax(0, 1fr))" :gap 16}}
      [antd/form-item {:name "project_type" :label "项目类型" :rules [{:required true}]}
       [antd/select {:options shared/project-types}]]
      [text-field "contract_no" "合同编号" false "关联合同"]]
     [:div {:style {:display "grid" :gridTemplateColumns "repeat(2, minmax(0, 1fr))" :gap 16}}
      [antd/form-item {:name "project_level" :label "项目层级"}
       [antd/select {:options [{:value "order" :label "订单项目（默认）"}
                               {:value "program" :label "大项目群（Program 汇总层）"}]}]]
      [antd/form-item {:name "parent_project_id" :label "所属大项目群（可选）"}
       [antd/select {:allowClear true :placeholder "挂接到大项目群以向上汇总"
                     :options program-options}]]]
     [text-field "customer" "客户名称" false "客户或业主单位"]]))


(defn- ownership-fields
  "项目责任人与计划时间."
  [options]
  [:<>
   [:div {:style {:display "grid" :gridTemplateColumns "repeat(2, minmax(0, 1fr))" :gap 16}}
    [antd/form-item {:name "manager_id" :label "项目经理" :rules [{:required true :message "请选择项目经理"}]}
     [antd/select {:showSearch true :optionFilterProp "label" :placeholder "选择项目经理"
                   :options (user-options (:users options))}]]
    [antd/form-item {:name "dept_id" :label "所属部门" :rules [{:required true :message "请选择所属部门"}]}
     [antd/select {:showSearch true :optionFilterProp "label" :placeholder "选择所属部门"
                   :options (mapv #(hash-map :value (:dept_id %) :label (:dept_name %)) (:depts options))}]]]
   [:div {:style {:display "grid" :gridTemplateColumns "repeat(2, minmax(0, 1fr))" :gap 16}}
    [antd/form-item {:name "start_date" :label "计划开始日期"}
     [antd/input {:type "date" :aria-label "计划开始日期"}]]
    [antd/form-item {:name "end_date" :label "计划完成日期"}
     [antd/input {:type "date" :aria-label "计划完成日期"}]]]
   [:div {:style {:display "grid" :gridTemplateColumns "repeat(2, minmax(0, 1fr))" :gap 16}}
    [text-field "sales_order_no" "关联销售订单号" false "如 SO-2026-0088"]
    [antd/form-item {:name "customer_delivery_date" :label "客户认可交期"}
     [antd/input {:type "date" :aria-label "客户认可交期"}]]]
   [:div {:style {:display "grid" :gridTemplateColumns "repeat(2, minmax(0, 1fr))" :gap 16}}
    [antd/form-item {:name "procurement_cycle_days" :label "采购周期（天）"}
     [antd/input {:type "number" :min 0 :max 3650 :placeholder "如 45"}]]
    [text-field "delivery_terms" "交付条件" false "如 厂内FAT+现场SAT"]]])


(defn- template-picker-field
  "新建项目时可选直接套用已发布模板, 一步生成结构/阶段/关口/收尾清单."
  [form templates]
  (let [selected-type (or (antd/form-use-watch "project_type" form) "equipment")
        matching (filterv #(and (= "published" (:status %))
                                (some #{selected-type} (:project_types %)))
                          templates)]
    (hooks/use-effect
      (fn []
        (let [cur (.getFieldValue form "template_id")]
          (when (and cur (not (some #(= cur (:id %)) matching)))
            (.setFieldsValue form #js {:template_id nil})))
        js/undefined)
      [selected-type (count matching)])
    [antd/form-item {:name "template_id" :label "套用项目模板 (可选)"
                     :extra (if (seq matching)
                              "选择后将在建项同时自动建立主/子/单机结构、阶段容器、Gate 模板与收尾清单。"
                              "当前项目类别暂无已发布模板，可留空后续在项目概况中套用。")}
     [antd/select {:allowClear true :disabled (empty? matching)
                   :placeholder (if (seq matching) "选择已发布项目模板 (可留空)" "暂无适用已发布模板")
                   :options (mapv #(hash-map :value (:id %)
                                             :label (str (:title %) " (" (:code %) " v" (:revision %) ")"))
                                  matching)}]]))


(defn- submit-project!
  "校验日期范围后携带版本提交项目; 建项若选定模板则一步完成模板实例化."
  [project values set-error! set-busy! on-saved]
  (let [raw (js->clj values :keywordize-keys true)
        template-id (:template_id raw)
        data (dissoc raw :template_id)
        start (:start_date data) end (:end_date data)
        id (:project_id project)]
    (if (and (seq start) (seq end) (pos? (compare start end)))
      (set-error! "计划完成日期不能早于计划开始日期")
      (do (set-error! nil)
          (set-busy! true)
          (shared/request!
            (if id :put :post)
            (str "/projects" (when id (str "/" id)))
            (cond-> data id (assoc :version (:version project)))
            (fn [saved]
              (if (and (nil? id) (seq template-id))
                (shared/request!
                  :post
                  (str "/projects/" (:project_id saved) "/governance/template-instances")
                  {:template_id template-id :version (:version saved) :reason "创建项目时同步套用模板"}
                  (fn [_]
                    (set-busy! false)
                    (antd/success! "项目草稿已创建并套用模板")
                    (on-saved saved))
                  (fn [err]
                    (set-busy! false)
                    (antd/warning! (str "项目已创建，但套用模板失败：" err))
                    (on-saved saved)))
                (do (set-busy! false)
                    (antd/success! (if id "项目信息已更新" "项目草稿已创建"))
                    (on-saved saved))))
            (fn [err]
              (set-busy! false)
              (set-error! err)))))))


(defn project-form
  "创建或编辑项目,只有服务端成功后才关闭."
  [{:keys [project options on-close on-saved]}]
  (let [[form] (antd/form-use-form)
        [validation set-validation!] (hooks/use-state nil)
        [busy? set-busy!] (hooks/use-state false)
        tpl-res (shared/use-resource (when-not (:project_id project) "/config/project-template") {} [])
        templates (get-in tpl-res [:data :rows] [])
        pgm-res (shared/use-resource "/projects" {:page 1 :page_size 100} [])
        program-options (->> (get-in pgm-res [:data :rows] [])
                             (filter #(and (= "program" (:project_level %))
                                           (not= (:project_id project) (:project_id %))))
                             (mapv #(hash-map :value (:project_id %) :label (str (:project_no %) " · " (:name %)))))]
    (hooks/use-effect
      (fn []
        (.setFieldsValue form (clj->js (merge {:project_type "equipment"
                                               :project_level "order"
                                               :manager_id (:currentUserId options)} project)))
        js/undefined) [])
    [antd/drawer {:title (if (:project_id project) "编辑项目" "创建项目") :open true
                  :size "min(560px, 100vw)" :destroyOnHidden true
                  :onClose on-close :mask {:closable (not busy?)}
                  :extra (r/as-element
                           [antd/button {:type "primary" :loading busy? :on-click #(.submit form)} "保存项目"])}
     [:p {:style {:color "#7b8798" :marginTop 0 :marginBottom 24}}
      "明确项目范围与责任人,保存后可继续建立项目结构和团队."]
     (when validation [shared/error-panel validation nil])
     [antd/form {:form form :layout "vertical" :disabled busy?
                 :onFinish #(submit-project! project % set-validation! set-busy! on-saved)}
      [identity-fields form program-options]
      [ownership-fields options]
      (when-not (:project_id project)
        [template-picker-field form templates])]]))
