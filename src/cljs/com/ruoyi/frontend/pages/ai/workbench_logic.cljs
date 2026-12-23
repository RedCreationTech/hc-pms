(ns com.ruoyi.frontend.pages.ai.workbench-logic
  "HC-PMS AI 工作台与 MCP 管理页纯逻辑函数与业务快捷指令."
  (:require
    [clojure.string :as str]))


(def quick-prompts
  "工作台开箱即用的 HC-PMS 工业项目自然语言快捷指令 (按管理层/穿透/写入分组)."
  [{:label "管理层经营全景简报" :prompt "生成管理层经营全景简报" :tag "图表" :group "executive"}
   {:label "季度经营目标达成图" :prompt "查看季度经营目标达成" :tag "仪表" :group "executive"}
   {:label "项目组合进度与齐套" :prompt "查看项目组合看板" :tag "对比" :group "executive"}
   {:label "旗舰项目四算财务分析" :prompt "查看 HC-2026-EP08 财务四算" :tag "财务" :group "executive"}
   {:label "交付齐套与六类采购" :prompt "查看 HC-2026-EP08 工程交付齐套与采购" :tag "交付" :group "project"}
   {:label "治理风险与 G1-G8 关口" :prompt "查看 HC-2026-EP08 治理风险与关口" :tag "穿透" :group "project"}
   {:label "项目驾驶舱概览" :prompt "查看项目驾驶舱概览" :tag "概览" :group "project"}
   {:label "外部系统接口清单" :prompt "查看外部接口清单" :tag "集成" :group "project"}
   {:label "登记项目风险（二次确认）" :prompt "为 HC-2026-EP08 登记风险：进口伺服阀交期延期，概率4，影响5，措施启动备选供应商" :tag "写入" :group "write"}
   {:label "登记项目问题（二次确认）" :prompt "为 HC-2026-EP08 登记问题：现场装配工位压缩空气压力波动" :tag "写入" :group "write"}])


(def risk-meta
  {"read" {:label "只读" :color "blue"}
   "write" {:label "写操作" :color "orange"}
   "danger" {:label "高危操作" :color "red"}})


(defn risk-badge
  [risk]
  (get risk-meta (str risk) {:label "普通" :color "default"}))


(def action-status-meta
  {"pending" {:label "待确认" :color "processing"}
   "confirmed" {:label "已确认执行" :color "success"}
   "rejected" {:label "已取消" :color "default"}
   "failed" {:label "执行失败" :color "error"}})


(defn action-status-badge
  [status]
  (get action-status-meta (str status) {:label (str status) :color "default"}))


(defn filter-tools
  "按关键字和模块过滤 MCP 工具列表."
  [tools keyword-str module-filter]
  (let [kw (str/lower-case (str/trim (str (or keyword-str ""))))
        mf (when-not (or (str/blank? module-filter) (= "all" module-filter)) module-filter)]
    (filterv
      (fn [t]
        (let [m-ok? (or (nil? mf) (= mf (:module t)))
              kw-ok? (or (str/blank? kw)
                         (str/includes?
                           (str/lower-case (str (:name t) " " (:title t) " " (:description t)))
                           kw))]
          (and m-ok? kw-ok?)))
      (or tools []))))


(defn pretty-json
  [data]
  (try
    (js/JSON.stringify (clj->js data) nil 2)
    (catch :default _ (pr-str data))))


(defn parse-json-object
  [raw-str]
  (let [s (str/trim (str (or raw-str "")))]
    (if (str/blank? s)
      {:ok {}}
      (try
        (let [v (js->clj (js/JSON.parse s) :keywordize-keys true)]
          (if (map? v)
            {:ok v}
            {:error "参数必须是 JSON 对象（以 { 开头）"}))
        (catch :default _
          {:error "JSON 格式错误，请检查语法"})))))


(defn mcp-snippet-json
  [guide client-key]
  (if-let [snippet (get-in guide [:snippets client-key])]
    (pretty-json snippet)
    "{}"))
