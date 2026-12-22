(ns com.ruoyi.ai.builtin-planner
  "面向 HC-PMS 工业项目业务的自然语言内置意图解析与 Markdown 格式化引擎."
  (:require
    [clojure.string :as str]
    [com.ruoyi.ai.common :as ai-common]
    [com.ruoyi.mcp.tools :as tools])
  (:import
    (java.time
      LocalDate)))


(defn- extract-field
  [text patterns]
  (some (fn [re]
          (when-let [m (re-find re text)]
            (str/trim (if (vector? m) (second m) m))))
        patterns))


(defn- clean-title
  [s fallback]
  (let [v (-> (str (or s ""))
              str/trim
              (str/replace #"^[「“\"'`]+|[」”\"'`]+$" "")
              (str/replace #"[，。,;；]+$" ""))]
    (if (seq v) v fallback)))


(defn- extract-project-hint
  [text]
  (or (extract-field text [#"(DEMO-SEED-\d+)" #"(PRJ-[A-Za-z0-9-]+)" #"(HC-[A-Za-z0-9-]+)"])
      (extract-field text [#"(?:项目|针对|在)[:：\s]*([A-Za-z0-9_-]{3,40})"])))


(defn- resolve-project
  "根据文本中的项目编号/关键词或默认首个执行中项目解析真实 project."
  [ctx actor text]
  (let [res (tools/invoke-tool ctx actor "read_only" "pms_list_projects" {:page 1 :size 50})
        rows (or (get-in res [:data :rows]) [])
        hint (extract-project-hint text)
        lower-t (str/lower-case (str text))]
    (or (when hint
          (some (fn [p]
                  (let [hl (str/lower-case hint)]
                    (when (or (= hl (str/lower-case (str (:project_no p))))
                              (str/includes? (str/lower-case (str (:name p))) hl)
                              (= hint (:project_id p)))
                      p)))
                rows))
        (some (fn [p]
                (let [pn (str/lower-case (str (:project_no p)))
                      nm (str/lower-case (str (:name p)))]
                  (when (or (and (seq pn) (str/includes? lower-t pn))
                            (and (>= (count nm) 4) (str/includes? lower-t nm)))
                    p)))
              rows)
        (first (filter #(= "execution" (:status %)) rows))
        (first rows))))


(defn- parse-int-clamped
  [s default-val lo hi]
  (let [v (or (some-> s str/trim parse-long) default-val)]
    (max lo (min hi v))))


(defn- parse-create-risk
  [ctx actor text]
  (when-let [proj (resolve-project ctx actor text)]
    (let [raw-title (extract-field text [#"(?:风险标题|标题|风险)[:：\s]*([^，。,;；\n]+)"
                                         #"(?:登记|新增|创建)(?:一条)?(?:新)?风险[，,:：\s]*(?:叫|为|是)?([^，。,;；\n]+)"])
          title (clean-title raw-title "待跟进项目交付风险")
          prob (parse-int-clamped (extract-field text [#"(?:概率|probability)[:：\s]*(\d+)"]) 4 1 5)
          impact (parse-int-clamped (extract-field text [#"(?:影响|impact)[:：\s]*(\d+)"]) 4 1 5)
          mitigation (or (extract-field text [#"(?:缓解措施|措施|对策|mitigation)[:：\s]*([^，。,;；\n]+)"])
                         "制定替代备选方案并每周在例会跟踪整改进展")
          due (or (extract-field text [#"(20\d{2}-\d{2}-\d{2})"])
                  (str (.plusDays (LocalDate/now) 7)))]
      {:tool "pms_create_risk"
       :summary (str "为项目「" (:project_no proj) " " (:name proj) "」登记风险「" title "」")
       :arguments {:project_id (:project_id proj)
                   :title title
                   :probability prob
                   :impact impact
                   :mitigation mitigation
                   :due_date due}})))


(defn- parse-create-issue
  [ctx actor text]
  (when-let [proj (resolve-project ctx actor text)]
    (let [raw-title (extract-field text [#"(?:问题标题|标题|问题)[:：\s]*([^，。,;；\n]+)"
                                         #"(?:登记|新增|创建)(?:一条)?(?:新)?问题[，,:：\s]*(?:叫|为|是)?([^，。,;；\n]+)"])
          title (clean-title raw-title "待处理现场协调问题")
          sev (cond
                (re-find #"阻断|紧急|blocker" (str/lower-case text)) "blocker"
                (re-find #"轻微|一般|minor" (str/lower-case text)) "minor"
                :else "major")
          due (or (extract-field text [#"(20\d{2}-\d{2}-\d{2})"])
                  (str (.plusDays (LocalDate/now) 5)))]
      {:tool "pms_create_issue"
       :summary (str "为项目「" (:project_no proj) " " (:name proj) "」登记问题「" title "」")
       :arguments {:project_id (:project_id proj)
                   :title title
                   :severity sev
                   :due_date due}})))


(defn- project-scoped-plan
  [tool-name ctx actor text]
  (when-let [proj (resolve-project ctx actor text)]
    {:tool tool-name
     :arguments {:project_id (:project_id proj)}}))


(defn- search-keyword
  [text]
  (-> (or (extract-field text [#"(?:检索|搜索|查找|查询|关键字|关键词)[:：\s]*([^，。,;；\s]+)"
                               #"找(?:一下)?([^，。,;；\s]+?)(?:相关|资料|信息|$)"])
          "双行星")
      (clean-title "双行星")))


(def ^:private write-rules
  [{:re #"(?:登记|新增|新建|创建).*风险" :f parse-create-risk}
   {:re #"(?:登记|新增|新建|创建).*问题" :f parse-create-issue}])


(def ^:private read-rules
  [{:re #"驾驶舱|概览|统计|汇总|首页|总览"
    :f (fn [_ _ _] {:tool "pms_dashboard" :arguments {}})}
   {:re #"组合看板|项目组合"
    :f (fn [_ _ _] {:tool "pms_portfolio" :arguments {}})}
   {:re #"经营目标|季度目标"
    :f (fn [_ _ _] {:tool "pms_quarterly_targets" :arguments {}})}
   {:re #"外部接口|接口清单|集成"
    :f (fn [_ _ _] {:tool "pms_external_interfaces" :arguments {}})}
   {:re #"流程待办|审批待办|bpm"
    :f (fn [_ _ _] {:tool "bpm_my_todo" :arguments {:page 1 :size 20}})}
   {:re #"待办|逾期任务"
    :f (fn [_ _ _] {:tool "pms_my_todo" :arguments {}})}
   {:re #"身份|whoami|权限|我是谁"
    :f (fn [_ _ _] {:tool "whoami" :arguments {}})}
   {:re #"排程|计划|wbs|关键路径|evm"
    :f (partial project-scoped-plan "pms_get_plan")}
   {:re #"治理|风险|问题|变更|gate|章程|文档"
    :f (partial project-scoped-plan "pms_get_governance")}
   {:re #"交付|齐套|bom|装配|试验|发运"
    :f (partial project-scoped-plan "pms_get_delivery")}
   {:re #"财务|四算|成本|毛利|预算"
    :f (partial project-scoped-plan "pms_get_finance")}
   {:re #"工时"
    :f (partial project-scoped-plan "pms_get_timesheets")}
   {:re #"收尾|结项|移交|复盘"
    :f (partial project-scoped-plan "pms_get_closure")}
   {:re #"检索|搜索|查找"
    :f (fn [_ _ t] {:tool "pms_global_search" :arguments {:keyword (search-keyword t) :limit 20}})}
   {:re #"项目详情"
    :f (partial project-scoped-plan "pms_get_project")}
   {:re #"项目|台账|列表"
    :f (fn [_ _ t]
          (let [st (cond
                     (str/includes? t "执行") "execution"
                     (str/includes? t "草稿") "draft"
                     (str/includes? t "收尾") "closing"
                     (str/includes? t "关闭") "closed"
                     :else nil)]
            {:tool "pms_list_projects"
             :arguments (cond-> {:page 1 :size 20} st (assoc :status st))}))}])


(defn plan-intent
  "解析用户自然语言指令为 {:tool :arguments :summary}, 未命中返回 nil."
  [ctx actor raw-text]
  (let [text (str/trim (str (or raw-text "")))
        lower (str/lower-case text)]
    (or (some (fn [{:keys [re f]}]
                (when (re-find re text) (f ctx actor text)))
              write-rules)
        (some (fn [{:keys [re f]}]
                (when (re-find re lower) (f ctx actor text)))
              read-rules))))


(defn- md-table
  [headers rows]
  (if (empty? rows)
    "_暂无记录_"
    (let [sep (mapv (constantly "---") headers)
          fmt-row (fn [cells] (str "| " (str/join " | " (map #(str/replace (str (or % "-")) #"[\r\n|]+" " ") cells)) " |"))]
      (str/join "\n" (concat [(fmt-row headers) (fmt-row sep)] (map fmt-row rows))))))


(defn- format-dashboard
  [d]
  (str "### 项目驾驶舱汇总指标\n\n"
       (md-table ["指标" "数值"]
                 [["项目总数" (:total d)]
                  ["进行中项目" (:active d)]
                  ["已逾期项目" (:overdue d)]
                  ["待立项草稿" (:draft d)]])))


(defn- format-projects
  [d]
  (let [rows (take 15 (or (:rows d) []))]
    (str "共查询到 **" (or (:total d) (count rows)) "** 个项目（展示前 " (count rows) " 个）：\n\n"
         (md-table ["项目编号" "项目名称" "客户" "状态" "负责人"]
                   (map (fn [p] [(:project_no p) (:name p) (:customer p) (:status p) (:manager_name p)]) rows)))))


(defn- format-governance
  [d]
  (let [risks (take 8 (or (:risks d) []))
        issues (take 8 (or (:issues d) []))]
    (str "### 项目治理摘要\n\n"
         "- 风险数量：**" (count (or (:risks d) [])) "** · 问题数量：**" (count (or (:issues d) [])) "** · 变更数量：**" (count (or (:changes d) [])) "**\n\n"
         (when (seq risks)
           (str "#### 最新风险\n\n"
                (md-table ["编号" "标题" "等级/评分" "目标日期"]
                          (map (fn [r] [(:code r) (:title r) (or (:score r) (str (:probability r) "×" (:impact r))) (:due_date r)]) risks))
                "\n\n"))
         (when (seq issues)
           (str "#### 最新问题\n\n"
                (md-table ["编号" "标题" "严重等级" "计划日期"]
                          (map (fn [i] [(:code i) (:title i) (:severity i) (:due_date i)]) issues)))))))


(defn- format-search
  [d]
  (let [rows (take 15 (or (:rows d) (:items d) []))]
    (str "全局检索命中 **" (count rows) "** 条结果：\n\n"
         (md-table ["类型" "编号" "标题/摘要" "项目"]
                   (map (fn [r] [(or (:type r) (:kind r) "-")
                                 (or (:code r) (:project_no r) "-")
                                 (or (:title r) (:name r) (:summary r) "-")
                                 (or (:project_no r) (:project_name r) "-")])
                        rows)))))


(defn- format-write-result
  [tool-name d]
  (let [rec (or (:result d) d)]
    (str "已成功执行 `" tool-name "` 并真实写入系统：\n\n"
         (md-table ["字段" "值"]
                   [["记录编号" (or (:code rec) (:id rec) (:timesheet_id rec) "-")]
                    ["标题" (or (:title rec) (:note rec) "-")]
                    ["当前状态" (or (:status rec) "已登记")]
                    ["最新项目版本" (or (:project_version d) "-")]]))))


(defn format-tool-response
  "将 MCP 工具执行结果格式化为清晰易读的 GFM Markdown 回复."
  [tool-name res]
  (let [d (:data res)]
    (cond
      (not (:ok? res)) (str "执行 `" tool-name "` 未成功：" (or (:message res) "请检查权限或参数"))
      (= "pms_dashboard" tool-name) (format-dashboard d)
      (= "pms_list_projects" tool-name) (format-projects d)
      (= "pms_get_governance" tool-name) (format-governance d)
      (= "pms_global_search" tool-name) (format-search d)
      (#{"pms_create_risk" "pms_create_issue" "pms_log_timesheet"} tool-name) (format-write-result tool-name d)
      :else (str "已执行 `" tool-name "`，返回结果：\n\n```json\n"
                 (ai-common/truncate-str (ai-common/write-json d) 3000)
                 "\n```"))))


(def help-message
  "未命中内置指令时的中文引导说明."
  (str "我可以帮您用自然语言查询与管理 HC-PMS 工业项目，试试这样说：\n\n"
       "- **项目概览**：`查看项目驾驶舱概览`、`查询在制项目列表`、`查看项目组合看板`、`查看季度经营目标`\n"
       "- **深度穿透**：`查看 DEMO-SEED-04 的治理风险与问题`、`查看 DEMO-SEED-04 排程计划`、`查看 DEMO-SEED-04 交付齐套`、`查看 DEMO-SEED-04 财务四算`\n"
       "- **全局检索与待办**：`全局检索 双行星`、`查看我的待办`、`查看外部接口清单`\n"
       "- **受控写入（默认二次确认）**：`为 DEMO-SEED-04 登记风险：进口伺服阀交期延期，概率4，影响5，措施启动备选供应商`\n\n"
       "提示：在「MCP 与模型」页面配置 OpenAI / DeepSeek / 通义千问 / Ollama 等兼容模型后，即可支持任意复杂多步对话与自动工具编排。"))
