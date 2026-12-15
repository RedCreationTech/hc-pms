(ns com.ruoyi.frontend.pages.notice
  "通知公告管理页面."
  (:require
    ["@ant-design/icons" :refer [PlusOutlined SearchOutlined ReloadOutlined]]
    ["react-quill-new" :default ReactQuill]
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.components.page-search :as page-search]
    [com.ruoyi.frontend.components.page-toolbar :as page-toolbar]
    [com.ruoyi.frontend.hooks :as ui-hooks]
    [re-frame.core :as rf]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(defn- notice-columns
  []
  #js [#js {:title "ID" :dataIndex "notice_id" :key "notice_id" :width 80}
       #js {:title "公告标题" :dataIndex "notice_name" :key "notice_name"}
       #js {:title "类型" :dataIndex "notice_type" :key "notice_type"
            :width 100
            :render (fn [v _]
                      (r/as-element
                        [antd/tag {:color (if (= v "1") "blue" "green")}
                         (if (= v "1") "通知" "公告")]))}
       #js {:title "状态" :dataIndex "status" :key "status"
            :width 100
            :render (fn [v _]
                      (r/as-element
                        [antd/tag {:color (if (= v "0") "green" "red")}
                         (if (= v "0") "正常" "关闭")]))}
       #js {:title "创建者" :dataIndex "create_by" :key "create_by" :width 120}
       #js {:title "创建时间" :dataIndex "create_time" :key "create_time" :width 180}
       #js {:title "操作" :key "action" :width 150
            :render (fn [_ ^js record]
                      (r/as-element
                        [antd/space
                         [antd/button {:type "link" :size "small"
                                       :on-click #(rf/dispatch [:notices/edit (js->clj record :keywordize-keys true)])}
                          "编辑"]
                         [antd/popconfirm {:title "确认删除该通知公告？"
                                           :okText "确认" :cancelText "取消"
                                           :on-confirm #(rf/dispatch [:notices/delete (.-notice_id ^js record)])}
                          [antd/button {:type "link" :danger true :size "small"}
                           "删除"]]]))}])


(defn- notice-modal
  []
  (let [visible? @(rf/subscribe [:notices/modal-visible?])
        editing @(rf/subscribe [:notices/editing])
        form-data @(rf/subscribe [:notices/form-data])
        [form] (antd/form-use-form)]
    (hooks/use-effect
      (fn []
        (when visible?
          (.setFieldsValue form (clj->js (merge {:status "0" :notice_type "1"} form-data))))
        js/undefined)
      [visible? form-data])
    [antd/modal {:title (if editing "编辑通知公告" "新增通知公告")
                 :open visible?
                 :onOk #(.submit form)
                 :onCancel #(rf/dispatch [:notices/close-modal])}
     [antd/form {:form form
                 :layout "vertical"
                 :preserve false
                 :onFinish (fn [values]
                             (rf/dispatch [:notices/submit (js->clj values :keywordize-keys true)]))
                 :initialValues (clj->js (merge {:status "0" :notice_type "1"} form-data))}
      [antd/form-item {:label "标题" :name "notice_name"
                       :rules [{:required true :message "请输入公告标题"}]}
       [antd/input {:placeholder "请输入公告标题"}]]
      [antd/form-item {:label "类型" :name "notice_type"
                       :rules [{:required true :message "请选择公告类型"}]}
       [antd/select {:placeholder "请选择公告类型"}
        [antd/select-option {:value "1"} "通知"]
        [antd/select-option {:value "2"} "公告"]]]
      [antd/form-item {:label "状态" :name "status"}
       [antd/radio-group
        [antd/radio {:value "0"} "正常"]
        [antd/radio {:value "1"} "关闭"]]]
      [antd/form-item {:label "内容" :name "notice_content"}
       [:> ReactQuill {:theme "snow" :placeholder "请输入公告内容" :style {:height 200}}]]
      [antd/form-item {:label "备注" :name "remark"}
       [antd/text-area {:placeholder "请输入备注" :rows 4}]]]]))


(defn notice-page
  []
  (let [items @(rf/subscribe [:notices/items])
        total @(rf/subscribe [:notices/total])
        loading? @(rf/subscribe [:notices/loading?])]
    [:div
     ;; 搜索栏 (文本输入不受控,见 hooks/use-search-input: 中文输入法组字不被打断)
     (let [[title-props get-title reset-title!] (ui-hooks/use-search-input "")]
       [page-search/page-search {:visible? true}
        [page-search/search-row
         [page-search/search-item
          "公告标题"
          [antd/input (merge {:placeholder "请输入公告标题"
                              :style page-search/input-style}
                             title-props)]]
         [page-search/search-actions
          [page-toolbar/search-button {:icon (r/as-element [:> SearchOutlined])
                                       :on-click #(rf/dispatch [:notices/search {:notice_title (get-title)}])}]
          [page-toolbar/reset-button {:icon (r/as-element [:> ReloadOutlined])
                                      :on-click #(do (reset-title!)
                                                     (rf/dispatch [:notices/fetch {}]))}]]]])
     [page-toolbar/page-toolbar
      {:left [page-toolbar/toolbar-left
              [page-toolbar/toolbar-button {:perms "system:notice:add" :kind :add
                                            :icon (r/as-element [:> PlusOutlined])
                                            :on-click #(rf/dispatch [:notices/open-modal])
                                            :label "新增"}]]
       :right [page-toolbar/toolbar-right
               [page-toolbar/round-tool-button {:title "搜索"
                                                :icon (r/as-element [:> SearchOutlined])
                                                :on-click #(rf/dispatch [:notices/fetch {}])}]
               [page-toolbar/round-tool-button {:title "刷新"
                                                :icon (r/as-element [:> ReloadOutlined])
                                                :on-click #(rf/dispatch [:notices/fetch {}])}]]}]
     [antd/table {:scroll #js {:x "max-content"} :rowKey "notice_id"
                  :rowSelection #js {}
                  :columns (notice-columns)
                  :dataSource (clj->js items)
                  :loading loading?
                  :pagination {:total total
                               :pageSize 10
                               :showSizeChanger true
                               :showTotal (fn [total] (str "共 " total " 条"))}}]
     [notice-modal]]))
