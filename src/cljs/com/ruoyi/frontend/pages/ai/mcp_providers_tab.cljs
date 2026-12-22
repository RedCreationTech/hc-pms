(ns com.ruoyi.frontend.pages.ai.mcp-providers-tab
  "大模型提供方配置面板 (OpenAI 兼容端点与内置免密钥引擎, 密钥前四后四掩码脱敏)."
  (:require
    ["@ant-design/icons" :refer [ApiOutlined PlusOutlined]]
    ["antd" :refer [Button Form Input InputNumber Modal Popconfirm Select Space Switch Tag]]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.api :as api]
    [com.ruoyi.frontend.permission :as permission]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(defn- provider-initial-values
  [state]
  #js {:provider_name (or (:provider_name state) "")
       :provider_type (or (:provider_type state) "openai")
       :base_url (or (:base_url state) "https://api.deepseek.com/v1")
       :api_key ""
       :model (or (:model state) "deepseek-chat")
       :temperature (or (:temperature state) "0.2")
       :max_steps (or (:max_steps state) 6)
       :confirm_write (not= "0" (str (or (:confirm_write state) "1")))
       :is_active (= "1" (str (:is_active state)))})


(defn- normalize-provider-submit
  [vals]
  (let [m (js->clj vals :keywordize-keys true)]
    (assoc m
           :confirm_write (if (:confirm_write m) "1" "0")
           :is_active (if (:is_active m) "1" "0"))))


