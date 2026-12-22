(ns com.ruoyi.frontend.pages.ai.mcp-tools-tab
  "MCP 工具能力目录、在线试运行弹窗与 AI/MCP 统一调用审计日志面板."
  (:require
    ["@ant-design/icons" :refer [PlayCircleOutlined ReloadOutlined]]
    ["antd" :refer [Button Input Modal Select Space Tag]]
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.api :as api]
    [com.ruoyi.frontend.pages.ai.workbench-logic :as logic]
    [com.ruoyi.frontend.permission :as permission]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(defn- run-debug-tool!
  [tool args-text set-running! set-output!]
  (let [{:keys [ok error]} (logic/parse-json-object args-text)]
    (if error
      (antd/error! error)
      (do
        (set-running! true)
        (api/ai-debug-invoke
          {:tool_name (:name tool) :arguments ok}
          (fn [res]
            (set-running! false)
            (set-output! (or (:data res) res)))
          (fn [err]
            (set-running! false)
            (set-output! {:ok false :error (or (:msg err) "调用失败")})))))))


(defn- debug-tool-modal
  [{:keys [tool on-close]}]
  (let [TextArea (.-TextArea Input)
        [args-text set-args-text!] (hooks/use-state "{}")
        [running? set-running!] (hooks/use-state false)
        [output set-output!] (hooks/use-state nil)]
    (hooks/use-effect
      (fn [] (when tool (set-args-text! "{}") (set-output! nil)) js/undefined)
      [(:name tool)])
    [:> Modal {:title (str "试运行 MCP 工具：" (:title tool) " (" (:name tool) ")")
               :open (boolean tool) :width 640 :destroyOnHidden true
               :onCancel on-close :okText "执行" :confirmLoading running?
               :onOk #(run-debug-tool! tool args-text set-running! set-output!)}
     [:div {:style {:fontSize 12.5 :color "var(--ant-color-text-secondary, #64748b)" :marginBottom 10}}
      (:description tool)]
     [:div {:style {:marginBottom 6 :fontWeight 600 :fontSize 12.5}} "输入参数（JSON 对象）："]
     [:> TextArea {:rows 4 :value args-text :style {:fontFamily "monospace" :fontSize 12}
                   :onChange #(set-args-text! (.. % -target -value))}]
     (when output
       [:div {:style {:marginTop 12}}
        [:div {:style {:marginBottom 6 :fontWeight 600 :fontSize 12.5}} "调用返回结果："]
        [:pre {:style {:margin 0 :padding 10 :borderRadius 8 :maxHeight 260 :overflow "auto"
                       :background "var(--ant-color-fill-quaternary, #fafafa)" :fontSize 11.5}}
         (logic/pretty-json output)]])]))


(defn- tool-columns
  [on-debug]
  [{:title "工具标识" :dataIndex "name" :render (fn [v] (r/as-element [:code v]))}
   {:title "名称" :dataIndex "title"}
   {:title "模块" :dataIndex "module" :width 95 :render (fn [v] (r/as-element [:> Tag v]))}
   {:title "风险" :dataIndex "risk" :width 90
    :render (fn [v] (let [{:keys [label color]} (logic/risk-badge v)]
                      (r/as-element [:> Tag {:color color} label])))}
   {:title "权限码" :dataIndex "perms" :width 170
    :render (fn [v] (cond (nil? v) "登录即可" (array? v) (str/join ", " (js->clj v)) :else (str v)))}
   {:title "说明" :dataIndex "description"}
   {:title "操作" :width 95
    :render (fn [_ rec]
              (let [row (js->clj rec :keywordize-keys true)]
                (when (permission/permitted? "ai:mcp:invoke")
                  (r/as-element
                    [:> Button {:type "link" :size "small" :icon (r/as-element [:> PlayCircleOutlined])
                                :onClick #(on-debug row)}
                     "试运行"]))))}])


(defn tools-tab
  "MCP 工具能力目录与在线试运行面板."
  []
  (let [[tools set-tools!] (hooks/use-state [])
        [ro-count set-ro-count!] (hooks/use-state 0)
        [kw set-kw!] (hooks/use-state "")
        [mod-filter set-mod-filter!] (hooks/use-state "all")
        [debug-tool set-debug-tool!] (hooks/use-state nil)
        filtered (logic/filter-tools tools kw mod-filter)]
    (hooks/use-effect
      (fn []
        (api/ai-list-tools
          (fn [res]
            (when (= 200 (:code res))
              (set-tools! (or (get-in res [:data :tools]) []))
              (set-ro-count! (or (get-in res [:data :read_only_count]) 0))))
          (fn [_] nil))
        js/undefined)
      [])
    [:div
     [:div {:style {:display "flex" :justifyContent "space-between" :alignItems "center" :marginBottom 12}}
      [:> Space
       [:> Input {:placeholder "搜索工具名或说明" :allowClear true :style {:width 240}
                  :onChange #(set-kw! (.. % -target -value))}]
       [:> Select {:value mod-filter :style {:width 150} :onChange set-mod-filter!
                   :options #js [#js {:value "all" :label "全部模块"}
                                 #js {:value "pms" :label "项目管理 (PMS)"}
                                 #js {:value "bpm" :label "流程办公 (BPM)"}
                                 #js {:value "identity" :label "身份权限"}]}]]
      [:> Tag {:color "blue"} (str "共 " (count tools) " 项能力（只读 " ro-count " 项）")]]
     [antd/table {:rowKey "name" :dataSource (clj->js filtered)
                  :pagination {:pageSize 12 :showTotal (fn [t] (str "共 " t " 条"))}
                  :columns (clj->js (tool-columns set-debug-tool!))}]
     [debug-tool-modal {:tool debug-tool :on-close #(set-debug-tool! nil)}]]))


(defn- log-columns
  []
  [{:title "时间" :dataIndex "create_time" :width 165}
   {:title "操作人" :dataIndex "user_name" :width 100}
   {:title "来源" :dataIndex "source" :width 105
    :render (fn [v] (r/as-element [:> Tag {:color (case v "mcp" "purple" "workbench" "blue" "cyan")} v]))}
   {:title "工具" :dataIndex "tool_name" :width 190 :render (fn [v] (r/as-element [:code v]))}
   {:title "风险" :dataIndex "risk_level" :width 85
    :render (fn [v] (let [{:keys [label color]} (logic/risk-badge v)]
                      (r/as-element [:> Tag {:color color} label])))}
   {:title "状态" :dataIndex "status" :width 85
    :render (fn [v] (let [[label color] (case (str v) "0" ["成功" "success"] "2" ["已取消" "default"] ["失败" "error"])]
                      (r/as-element [:> Tag {:color color} label])))}
   {:title "耗时(ms)" :dataIndex "cost_ms" :width 90}
   {:title "结果摘要" :dataIndex "result_summary"
    :render (fn [v rec]
              (let [row (js->clj rec :keywordize-keys true)]
                (or (not-empty v) (not-empty (:error_msg row)) "-")))}])


(defn logs-tab
  "AI 工作台与外部 MCP 统一调用审计日志面板."
  []
  (let [[rows set-rows!] (hooks/use-state [])
        [total set-total!] (hooks/use-state 0)
        [page-num set-page-num!] (hooks/use-state 1)
        [page-size set-page-size!] (hooks/use-state 10)
        [source set-source!] (hooks/use-state nil)
        load! (fn [p s src]
                (api/ai-list-logs
                  (cond-> {:page p :size s} src (assoc :source src))
                  (fn [res]
                    (when (= 200 (:code res))
                      (set-rows! (or (get-in res [:data :rows]) []))
                      (set-total! (or (get-in res [:data :total]) 0))))
                  (fn [_] nil)))]
    (hooks/use-effect (fn [] (load! page-num page-size source) js/undefined) [page-num page-size source])
    [:div
     [:div {:style {:marginBottom 12 :display "flex" :justifyContent "space-between"}}
      [:> Space
       [:> Select {:placeholder "全部来源" :allowClear true :style {:width 140} :value source
                   :onChange (fn [v] (set-page-num! 1) (set-source! v))
                   :options #js [#js {:value "workbench" :label "AI 工作台"}
                                 #js {:value "mcp" :label "外部 MCP"}
                                 #js {:value "debug" :label "在线调试"}]}]
       [:> Button {:icon (r/as-element [:> ReloadOutlined]) :onClick #(load! page-num page-size source)}
        "刷新"]]]
     [antd/table {:rowKey "log_id" :dataSource (clj->js rows)
                  :pagination {:current page-num :pageSize page-size :total total :showSizeChanger true
                               :showTotal (fn [t] (str "共 " t " 条"))
                               :onChange (fn [p s] (set-page-num! p) (set-page-size! s))}
                  :columns (clj->js (log-columns))}]]))
