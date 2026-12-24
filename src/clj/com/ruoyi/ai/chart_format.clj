(ns com.ruoyi.ai.chart-format
  "AI 工作台富图表与 GFM Markdown 格式化引擎.
   通过统一的 ```chart 与 ```suggestions 围栏协议驱动前端纯 SVG 可视化卡片,
   同时兼容内置自然语言引擎与外部 OpenAI 兼容模型, 彻底告别裸 JSON 输出."
  (:require
    [clojure.string :as str]
    [com.ruoyi.ai.common :as ai-common]))


(def ^:private status-cn
  {"draft" "草稿" "initiated" "已立项" "planning" "计划中" "execution" "执行中"
   "paused" "已暂停" "closing" "收尾中" "closed" "已关闭" "cancelled" "已取消"
   "approved" "已批准" "in_review" "待审批" "rejected" "已驳回" "received" "已到齐"
   "open" "待处理" "in_progress" "进行中" "todo" "未开始" "done" "已完成"
   "ready" "已就绪" "frozen" "已冻结" "not_started" "未发起" "waived" "已豁免"
   "blocker" "阻断" "major" "严重" "minor" "轻微" "not_configured" "未接入"})


(def ^:private cat-cn
  {"material" "材料" "labor" "人工" "manufacturing" "制造"
   "travel" "差旅" "other" "其他" "change_loss" "变更损失"})


(def ^:private metric-cn
  {"revenue" "季度收入" "gross_margin" "季度毛利"
   "closed_projects" "结项项目数" "on_time_rate" "准时结项率"})


(def ^:private proc-cat-cn
  {"long_lead" "长周期件" "key_part" "关键件" "outsourced" "外协件"
   "in_house" "自制件" "raw_material" "原材料" "standard" "标准件"})


(defn- cn [m k] (get m (str k) (str (or k "-"))))


(defn- chart-block
  [spec]
  (str "```chart\n" (ai-common/write-json spec) "\n```"))


(defn- suggestions-block
  [items]
  (str "```suggestions\n" (ai-common/write-json (vec items)) "\n```"))