(defn- provider-form-fields
  [pid]
  [:<>
   [:> (.-Item Form) {:label "配置名称" :name "provider_name"
                      :rules #js [#js {:required true :message "请输入配置名称"}]}
    [:> Input {:placeholder "如：DeepSeek V3 / 通义千问 / 本地 Ollama"}]]
   [:> (.-Item Form) {:label "引擎类型" :name "provider_type"}
    [:> Select {:options #js [#js {:value "openai" :label "OpenAI 兼容接口（OpenAI/DeepSeek/Qwen/Ollama）"}
                              #js {:value "builtin" :label "内置自然语言引擎（免密钥）"}]}]]
   [:> (.-Item Form) {:label "API Base URL" :name "base_url"}
    [:> Input {:placeholder "https://api.deepseek.com/v1 或 http://127.0.0.1:11434/v1"}]]
   [:> (.-Item Form) {:label (if pid "API Key（留空则保持原密钥不变）" "API Key") :name "api_key"}
    [:> (.-Password Input) {:placeholder "sk-...（本地 Ollama 可留空）"}]]
   [:> (.-Item Form) {:label "模型名称（model）" :name "model"}
    [:> Input {:placeholder "如：deepseek-chat / qwen-plus / gpt-4o-mini"}]]
   [:> Space {:size 16}
    [:> (.-Item Form) {:label "最大工具步数" :name "max_steps"}
     [:> InputNumber {:min 1 :max 8}]]
    [:> (.-Item Form) {:label "写操作二次确认" :name "confirm_write" :valuePropName "checked"}
     [:> Switch]]
    [:> (.-Item Form) {:label "设为当前默认" :name "is_active" :valuePropName "checked"}
     [:> Switch]]]])


(defn- provider-modal
  [{:keys [state on-close on-saved]}]
  (let [[form-inst] ((.-useForm Form))
        open? (boolean (:open? state))
        pid (:provider_id state)]
    (hooks/use-effect
      (fn []
        (when open?
          (.resetFields form-inst)
          (.setFieldsValue form-inst (provider-initial-values state)))
        js/undefined)
      [open? pid])
    [:> Modal {:title (if pid "编辑大模型配置" "新增大模型配置")
               :open open? :width 560 :destroyOnHidden true
               :onCancel on-close :onOk #(.submit form-inst)}
     [:> Form {:form form-inst :layout "vertical" :preserve false
               :onFinish (fn [vals]
                           (let [payload (normalize-provider-submit vals)
                                 done (fn [res]
                                        (if (= 200 (:code res))
                                          (do (antd/success! "保存成功") (on-close) (on-saved))
                                          (antd/error! (or (:msg res) "保存失败"))))
                                 fail (fn [err] (antd/error! (or (:msg err) "保存失败")))]
                             (if pid
                               (api/ai-update-provider pid payload done fail)
                               (api/ai-create-provider payload done fail))))}
      [provider-form-fields pid]]]))


(defn- test-provider-btn
  [pid testing-id set-testing-id!]
  [:> Button {:type "link" :size "small" :loading (= testing-id pid)
              :icon (r/as-element [:> ApiOutlined])
              :onClick (fn []
                         (set-testing-id! pid)
                         (api/ai-test-provider
                           pid
                           (fn [res]
                             (set-testing-id! nil)
                             (if (= 200 (:code res))
                               (antd/success! (str "连通正常（" (get-in res [:data :latency_ms]) "ms）"))
                               (antd/error! (or (:msg res) "连通性测试失败"))))
                           (fn [err]
                             (set-testing-id! nil)
                             (antd/error! (or (:msg err) "连通性测试失败")))))}
   "测试"])


(defn- provider-actions-cell
  [row set-modal! testing-id set-testing-id! reload!]
  (let [pid (:provider_id row)
        can-edit? (permission/permitted? "ai:provider:edit")]
    (r/as-element
      [:> Space
       (when can-edit? [test-provider-btn pid testing-id set-testing-id!])
       (when can-edit?
         [:> Button {:type "link" :size "small" :onClick #(set-modal! (assoc row :open? true))} "编辑"])
       (when (and can-edit? (not= 1 pid))
         [:> Popconfirm {:title "确定删除该模型配置？"
                         :onConfirm #(api/ai-delete-provider pid
                                       (fn [res] (when (= 200 (:code res)) (antd/success! "已删除") (reload!)))
                                       (fn [err] (antd/error! (or (:msg err) "删除失败"))))}
          [:> Button {:type "link" :danger true :size "small"} "删除"]])])))


(defn- provider-columns
  [set-modal! testing-id set-testing-id! reload!]
  [{:title "名称" :dataIndex "provider_name"}
   {:title "类型" :dataIndex "provider_type" :width 115
    :render (fn [v] (r/as-element [:> Tag {:color (if (= "openai" v) "green" "blue")}
                                   (if (= "openai" v) "OpenAI 兼容" "内置引擎")]))}
   {:title "模型" :dataIndex "model" :render (fn [v] (r/as-element [:code (or v "-")]))}
   {:title "Base URL" :dataIndex "base_url" :render (fn [v] (or (not-empty v) "-"))}
   {:title "API Key" :dataIndex "api_key_masked" :render (fn [v] (or (not-empty v) "未设置"))}
   {:title "当前默认" :dataIndex "is_active" :width 95
    :render (fn [v] (r/as-element (if (= "1" (str v))
                                    [:> Tag {:color "processing"} "生效中"]
                                    [:> Tag "备用"])))}
   {:title "操作" :width 180
    :render (fn [_ rec]
              (provider-actions-cell (js->clj rec :keywordize-keys true)
                                     set-modal! testing-id set-testing-id! reload!))}])


(defn tab-panel
  "大模型提供方配置标签页."
  []
  (let [[rows set-rows!] (hooks/use-state [])
        [modal set-modal!] (hooks/use-state {:open? false})
        [testing-id set-testing-id!] (hooks/use-state nil)
        load! (fn []
                (api/ai-list-providers
                  (fn [res] (when (= 200 (:code res)) (set-rows! (or (:data res) []))))
                  (fn [_] nil)))]
    (hooks/use-effect (fn [] (load!) js/undefined) [])
    [:div
     [:div {:style {:marginBottom 12 :display "flex" :justifyContent "space-between" :alignItems "center"}}
      [:span {:style {:fontSize 12.5 :color "var(--ant-color-text-secondary, #64748b)"}}
       "支持接入 OpenAI、DeepSeek、通义千问、Kimi、Ollama 等兼容模型；未配置外部模型时默认使用内置免密钥引擎。"]
      (when (permission/permitted? "ai:provider:edit")
        [:> Button {:type "primary" :icon (r/as-element [:> PlusOutlined])
                    :onClick #(set-modal! {:open? true :provider_type "openai" :confirm_write "1" :is_active "0"})}
         "新增模型配置"])]
     [antd/table {:rowKey "provider_id" :dataSource (clj->js rows)
                  :pagination {:pageSize 10}
                  :columns (clj->js (provider-columns set-modal! testing-id set-testing-id! load!))}]
     [provider-modal {:state modal :on-close #(set-modal! {:open? false}) :on-saved load!}]]))
