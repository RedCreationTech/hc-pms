(ns com.ruoyi.ai.plan-generator
  "AI 驱动多级 WBS 项目计划草案生成器: 优先调用激活的外部 OpenAI 兼容大模型 (DeepSeek 等),
   自动清洗 JSON/防环/校验 CPM 排程; 不可用或异常时优雅降级为内置工业装备 5 级排程生成器."
  (:require
    [cheshire.core :as json]
    [clojure.string :as str]
    [com.ruoyi.ai.llm :as llm]
    [com.ruoyi.domain.ai.provider :as ai-provider]
    [com.ruoyi.domain.pms.governance.store :as governance]
    [com.ruoyi.domain.pms.kernel :as kernel]
    [com.ruoyi.domain.pms.planning.builder :as builder]
    [com.ruoyi.domain.pms.planning.schedule :as schedule]
    [com.ruoyi.domain.pms.planning.store :as store]
    [com.ruoyi.domain.pms.rules :as rules])
  (:import
    (java.time
      LocalDate)))


(defn- safe-active-provider
  [svc]
  (try
    (when-let [qf (:query-fn svc)]
      (ai-provider/resolve-active-provider qf {:timeout-ms 75000} nil))
    (catch Exception _ nil)))


(defn- extract-json-object
  "从可能包含 ```json 围栏或说明文字的大模型回复中提取首个 JSON 对象."
  [raw]
  (let [s (str/trim (str (or raw "")))
        stripped (-> s
                     (str/replace #"^```(?:json)?\s*" "")
                     (str/replace #"\s*```$" "")
                     str/trim)
        i (.indexOf stripped "{")
        j (.lastIndexOf stripped "}")]
    (when (and (>= i 0) (> j i))
      (try
        (json/parse-string (subs stripped i (inc j)) true)
        (catch Exception _ nil)))))


(defn- sanitize-llm-draft
  "清洗大模型生成的任务与依赖, 去重/防自环/破环, 确保 100% 可通过服务端 DAG 与 CPM 校验."
  [parsed prefix default-start]
  (let [raw-tasks (vec (filter map? (:tasks parsed)))
        raw-deps (vec (filter map? (:dependencies parsed)))
        seen (atom #{})
        code-map (atom {})
        clean-tasks
        (vec (keep-indexed
               (fn [idx t]
                 (let [orig (str/trim (str (or (:wbs_code t) (str prefix "-" (inc idx)))))
                       clean-code (let [c (if (> (count orig) 56) (subs orig 0 56) orig)]
                                    (if (contains? @seen c) (str c "-" (inc idx)) c))
                       tt (let [v (str/lower-case (str/trim (str (or (:task_type t) "task"))))]
                            (if (contains? #{"summary" "task" "milestone"} v) v "task"))
                       dur (if (= tt "task")
                             (let [n (cond (integer? (:duration_days t)) (:duration_days t)
                                           (number? (:duration_days t)) (int (Math/round (double (:duration_days t))))
                                           :else 5)]
                               (max 1 (min 180 n)))
                             0)
                       start-str (let [s (some-> (:start_date t) str str/trim)]
                                   (if (and s (re-matches #"\d{4}-\d{2}-\d{2}" s)) s default-start))
                       nm (str/trim (str (or (:name t) clean-code)))]
                   (when (and (not (str/blank? nm)) (not (contains? @seen clean-code)))
                     (swap! seen conj clean-code)
                     (swap! code-map assoc orig clean-code)
                     {:wbs_code clean-code
                      :name (subs nm 0 (min 180 (count nm)))
                      :task_type tt
                      :duration_days dur
                      :start_date start-str
                      :parent_code (some-> (:parent_code t) str str/trim not-empty)
                      :stage_code (some-> (:stage_code t) str str/trim not-empty)
                      :description (some-> (:description t) str str/trim not-empty)})))
               (take 60 raw-tasks)))
        ;; 确保 parent_code 仅指向存在的 summary 节点
        by-code (into {} (map (juxt :wbs_code identity) clean-tasks))
        final-tasks (mapv (fn [t]
                            (let [mapped-pc (some-> (:parent_code t) (as-> p (get @code-map p p)))
                                  valid-pc (when (and mapped-pc
                                                      (not= mapped-pc (:wbs_code t))
                                                      (= "summary" (:task_type (get by-code mapped-pc))))
                                             mapped-pc)]
                              (assoc t :parent_code valid-pc)))
                          clean-tasks)
        ;; 再次按父子拓扑顺序检查无环
        ordered-tasks (try
                        (builder/topo-sort-batch final-tasks #{})
                        (catch Exception _
                          ;; 如模型意外构造了环, 安全去掉成环 parent_code 保留任务
                          (mapv #(assoc % :parent_code nil) final-tasks)))
        leaf-codes (set (map :wbs_code (remove #(= "summary" (:task_type %)) ordered-tasks)))
        ;; 逐条加入依赖, 遇环自动跳过
        leaf-stubs (mapv #(assoc % :task_id (:wbs_code %)) (remove #(= "summary" (:task_type %)) ordered-tasks))
        accepted-deps (atom [])
        accepted-pairs (atom #{})]
    (doseq [d raw-deps
            :let [pc (some-> (:predecessor_code d) str str/trim (as-> p (get @code-map p p)))
                  sc (some-> (:successor_code d) str str/trim (as-> p (get @code-map p p)))
                  dt (let [v (str/upper-case (str/trim (str (or (:dependency_type d) "FS"))))]
                       (if (contains? #{"FS" "SS" "FF" "SF"} v) v "FS"))
                  lag (if (number? (:lag_days d)) (max -30 (min 60 (int (Math/round (double (:lag_days d)))))) 0)]
            :when (and (contains? leaf-codes pc)
                       (contains? leaf-codes sc)
                       (not= pc sc)
                       (not (contains? @accepted-pairs [pc sc])))]
      (let [cand {:predecessor_id pc :successor_id sc :dependency_type dt :lag_days lag}]
        (when (try (schedule/topological-order leaf-stubs (conj @accepted-deps cand)) true (catch Exception _ false))
          (swap! accepted-pairs conj [pc sc])
          (swap! accepted-deps conj cand))))
    {:thinking_steps (let [steps (vec (filter string? (:thinking_steps parsed)))]
                       (if (seq steps) steps
                           ["解析项目基础信息与交付结构" "按工业装备标准拆解多级 WBS 计划树" "建立前置逻辑依赖并完成无环校验"]))
     :tasks ordered-tasks
     :dependencies (mapv (fn [d]
                           {:predecessor_code (:predecessor_id d)
                            :successor_code (:successor_id d)
                            :dependency_type (:dependency_type d)
                            :lag_days (:lag_days d)})
                         @accepted-deps)}))


(defn- compute-preview
  [project tasks deps calendar]
  (let [by-code (into {} (map-indexed (fn [i t] [(:wbs_code t) (assoc t :task_id (str "tmp-" i))]) tasks))
        sched-tasks (mapv (fn [t]
                            (let [st (get by-code (:wbs_code t))
                                  pid (when-let [pc (:parent_code t)] (:task_id (get by-code pc)))]
                              (assoc st :parent_id pid)))
                          tasks)
        sched-deps (keep (fn [d]
                           (let [p (get by-code (:predecessor_code d))
                                 s (get by-code (:successor_code d))]
                             (when (and p s)
                               {:predecessor_id (:task_id p)
                                :successor_id (:task_id s)
                                :dependency_type (or (:dependency_type d) "FS")
                                :lag_days (or (:lag_days d) 0)})))
                         deps)
        sched (schedule/schedule project sched-tasks (vec sched-deps) calendar)
        sched-by-id (into {} (map (juxt :task_id identity) (:tasks sched)))
        enriched (mapv (fn [t]
                         (let [tmp-id (:task_id (get by-code (:wbs_code t)))
                               sc (get sched-by-id tmp-id)]
                           (assoc t
                                  :planned_start (or (:start_date sc) (:start_date t))
                                  :planned_end (or (:end_date sc) (:start_date t))
                                  :critical (boolean (:critical sc)))))
                       tasks)]
    {:tasks enriched
     :schedule_preview {:start_date (:start_date sched)
                        :end_date (:end_date sched)
                        :working_days (:working_days sched)
                        :critical_count (count (:critical_path sched))}}))


(defn- build-builtin-draft
  "确定性多级工业装备 WBS 计划生成器 (离线 / 降级兜底 / 单元测试)."
  [project nodes reqs prompt depth prefix start-date]
  (let [fast-track? (or (str/includes? (str prompt) "加速") (str/includes? (str prompt) "并行") (str/includes? (str prompt) "SS"))
        sub-nodes (filterv #(= "sub" (:node_type %)) nodes)
        machine-nodes (filterv #(= "machine" (:node_type %)) nodes)
        primary-sub (or (first sub-nodes) {:name "制浆与主线单元"})
        m1 (or (first machine-nodes) {:name "核心主机#1"})
        m2 (second machine-nodes)
        c (fn [suffix] (str prefix "." suffix))
        dep-type (if fast-track? "SS" "FS")
        tasks
        (vec (concat
               [{:wbs_code (c "A") :name "立项与范围管理" :task_type "summary" :duration_days 0 :start_date start-date :parent_code nil :stage_code "S1"}
                {:wbs_code (c "A.01") :name "项目章程与团队任命" :task_type "task" :duration_days 3 :start_date start-date :parent_code (c "A") :stage_code "S1"}
                {:wbs_code (c "A.02") :name "启动会与主计划基线评审" :task_type "milestone" :duration_days 0 :start_date start-date :parent_code (c "A") :stage_code "S1"}
                {:wbs_code (c "B") :name "设计准备与长周期预投" :task_type "summary" :duration_days 0 :start_date start-date :parent_code nil :stage_code "S1"}
                {:wbs_code (c "B.01") :name "现场工勘与URS技术冻结" :task_type "task" :duration_days 5 :start_date start-date :parent_code (c "B") :stage_code "S1"
                 :description (when (seq reqs) (str "覆盖 " (count reqs) " 条已登记需求"))}
                {:wbs_code (c "B.02") :name "长周期物料预投申请" :task_type "task" :duration_days 4 :start_date start-date :parent_code (c "B") :stage_code "S1"}
                {:wbs_code (c "B.03") :name "原材料预投与直发清单确认" :task_type "task" :duration_days 3 :start_date start-date :parent_code (c "B") :stage_code "S1"}
                {:wbs_code (c "C") :name "研发设计与工程图纸" :task_type "summary" :duration_days 0 :start_date start-date :parent_code nil :stage_code "S2"}
                {:wbs_code (c "C.01") :name (:name primary-sub) :task_type "summary" :duration_days 0 :start_date start-date :parent_code (c "C") :stage_code "S2"}]
               (if (>= depth 4)
                 (concat
                   [{:wbs_code (c "C.01.01") :name "核心装备产品线设计" :task_type "summary" :duration_days 0 :start_date start-date :parent_code (c "C.01") :stage_code "S2"}
                    {:wbs_code (c "C.01.01.01") :name (:name m1) :task_type "summary" :duration_days 0 :start_date start-date :parent_code (c "C.01.01") :stage_code "S2"}]
                   (if (>= depth 5)
                     [{:wbs_code (c "C.01.01.01.01") :name "详细设计分解包" :task_type "summary" :duration_days 0 :start_date start-date :parent_code (c "C.01.01.01") :stage_code "S2"}
                      {:wbs_code (c "C.01.01.01.01.01") :name "机械结构与BOM出图" :task_type "task" :duration_days 12 :start_date start-date :parent_code (c "C.01.01.01.01") :stage_code "S2"}
                      {:wbs_code (c "C.01.01.01.01.02") :name "电气控制与PLC程序" :task_type "task" :duration_days 10 :start_date start-date :parent_code (c "C.01.01.01.01") :stage_code "S2"}
                      {:wbs_code (c "C.01.01.01.01.03") :name "DQ设计确认与签认" :task_type "milestone" :duration_days 0 :start_date start-date :parent_code (c "C.01.01.01.01") :stage_code "S2"}]
                     [{:wbs_code (c "C.01.01.01.01") :name "机械与电气详细设计" :task_type "task" :duration_days 12 :start_date start-date :parent_code (c "C.01.01.01") :stage_code "S2"}
                      {:wbs_code (c "C.01.01.01.02") :name "DQ设计确认里程碑" :task_type "milestone" :duration_days 0 :start_date start-date :parent_code (c "C.01.01.01") :stage_code "S2"}])
                   (when m2
                     [{:wbs_code (c "C.01.01.02") :name (:name m2) :task_type "summary" :duration_days 0 :start_date start-date :parent_code (c "C.01.01") :stage_code "S2"}
                      {:wbs_code (c "C.01.01.02.01") :name (str (:name m2) " 协同与接口设计") :task_type "task" :duration_days 10 :start_date start-date :parent_code (c "C.01.01.02") :stage_code "S2"}]))
                 [{:wbs_code (c "C.01.01") :name "机械电气协同设计" :task_type "task" :duration_days 12 :start_date start-date :parent_code (c "C.01") :stage_code "S2"}
                  {:wbs_code (c "C.01.02") :name "DQ设计确认里程碑" :task_type "milestone" :duration_days 0 :start_date start-date :parent_code (c "C.01") :stage_code "S2"}])
               [{:wbs_code (c "D") :name "零件齐套与采购管理" :task_type "summary" :duration_days 0 :start_date start-date :parent_code nil :stage_code "S3"}
                {:wbs_code (c "D.01") :name "冻结BOM与六类采购跟踪" :task_type "task" :duration_days 10 :start_date start-date :parent_code (c "D") :stage_code "S3"}
                {:wbs_code (c "D.02") :name "齐套率核验与G4放行" :task_type "milestone" :duration_days 0 :start_date start-date :parent_code (c "D") :stage_code "S3"}
                {:wbs_code (c "E") :name "车间六步装配与调试" :task_type "summary" :duration_days 0 :start_date start-date :parent_code nil :stage_code "S4"}
                {:wbs_code (c "E.01") :name "上岛定位与机电装配" :task_type "task" :duration_days 12 :start_date start-date :parent_code (c "E") :stage_code "S4"}
                {:wbs_code (c "E.02") :name "单机交检/连线交检/下岛" :task_type "task" :duration_days 5 :start_date start-date :parent_code (c "E") :stage_code "S4"}
                {:wbs_code (c "F") :name "厂内试验与现场交付" :task_type "summary" :duration_days 0 :start_date start-date :parent_code nil :stage_code "S5"}
                {:wbs_code (c "F.01") :name "SIT联调与FAT出厂验收" :task_type "task" :duration_days 8 :start_date start-date :parent_code (c "F") :stage_code "S5"}
                {:wbs_code (c "F.02") :name "发运放行/交底G7/现场SAT" :task_type "task" :duration_days 10 :start_date start-date :parent_code (c "F") :stage_code "S7"}
                {:wbs_code (c "F.03") :name "客户终验与结项归档" :task_type "milestone" :duration_days 0 :start_date start-date :parent_code (c "F") :stage_code "S8"}]))
        design-leaf (if (>= depth 5) (c "C.01.01.01.01.01")
                        (if (>= depth 4) (c "C.01.01.01.01") (c "C.01.01")))
        elec-leaf (when (>= depth 5) (c "C.01.01.01.01.02"))
        dq-ms (if (>= depth 5) (c "C.01.01.01.01.03")
                  (if (>= depth 4) (c "C.01.01.01.02") (c "C.01.02")))
        deps (vec (remove nil?
                          [{:predecessor_code (c "A.01") :successor_code (c "A.02") :dependency_type "FS" :lag_days 0}
                           {:predecessor_code (c "A.02") :successor_code (c "B.01") :dependency_type "FS" :lag_days 0}
                           {:predecessor_code (c "B.01") :successor_code (c "B.02") :dependency_type "FS" :lag_days 0}
                           {:predecessor_code (c "B.02") :successor_code (c "B.03") :dependency_type "SS" :lag_days 1}
                           {:predecessor_code (c "B.01") :successor_code design-leaf :dependency_type "FS" :lag_days 0}
                           (when elec-leaf {:predecessor_code design-leaf :successor_code elec-leaf :dependency_type (if fast-track? "SS" "FS") :lag_days (if fast-track? 2 0)})
                           {:predecessor_code (or elec-leaf design-leaf) :successor_code dq-ms :dependency_type "FS" :lag_days 0}
                           {:predecessor_code dq-ms :successor_code (c "D.01") :dependency_type "FS" :lag_days 0}
                           {:predecessor_code (c "B.02") :successor_code (c "D.01") :dependency_type dep-type :lag_days 0}
                           {:predecessor_code (c "D.01") :successor_code (c "D.02") :dependency_type "FS" :lag_days 0}
                           {:predecessor_code (c "D.02") :successor_code (c "E.01") :dependency_type "FS" :lag_days 0}
                           {:predecessor_code (c "E.01") :successor_code (c "E.02") :dependency_type "FS" :lag_days 0}
                           {:predecessor_code (c "E.02") :successor_code (c "F.01") :dependency_type "FS" :lag_days 0}
                           {:predecessor_code (c "F.01") :successor_code (c "F.02") :dependency_type "FS" :lag_days 0}
                           {:predecessor_code (c "F.02") :successor_code (c "F.03") :dependency_type "FS" :lag_days 0}]))]
    {:thinking_steps [(str "读取项目《" (:name project) "》及 " (count nodes) " 个 PBS 交付结构节点")
                      (str "按目标深度 " depth " 级拆解立项、设计准备/长周期预投、研发设计、齐套、六步装配与试验验收")
                      (str "依据" (if fast-track? "并行搭接 (SS)" "标准顺序 (FS)") "构建 " (count deps) " 条前置逻辑依赖并通过无环验证")
                      "完成 CPM 关键路径与总工期试算"]
     :tasks tasks
     :dependencies deps}))


(defn- call-llm-for-draft
  [provider project nodes reqs existing-codes prompt depth prefix start-date target-end]
  (let [sys-prompt (str "你是 HC-PMS 工业非标装备项目管理系统的高级计划专家。"
                        "请根据项目信息与用户诉求，输出**严格合法的 JSON 对象**（不要包含任何额外说明文字）。\n"
                        "JSON 结构：\n"
                        "{\n"
                        "  \"thinking_steps\": [\"步骤1\", \"步骤2\", \"步骤3\", \"步骤4\"],\n"
                        "  \"tasks\": [\n"
                        "    {\"wbs_code\": \"编码\", \"name\": \"名称\", \"task_type\": \"summary|task|milestone\", "
                        "\"parent_code\": \"父summary编码或null\", \"duration_days\": 整数(summary和milestone必须0, task至少1), "
                        "\"start_date\": \"YYYY-MM-DD\", \"stage_code\": \"S1..S8\"}\n"
                        "  ],\n"
                        "  \"dependencies\": [\n"
                        "    {\"predecessor_code\": \"前置非summary编码\", \"successor_code\": \"后续非summary编码\", "
                        "\"dependency_type\": \"FS|SS|FF|SF\", \"lag_days\": 0}\n"
                        "  ]\n"
                        "}\n"
                        "要求：\n"
                        "1. 所有 wbs_code 必须以 `" prefix ".` 开头，避免与已有编码冲突。\n"
                        "2. 严格构造 1 到 " depth " 级树状结构（父级必须是 summary，按顺序先父后子），总节点数 22–34 条。\n"
                        "3. 包含立项管理、设计准备（含长周期物料预投/原材料预投）、研发设计（细分到单元/单机）、零件齐套(G4)、六步装配、SIT/FAT、发运交底与现场SAT，并含 3–5 个 milestone 里程碑。\n"
                        "4. dependencies 仅连接两个不同的 task/milestone，严禁循环依赖。")
        user-prompt (str "项目编号：" (:project_no project)
                         "\n项目名称：" (:name project)
                         "\n项目开始日期：" start-date
                         (when (seq target-end) (str "\n目标完工日期：" target-end))
                         "\nPBS结构节点：" (json/generate-string (mapv #(select-keys % [:node_code :node_type :name]) nodes))
                         "\n已登记URS需求数：" (count reqs)
                         "\n已有WBS编码（请避开）：" (str/join ", " (take 30 existing-codes))
                         "\n用户要求：" (if (str/blank? prompt) "生成适合工业整线交付的多级标准计划树与里程碑" prompt))
        cfg {:base-url (:base_url provider)
             :api-key (:api_key provider)
             :model (:model provider)
             :temperature "0.2"
             :timeout-ms 75000
             :max-tokens 4096
             :thinking {:type "disabled"}
             :response-format {:type "json_object"}}
        res (llm/chat-completions! cfg
                                   [{:role "system" :content sys-prompt}
                                    {:role "user" :content user-prompt}]
                                   nil)
        parsed (extract-json-object (:content res))]
    (when-not (and parsed (seq (:tasks parsed)))
      (throw (ex-info "模型返回未能解析出有效计划 JSON" {:raw (subs (str (:content res)) 0 (min 200 (count (str (:content res)))))})))
    (sanitize-llm-draft parsed prefix start-date)))


(defn generate-plan-draft!
  "生成只读多级计划草案 (供前端渐进式生长演示与人工确认写入, 不直接修改数据库)."
  [svc actor project-id body]
  (rules/object! body [:prompt :depth :target_end_date :start_date])
  (let [ctx (kernel/read! svc actor project-id "pms:project:edit"
                          (fn [q project]
                            {:project project
                             :nodes (vec (q :pms/nodes {:project_id (:project_id project)}))
                             :reqs (->> (governance/records q project "requirement") governance/latest
                                        (filterv #(not= "discarded" (:status %))))
                             :tasks (store/rows q project :planning/tasks)
                             :calendar (:calendar (store/plan q project))}))
        project (:project ctx)
        existing-codes (set (map :wbs_code (:tasks ctx)))
        prompt (str/trim (str (or (:prompt body) "")))
        depth (let [d (:depth body)] (if (integer? d) (max 3 (min 5 d)) 5))
        start-date (or (some-> (:start_date body) (rules/date! "计划开始日期"))
                       (:start_date project)
                       (str (LocalDate/now)))
        target-end (some-> (:target_end_date body) (rules/date! "目标完工日期"))
        prefix (loop [n 1]
                 (let [p (if (= n 1) "AI" (str "AI" n))]
                   (if (some #(str/starts-with? (str %) (str p ".")) existing-codes)
                     (recur (inc n))
                     p)))
        provider (safe-active-provider svc)
        use-llm? (and provider (= "openai" (:provider_type provider)) (not (str/blank? (:base_url provider))))
        draft-res (if use-llm?
                    (try
                      {:draft (call-llm-for-draft provider project (:nodes ctx) (:reqs ctx) existing-codes prompt depth prefix start-date target-end)
                       :engine (str (or (:provider_name provider) (:model provider)))
                       :engine_type "llm"
                       :model (:model provider)
                       :fallback false}
                      (catch Exception e
                        {:draft (build-builtin-draft project (:nodes ctx) (:reqs ctx) prompt depth prefix start-date)
                         :engine "内置工业装备排程引擎（已自动兜底）"
                         :engine_type "builtin"
                         :model "builtin-wbs-v1"
                         :fallback true
                         :fallback_reason (.getMessage e)}))
                    {:draft (build-builtin-draft project (:nodes ctx) (:reqs ctx) prompt depth prefix start-date)
                     :engine "内置工业装备排程引擎"
                     :engine_type "builtin"
                     :model "builtin-wbs-v1"
                     :fallback false})
        raw-draft (:draft draft-res)
        aligned-tasks (if target-end
                        (builder/backward-align-tasks project (:tasks raw-draft) (:dependencies raw-draft) (:calendar ctx) target-end)
                        (:tasks raw-draft))
        preview (compute-preview project aligned-tasks (:dependencies raw-draft) (:calendar ctx))
        tasks-out (:tasks preview)
        summary-counts {:plan_count (count (filter #(= "summary" (:task_type %)) tasks-out))
                        :task_count (count (filter #(= "task" (:task_type %)) tasks-out))
                        :milestone_count (count (filter #(= "milestone" (:task_type %)) tasks-out))
                        :dependency_count (count (:dependencies raw-draft))
                        :total_count (count tasks-out)}]
    {:engine (:engine draft-res)
     :engine_type (:engine_type draft-res)
     :model (:model draft-res)
     :fallback (:fallback draft-res)
     :fallback_reason (:fallback_reason draft-res)
     :thinking_steps (:thinking_steps raw-draft)
     :tasks tasks-out
     :dependencies (:dependencies raw-draft)
     :schedule_preview (:schedule_preview preview)
     :summary_counts summary-counts
     :target_end_date target-end}))
