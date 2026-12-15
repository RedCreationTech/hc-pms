(ns com.ruoyi.frontend.pages.job
  "定时任务管理页面."
  (:require
    ["@ant-design/icons" :refer [PlusOutlined EditOutlined DeleteOutlined PlayCircleOutlined FileTextOutlined SearchOutlined ReloadOutlined]]
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.components.page-search :as page-search]
    [com.ruoyi.frontend.components.page-toolbar :as page-toolbar]
    [com.ruoyi.frontend.hooks :as ui-hooks]
    [re-frame.core :as rf]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(defn- status-tag
  [status]
  [antd/tag {:color (if (= status "0") "green" "red")}
   (if (= status "0") "正常" "暂停")])


(defn- job-columns
  [on-edit on-show-log]
  #js [#js {:title "任务ID" :dataIndex "job_id" :key "job_id" :width 80}
       #js {:title "任务名称" :dataIndex "job_name" :key "job_name"}
       #js {:title "任务组" :dataIndex "job_group" :key "job_group"}
       #js {:title "调用目标" :dataIndex "invoke_target" :key "invoke_target"}
       #js {:title "Cron表达式" :dataIndex "cron_expression" :key "cron_expression"}
       #js {:title "状态" :dataIndex "status" :key "status" :width 80
            :render (fn [v] (r/as-element [status-tag v]))}
       #js {:title "操作" :key "action" :width 280
            :render (fn [_ ^js record]
                      (r/as-element
                        [antd/space
                         [antd/button {:type "link" :size "small"
                                       :icon (r/as-element [:> EditOutlined])
                                       :onClick #(on-edit (js->clj record :keywordize-keys true))}
                          "编辑"]
                         [antd/popconfirm {:title "确认删除该任务？"
                                           :onConfirm #(rf/dispatch [:jobs/delete (.-job_id record)])}
                          [antd/button {:type "link" :danger true :size "small"
                                        :icon (r/as-element [:> DeleteOutlined])}
                           "删除"]]
                         [antd/button {:type "link" :size "small"
                                       :disabled (= (.-status record) "0")
                                       :onClick #(rf/dispatch [:jobs/update (.-job_id record) {:status "0"}])}
                          "恢复"]
                         [antd/button {:type "link" :size "small"
                                       :disabled (= (.-status record) "1")
                                       :onClick #(rf/dispatch [:jobs/update (.-job_id record) {:status "1"}])}
                          "暂停"]
                         [antd/button {:type "link" :size "small"
                                       :icon (r/as-element [:> FileTextOutlined])
                                       :onClick #(on-show-log (.-job_name record))}
                          "日志"]
                         [antd/popconfirm {:title "确认立即执行一次该任务？"
                                           :onConfirm #(rf/dispatch [:jobs/run-once (.-job_id record)])}
                          [antd/button {:type "link" :size "small"
                                        :icon (r/as-element [:> PlayCircleOutlined])}
                           "执行"]]]))}])


(defn- submit-form!
  "校验由 antd Form 规则完成. 编辑时保留原有的状态/补偿策略/并发设置:
   以前固定写死默认值 0/3/1, 用户只改个名字也会把暂停的任务悄悄恢复, 并覆盖调度策略.
   弹窗成功后才关: 失败时保留用户输入, 方便修正后重试."
  [editing-record values close-form!]
  (let [data (cond-> {:job_name (:job_name values)
                      :job_group (:job_group values)
                      :invoke_target (:invoke_target values)
                      :cron_expression (:cron_expression values)
                      :remark (:remark values)
                      :status "0" :misfire_policy "3" :concurrent "1"}
               editing-record
               (assoc :status (or (:status editing-record) "0")
                      :misfire_policy (or (:misfire_policy editing-record) "3")
                      :concurrent (or (:concurrent editing-record) "1")))]
    (if editing-record
      (rf/dispatch [:jobs/update (:job_id editing-record) data close-form!])
      (rf/dispatch [:jobs/create data close-form!]))))


(defn- job-form-modal
  "新增/编辑弹窗. antd Form 自己维护输入状态: 中文输入法组字期间不回填 value,
   不触发整树重渲染 (之前 use-state 受控每个键击都回灌, IME 组字被打断)."
  [{:keys [open? editing-record on-open-change]}]
  (let [[form-inst] (antd/form-use-form)]
    (hooks/use-effect
      (fn []
        (when open?
          (.resetFields form-inst)
          (.setFieldsValue form-inst
                           (clj->js (merge {:job_name "" :job_group "DEFAULT" :invoke_target ""
                                            :cron_expression "" :remark ""}
                                           (or editing-record {})))))
        js/undefined)
      [open? editing-record])
    [antd/modal {:title (if editing-record "编辑任务" "新增任务")
                 :open open?
                 :onOk #(.submit form-inst)
                 :onCancel #(on-open-change false)
                 :destroyOnHidden true}
     [antd/form {:form form-inst
                 :layout "vertical"
                 :preserve false
                 :onFinish (fn [values]
                             (submit-form! editing-record
                                           (js->clj values :keywordize-keys true)
                                           #(on-open-change false)))}
      [antd/form-item {:label "任务名称" :name "job_name"
                       :rules [{:required true :whitespace true :message "请输入任务名称"}]}
       [antd/input {:placeholder "请输入任务名称"}]]
      [antd/form-item {:label "任务组" :name "job_group"
                       :rules [{:required true :message "请选择任务组"}]}
       [antd/select {:placeholder "请选择任务组"}
        [antd/select-option {:value "DEFAULT"} "默认"]
        [antd/select-option {:value "SYSTEM"} "系统"]]]
      [antd/form-item {:label "调用目标" :name "invoke_target"
                       :rules [{:required true :whitespace true :message "请输入调用目标"}]}
       [antd/input {:placeholder "请输入调用目标"}]]
      [antd/form-item {:label "Cron表达式" :name "cron_expression"
                       :rules [{:required true :whitespace true :message "请输入 Cron 表达式"}]}
       [antd/input {:placeholder "请输入 Cron 表达式"}]]
      [antd/form-item {:label "备注" :name "remark"}
       [antd/text-area {:rows 3 :placeholder "请输入备注"}]]]]))


(defn job-page
  []
  (let [[show-form? set-show-form!] (hooks/use-state false)
        ;; 搜索框文本输入不受控 (见 hooks/use-search-input): 中文输入法组字不被打断
        [name-props get-name reset-name!] (ui-hooks/use-search-input "")
        [group-props get-group reset-group!] (ui-hooks/use-search-input "")
        [editing-record set-editing-record!] (hooks/use-state nil)
        [show-log? set-show-log!] (hooks/use-state false)
        [log-job-name set-log-job-name!] (hooks/use-state "")
        on-close-form (fn []
                        (set-show-form! false)
                        (set-editing-record! nil))]
    (hooks/use-effect
      (fn []
        (rf/dispatch [:jobs/fetch {}])
        js/undefined)
      [])
    (let [items @(rf/subscribe [:jobs/items])
          total @(rf/subscribe [:jobs/total])
          loading? @(rf/subscribe [:jobs/loading?])
          log-items @(rf/subscribe [:job-logs/items])
          log-total @(rf/subscribe [:job-logs/total])
          log-loading? @(rf/subscribe [:job-logs/loading?])
          on-edit (fn [record]
                    (set-editing-record! record)
                    (set-show-form! true))]
      [:div
       ;; 搜索栏
       [page-search/page-search {:visible? true}
        [page-search/search-row
         [page-search/search-item
          "任务名称"
          [antd/input (merge {:placeholder "请输入任务名称"
                              :style page-search/input-style}
                             name-props)]]
         [page-search/search-item
          "任务组名"
          [antd/input (merge {:placeholder "请输入任务组名"
                              :style page-search/input-style}
                             group-props)]]
         [page-search/search-actions
          [page-toolbar/search-button {:icon (r/as-element [:> SearchOutlined])
                                       :on-click #(rf/dispatch [:jobs/search {:job_name (get-name)
                                                                              :job_group (get-group)}])}]
          [page-toolbar/reset-button {:icon (r/as-element [:> ReloadOutlined])
                                      :on-click #(do (reset-name!)
                                                     (reset-group!)
                                                     (rf/dispatch [:jobs/fetch {}]))}]]]]
       ;; 工具栏
       [page-toolbar/page-toolbar
        {:left [page-toolbar/toolbar-left
                [page-toolbar/toolbar-button {:perms "monitor:job:add" :kind :add
                                              :icon (r/as-element [:> PlusOutlined])
                                              :on-click #(do (set-editing-record! nil)
                                                             (set-show-form! true))
                                              :label "新增"}]]
         :right [page-toolbar/toolbar-right
                 [page-toolbar/round-tool-button {:title "搜索"
                                                  :icon (r/as-element [:> SearchOutlined])
                                                  :on-click #(rf/dispatch [:jobs/search {:job_name (get-name)
                                                                                          :job_group (get-group)}])}]
                 [page-toolbar/round-tool-button {:title "刷新"
                                                  :icon (r/as-element [:> ReloadOutlined])
                                                  :on-click #(rf/dispatch [:jobs/fetch {}])}]]}]

       ;; 表格
       [antd/table {:scroll #js {:x "max-content"} :rowKey "job_id"
                    :rowSelection #js {}
                    :loading loading?
                    :columns (job-columns
                               on-edit
                               (fn [job-name]
                                 (set-log-job-name! job-name)
                                 (rf/dispatch [:job-logs/fetch {:job_name job-name}])
                                 (set-show-log! true)))
                    :dataSource (clj->js items)
                    :pagination {:pageSize 10 :total total}}]

       ;; 新增/编辑弹窗 (值由 antd Form 内部维护, IME 安全)
       [job-form-modal {:open? show-form?
                        :editing-record editing-record
                        :on-open-change (fn [open?]
                                          (when-not open? (on-close-form)))}]

       ;; 日志抽屉
       [antd/drawer {:title (str "任务日志 - " log-job-name)
                     :open show-log?
                     :onClose #(set-show-log! false)
                     :style {:width 800}
                     :destroyOnHidden true}
        [antd/table {:scroll #js {:x "max-content"} :rowKey "job_log_id"
                     :rowSelection #js {}
                     :loading log-loading?
                     :columns (clj->js
                                [{:title "日志ID" :dataIndex "job_log_id" :width 80}
                                 {:title "任务名称" :dataIndex "job_name"}
                                 {:title "任务组" :dataIndex "job_group"}
                                 {:title "调用目标" :dataIndex "invoke_target"}
                                 {:title "执行信息" :dataIndex "job_message"}
                                 {:title "状态" :dataIndex "status" :width 80
                                  :render (fn [v] (r/as-element [antd/tag {:color (if (= v "0") "green" "red")} (if (= v "0") "成功" "失败")]))}
                                 {:title "执行时间" :dataIndex "create_time"}])
                     :dataSource (clj->js log-items)
                     :pagination {:pageSize 10 :total log-total}}]]])))