(defn- md-table
  [headers rows]
  (if (empty? rows)
    "_暂无记录_"
    (let [sep (mapv (constantly "---") headers)
          fmt (fn [cells] (str "| " (str/join " | " (map #(str/replace (str (or % "-")) #"[\r\n|]+" " ") cells)) " |"))]
      (str/join "\n" (concat [(fmt headers) (fmt sep)] (map fmt rows))))))


(defn- join-blocks
  [& parts]
  (->> parts (remove str/blank?) (str/join "\n\n")))


(defn- num-val
  [v]
  (cond
    (number? v) (double v)
    (string? v) (or (try (Double/parseDouble (str/trim v)) (catch Exception _ nil)) 0.0)
    :else 0.0))


(defn- status-donut
  [title subtitle projects]
  (let [cnts (frequencies (map :status projects))
        data (mapv (fn [[k v]] {:label (cn status-cn k) :value v})
                   (sort-by second > cnts))]
    (when (seq data)
      (chart-block {:type "donut" :title title :subtitle subtitle :unit "个" :data data}))))


(defn- portfolio-progress-charts
  [cards]
  (let [shown (vec (take 8 cards))
        labels (mapv #(or (:project_no %) (:name %)) shown)
        pcts (mapv #(or (:overall_percent %) 0) shown)
        kits (mapv #(or (:kit_percent %) 0) shown)]
    (when (seq shown)
      [(chart-block {:type "hbar" :title "项目整体进度排名" :subtitle "按最新任务权重实时计算（%）" :unit "%"
                     :data (mapv (fn [p] {:label (str (:project_no p) " " (subs (str (:name p)) 0 (min 8 (count (str (:name p))))))
                                          :value (or (:overall_percent p) 0)
                                          :color (cond (>= (or (:overall_percent p) 0) 80) "#10b981"
                                                       (neg? (or (:days_to_end p) 0)) "#ef4444"
                                                       :else "#2563eb")})
                                 (sort-by #(or (:overall_percent %) 0) > shown))})
       (chart-block {:type "grouped-bar" :title "项目进度 vs BOM 齐套率对比" :subtitle "协同识别进度超前但齐套滞后的交付风险" :unit "%"
                     :categories labels
                     :series [{:name "整体进度" :color "#2563eb" :data pcts}
                              {:name "BOM 齐套率" :color "#10b981" :data kits}]})])))


(defn- format-executive-brief
  [d]
  (let [dash (:dashboard d)
        pf (:portfolio d)
        cards (or (:projects pf) [])
        pf-sum (:summary pf)
        t-rows (or (get-in d [:targets :rows]) [])
        avg-att (if (seq t-rows)
                  (int (Math/round (/ (reduce + 0.0 (map #(num-val (:achievement_pct %)) t-rows)) (count t-rows))))
                  nil)
        [hbar-c gbar-c] (portfolio-progress-charts cards)
        kpis [{:label "授权项目总数" :value (or (:total dash) (count cards)) :unit "个" :color "#2563eb" :sub "全周期在管"}
              {:label "执行与推进中" :value (or (:active dash) (:active pf-sum) 0) :unit "个" :color "#10b981" :sub "不含草稿/关闭"}
              {:label "已逾期项目" :value (or (:overdue dash) (:overdue pf-sum) 0) :unit "个"
               :color (if (pos? (or (:overdue dash) 0)) "#ef4444" "#64748b") :sub "需重点关注"}
              {:label "组合平均进度" :value (or (:average_percent pf-sum) 0) :unit "%" :color "#6366f1" :sub "权重汇总"}
              {:label "阻塞级问题" :value (or (:blocker_issues pf-sum) 0) :unit "项"
               :color (if (pos? (or (:blocker_issues pf-sum) 0)) "#f59e0b" "#10b981") :sub "待闭环项"}
              {:label "季度目标均值" :value (if avg-att avg-att "—") :unit (if avg-att "%" "") :color "#0ea5e9"
               :sub (if (:finance_visible d) "含财务口径" "仅数量口径")}]]
    (join-blocks
      "### 管理层经营全景简报"
      (str "> 数据实时汇总当前账号授权范围内的 **" (count cards) "** 个项目；"
           (if (:finance_visible d) "财务口径已按授权包含。" "当前账号仅展示非财务经营指标。"))
      (chart-block {:type "kpi" :title "核心经营指标速览" :subtitle "管理层一屏洞察" :items kpis})
      (status-donut "项目生命周期分布" "按当前所处状态统计" cards)
      hbar-c
      gbar-c
      (str "#### 重点项目台账摘要\n\n"
           (md-table ["项目编号" "项目名称" "状态" "进度" "齐套率" "阻断问题" "关口"]
                     (map (fn [p] [(:project_no p) (:name p) (cn status-cn (:status p))
                                   (str (or (:overall_percent p) 0) "%")
                                   (str (or (:kit_percent p) 0) "%")
                                   (or (:blocker_issues p) 0)
                                   (str (or (:gates_passed p) 0) "/" (or (:gates_total p) 0))])
                          (take 10 cards))))
      (suggestions-block ["查看季度经营目标达成"
                          "查看 HC-2026-EP08 财务四算"
                          "查看 HC-2026-EP08 工程交付齐套与采购"
                          "查看 HC-2026-EP08 治理风险与关口"]))))


(defn- format-dashboard
  [d]
  (let [total (or (:total d) 0)
        active (or (:active d) 0)
        overdue (or (:overdue d) 0)
        draft (or (:draft d) 0)]
    (join-blocks
      "### 项目驾驶舱汇总指标"
      (chart-block {:type "kpi" :title "驾驶舱核心计数" :subtitle "授权项目实时分布"
                    :items [{:label "项目总数" :value total :unit "个" :color "#2563eb"}
                            {:label "进行中项目" :value active :unit "个" :color "#10b981"}
                            {:label "已逾期项目" :value overdue :unit "个" :color (if (pos? overdue) "#ef4444" "#64748b")}
                            {:label "待立项草稿" :value draft :unit "个" :color "#f59e0b"}]})
      (chart-block {:type "bar" :title "项目状态结构柱状图" :subtitle "快速识别在制规模与逾期风险" :unit "个"
                    :data [{:label "项目总数" :value total :color "#2563eb"}
                           {:label "进行中" :value active :color "#10b981"}
                           {:label "已逾期" :value overdue :color "#ef4444"}
                           {:label "待立项" :value draft :color "#f59e0b"}]})
      (md-table ["指标" "数值"]
                [["项目总数" total] ["进行中项目" active] ["已逾期项目" overdue] ["待立项草稿" draft]])
      (suggestions-block ["生成管理层经营全景简报" "查看项目组合看板" "查看季度经营目标达成"]))))


(defn- format-portfolio
  [d]
  (let [cards (or (:projects d) [])
        sm (:summary d)
        [hbar-c gbar-c] (portfolio-progress-charts cards)]
    (join-blocks
      "### 项目组合看板"
      (chart-block {:type "kpi" :title "组合健康度概览"
                    :items [{:label "项目总数" :value (or (:total sm) (count cards)) :unit "个" :color "#2563eb"}
                            {:label "活跃项目" :value (or (:active sm) 0) :unit "个" :color "#10b981"}
                            {:label "平均进度" :value (or (:average_percent sm) 0) :unit "%" :color "#6366f1"}
                            {:label "逾期项目" :value (or (:overdue sm) 0) :unit "个" :color "#ef4444"}]})
      (status-donut "组合项目状态分布" "各阶段数量占比" cards)
      hbar-c
      gbar-c
      (md-table ["项目编号" "项目名称" "状态" "进度" "齐套率" "风险" "问题"]
                (map (fn [p] [(:project_no p) (:name p) (cn status-cn (:status p))
                              (str (or (:overall_percent p) 0) "%") (str (or (:kit_percent p) 0) "%")
                              (or (:open_risks p) 0) (or (:open_issues p) 0)])
                     (take 12 cards)))
      (suggestions-block ["生成管理层经营全景简报" "查看季度经营目标达成" "查看 HC-2026-EP08 工程交付齐套与采购"]))))


(defn- format-targets
  [d]
  (let [rows (or (:rows d) [])
        reached (count (filter #(>= (num-val (:achievement_pct %)) 100) rows))
        avg (if (seq rows)
              (int (Math/round (/ (reduce + 0.0 (map #(num-val (:achievement_pct %)) rows)) (count rows))))
              0)
        g-items (mapv (fn [r]
                        {:label (str (:year r) "Q" (:quarter r) " " (cn metric-cn (:metric r)))
                         :value (num-val (:achievement_pct r))
                         :actual (str (:actual r))
                         :target (str (:target_value r))
                         :unit (case (:metric r) "on_time_rate" "%" "closed_projects" "个" "元")})
                      rows)]
    (join-blocks
      "### 季度经营目标达成看板"
      (chart-block {:type "kpi" :title "目标达成汇总"
                    :items [{:label "考核指标数" :value (count rows) :unit "项" :color "#2563eb"}
                            {:label "已达标指标" :value reached :unit "项" :color "#10b981"}
                            {:label "推进中指标" :value (- (count rows) reached) :unit "项" :color "#f59e0b"}
                            {:label "平均达成率" :value avg :unit "%" :color "#6366f1"}]})
      (when (seq g-items)
        (chart-block {:type "gauge" :title "各指标达成率进度仪表"
                      :subtitle (if (:finance_visible d) "收入/毛利按当季已关闭项目批准决算口径" "仅统计数量与准时率")
                      :items g-items}))
      (md-table ["年度季度" "指标" "目标值" "实际值" "达成率"]
                (map (fn [r] [(str (:year r) " Q" (:quarter r)) (cn metric-cn (:metric r))
                              (:target_value r) (:actual r) (str (or (:achievement_pct r) 0) "%")])
                     rows))
      (suggestions-block ["生成管理层经营全景简报" "查看 HC-2026-EP08 财务四算" "查询项目列表"]))))


(defn- format-finance
  [d]
  (let [cm (:cost_margin d)
        by-kind (or (:by-kind cm) [])
        latest (last (filter :present by-kind))
        fc (:four_count d)
        fc-rows (or (:rows fc) [])
        cats (mapv #(cn cat-cn (:category %)) fc-rows)
        series (for [[k lbl col] [[:estimate "概算" "#94a3b8"] [:budget "预算" "#2563eb"]
                                  [:actual "核算" "#10b981"] [:settlement "决算" "#6366f1"]]]
                 {:name lbl :color col :data (mapv #(num-val (get % k)) fc-rows)})
        m-pct (or (:margin-pct latest) (:margin_pct latest))
        tax-str (if (:taxable latest) (str (or (:net_margin latest) "-")) "待配置税率")
        stage-lbl (get {"estimate" "概算" "budget" "预算" "actual" "核算" "settlement" "决算"} (:kind latest) "最新口径")]
    (join-blocks
      "### 项目四算财务与毛利分析"
      (chart-block {:type "kpi" :title (str "关键财务指标（" stage-lbl "已批准）")
                    :items [{:label "合同收入" :value (or (:revenue latest) "-") :unit "元" :color "#2563eb"}
                            {:label "最新成本" :value (or (:cost latest) "-") :unit "元" :color "#f59e0b"}
                            {:label "税前毛利" :value (or (:margin latest) "-") :unit "元" :color "#10b981"}
                            {:label "毛利率" :value (if (some? m-pct) m-pct "不可算") :unit (if (some? m-pct) "%" "") :color "#6366f1"}
                            {:label "税后净利" :value tax-str :unit (if (:taxable latest) "元" "") :color "#0ea5e9"}]})
      (when (seq fc-rows)
        (chart-block {:type "grouped-bar" :title "四算费用分类横向对比（概/预/核/决）"
                      :subtitle (str "币种：" (or (:currency fc) "CNY") " · 仅对比最新已批准版本") :unit "元"
                      :categories cats :series (vec series)}))
      (md-table ["费用类别" "概算" "预算" "核算" "决算"]
                (map (fn [r] [(cn cat-cn (:category r)) (or (:estimate r) "—")
                              (or (:budget r) "—") (or (:actual r) "—") (or (:settlement r) "—")])
                     fc-rows))
      (suggestions-block ["生成管理层经营全景简报" "查看季度经营目标达成" "查看 HC-2026-EP08 工程交付齐套与采购"]))))


(defn- format-delivery
  [d]
  (let [kr (:kitting_rollup d)
        ps (:procurement_summary d)
        procs (or (:procurements d) [])
        shorts (or (:shortages kr) [])
        g7 (get-in d [:handover_g7 :passed])]
    (join-blocks
      "### 工程交付、齐套与采购追踪"
      (chart-block {:type "kpi" :title "交付关键控制指标"
                    :items [{:label "BOM 齐套率" :value (or (:kit_percent kr) 0) :unit "%" :color "#2563eb"}
                            {:label "缺件行" :value (count shorts) :unit "行" :color (if (seq shorts) "#ef4444" "#10b981")}
                            {:label "采购追踪单" :value (or (:total ps) (count procs)) :unit "单" :color "#6366f1"}
                            {:label "交期延期" :value (or (:delayed ps) 0) :unit "单" :color (if (pos? (or (:delayed ps) 0)) "#ef4444" "#10b981")}
                            {:label "国际出口" :value (or (get-in d [:export_request_summary :total]) 0) :unit "单" :color "#8b5cf6"}
                            {:label "G7交底关口" :value (if g7 "已放行" "未放行") :unit "" :color (if g7 "#10b981" "#f59e0b")}]})
      (when (seq procs)
        (chart-block {:type "hbar" :title "采购追踪到货率（标红为已延期）" :unit "%"
                      :data (mapv (fn [p] {:label (str (:code p) " " (cn proc-cat-cn (:category p))
                                                       (when (:delayed p) " [延期]"))
                                           :value (or (:received_pct p) 0)
                                           :color (cond (:delayed p) "#ef4444"
                                                        (= "received" (:status p)) "#10b981"
                                                        :else "#2563eb")})
                                  (take 10 procs))}))
      (when (seq shorts)
        (str "#### 缺件清单下钻\n\n"
             (md-table ["BOM" "物料编码" "名称" "需求" "可用" "缺口"]
                       (map (fn [s] [(:bom_code s) (:code s) (:name s) (:quantity s) (:available_quantity s) (:shortage s)])
                            (take 10 shorts)))))
      (suggestions-block ["查看 HC-2026-EP08 治理风险与关口" "查看 HC-2026-EP08 财务四算" "生成管理层经营全景简报"]))))


(defn- format-governance
  [d]
  (let [risks (or (:risks d) [])
        issues (or (:issues d) [])
        gp (or (:gate_progress d) [])
        sev-cnt (frequencies (map :severity (remove #(= "closed" (:status %)) issues)))
        passed (count (filter :passed gp))]
    (join-blocks
      "### 项目治理风险、问题与关口摘要"
      (chart-block {:type "kpi" :title "治理健康度指标"
                    :items [{:label "登记风险" :value (count risks) :unit "项" :color "#f59e0b"}
                            {:label "活跃问题" :value (count (remove #(= "closed" (:status %)) issues)) :unit "项" :color "#ef4444"}
                            {:label "关口放行" :value (str passed "/" (count gp)) :unit "" :color "#10b981"}
                            {:label "DQ 确认" :value (count (or (:dqs d) [])) :unit "项" :color "#2563eb"}]})
      (when (seq sev-cnt)
        (chart-block {:type "donut" :title "未关闭问题严重度分布" :unit "项"
                      :data (mapv (fn [[k v]] {:label (cn status-cn k) :value v}) sev-cnt)}))
      (when (seq gp)
        (chart-block {:type "hbar" :title "G1–G8 关口检查通过率" :unit "%"
                      :data (mapv (fn [g] (let [tot (max 1 (or (:total_checks g) 1))
                                                ok (or (:passed_checks g) 0)]
                                            {:label (or (:title g) "-")
                                             :value (int (Math/round (/ (* 100.0 ok) tot)))
                                             :color (if (:passed g) "#10b981" "#2563eb")}))
                                  (take 10 gp))}))
      (when (seq risks)
        (str "#### 最新风险\n\n"
             (md-table ["编号" "标题" "评分" "目标日期"]
                       (map (fn [r] [(:code r) (:title r) (or (:score r) (str (:probability r) "×" (:impact r))) (:due_date r)])
                            (take 8 risks)))))
      (suggestions-block ["查看 HC-2026-EP08 工程交付齐套与采购" "查看 HC-2026-EP08 排程计划" "生成管理层经营全景简报"]))))


(defn- format-plan
  [d]
  (let [tasks (or (:tasks d) [])
        stages (or (:stage_progress d) [])
        evm (:evm d)]
    (join-blocks
      "### 项目排程计划与执行进展"
      (chart-block {:type "kpi" :title "计划执行指标"
                    :items [{:label "任务总数" :value (count tasks) :unit "项" :color "#2563eb"}
                            {:label "已完成" :value (count (filter #(= "done" (:status %)) tasks)) :unit "项" :color "#10b981"}
                            {:label "进行中" :value (count (filter #(= "in_progress" (:status %)) tasks)) :unit "项" :color "#6366f1"}
                            {:label "SPI 指数" :value (or (:spi evm) "—") :unit "" :color "#0ea5e9"}]})
      (when (seq stages)
        (chart-block {:type "hbar" :title "各阶段计划完成率" :unit "%"
                      :data (mapv (fn [s] {:label (or (:name s) (:code s)) :value (or (:percent s) 0)})
                                  (take 10 stages))}))
      (md-table ["WBS 编号" "任务名称" "状态" "进度" "计划结束"]
                (map (fn [t] [(:wbs_code t) (:name t) (cn status-cn (:status t))
                              (str (or (:percent t) 0) "%") (:planned_end t)])
                     (take 10 tasks))))))


(defn- format-ext-interfaces
  [d]
  (let [rows (or (:interfaces d) (:rows d) [])
        cnts (frequencies (map :status rows))]
    (join-blocks
      "### 外部系统集成就绪清单"
      (when (seq cnts)
        (chart-block {:type "donut" :title "外部系统接入状态分布" :unit "项"
                      :data (mapv (fn [[k v]] {:label (cn status-cn k) :value v}) cnts)}))
      (md-table ["系统/接口" "方向" "状态" "说明"]
                (map (fn [r] [(or (:system r) (:name r)) (or (:direction r) "-")
                              (cn status-cn (:status r)) (or (:note r) (:scope r) "-")])
                     (take 15 rows))))))


(defn- format-projects
  [d]
  (let [rows (take 15 (or (:rows d) []))]
    (join-blocks
      (str "共查询到 **" (or (:total d) (count rows)) "** 个项目（展示前 " (count rows) " 个）：")
      (status-donut "当前列表状态分布" "按项目状态统计" rows)
      (md-table ["项目编号" "项目名称" "客户" "状态" "负责人"]
                (map (fn [p] [(:project_no p) (:name p) (:customer p) (cn status-cn (:status p)) (:manager_name p)]) rows)))))


(defn- format-search
  [d]
  (let [rows (take 15 (or (:rows d) (:items d) []))]
    (join-blocks
      (str "全局检索命中 **" (count rows) "** 条结果：")
      (md-table ["类型" "编号" "标题/摘要" "项目"]
                (map (fn [r] [(or (:type r) (:kind r) "-") (or (:code r) (:project_no r) "-")
                              (or (:title r) (:name r) (:summary r) "-") (or (:project_no r) (:project_name r) "-")])
                     rows)))))


(defn- format-write-result
  [tool-name d]
  (let [rec (or (:result d) d)]
    (join-blocks
      (str "已成功执行 `" tool-name "` 并真实写入系统：")
      (md-table ["字段" "值"]
                [["记录编号" (or (:code rec) (:id rec) (:timesheet_id rec) "-")]
                 ["标题" (or (:title rec) (:note rec) "-")]
                 ["当前状态" (cn status-cn (or (:status rec) "已登记"))]
                 ["最新项目版本" (or (:project_version d) "-")]]))))


(defn- format-todo
  [d]
  (let [groups (remove #{:delivery_status :generated_at} (keys d))
        rows (for [g groups :let [v (get d g)] :when (sequential? v)] [(name g) (count v)])]
    (join-blocks
      "### 我的 PMS 待办汇总"
      (when (seq rows)
        (chart-block {:type "bar" :title "待办事项分类统计" :unit "项"
                      :data (mapv (fn [[k n]] {:label k :value n :color "#2563eb"}) rows)}))
      (md-table ["分组" "数量"] rows))))


(defn format-tool-response
  "将 MCP 工具执行结果格式化为图文并茂的 GFM Markdown + 图表协议回复."
  [tool-name res]
  (let [d (:data res)]
    (if-not (:ok? res)
      (str "执行 `" tool-name "` 未成功：" (or (:message res) "请检查权限或参数"))
      (case tool-name
        "pms_executive_brief" (format-executive-brief d)
        "pms_dashboard" (format-dashboard d)
        "pms_portfolio" (format-portfolio d)
        "pms_quarterly_targets" (format-targets d)
        "pms_get_finance" (format-finance d)
        "pms_get_delivery" (format-delivery d)
        "pms_get_governance" (format-governance d)
        "pms_get_plan" (format-plan d)
        "pms_external_interfaces" (format-ext-interfaces d)
        "pms_list_projects" (format-projects d)
        "pms_global_search" (format-search d)
        "pms_my_todo" (format-todo d)
        ("pms_create_risk" "pms_create_issue" "pms_log_timesheet") (format-write-result tool-name d)
        "pms_batch_create_plan" (str "### 已成功写入多级项目计划\n\n" (md-table ["指标" "数量"] [["新建任务/计划" (get-in d [:result :created_count] 0)] ["跳过重复编码" (get-in d [:result :skipped_count] 0)] ["建立前置依赖" (get-in d [:result :dependency_count] 0)] ["最新项目版本" (or (:project_version d) "-")]]))
        (str "已执行 `" tool-name "`，核心结果如下：\n\n"
             (md-table ["字段" "值"]
                       (for [[k v] (take 12 (if (map? d) d {:result d}))]
                         [(name k) (if (coll? v) (str "共 " (count v) " 项") (str v))])))))))
