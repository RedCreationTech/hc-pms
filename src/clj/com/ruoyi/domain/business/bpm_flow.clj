(ns com.ruoyi.domain.business.bpm-flow
  "BPMN XML ↔ 流程节点树 双向转换.
   纯 HTML/CSS flex 编辑器的工作模型是 vben 风格的节点树
   (childNode 主链 + conditionNodes 分支),保存时转回 BPMN XML 供 Flowable 部署.
   节点配置(config,审批人/抄送/超时/条件/延迟等)以
   <flowable:property name=\"nodeConfig\" value=\"JSON\"/> 形式内嵌于元素,
   实现配置的保存/加载 round-trip."
  (:require
    [cheshire.core :as json]
    [clojure.string :as str]))


;; ── BPMN XML 解析 ────────────────────────────────────────────────────

(def ^:private element-tags
  ["startEvent" "endEvent" "userTask" "exclusiveGateway" "parallelGateway"
   "inclusiveGateway" "intermediateCatchEvent" "serviceTask" "callActivity" "subProcess"])


(defn- attr
  "从字符串中提取第一个正则捕获组(无匹配返回 nil)."
  [re s]
  (when s (second (re-find re s))))


(defn- unescape-xml
  [s]
  (-> s
      (str/replace "&quot;" "\"")
      (str/replace "&lt;" "<")
      (str/replace "&gt;" ">")
      (str/replace "&amp;" "&")))


(defn- parse-mi-config
  "从 callActivity 块回读多实例配置:isSequential 标志与完成比例(百分比整数).
   非 callActivity 或没有多实例节点时返回 nil."
  [tag block]
  (when (= "callActivity" tag)
    (when-let [mb (re-find #"(?s)<multiInstanceLoopCharacteristics([^>]*)>(.*?)</multiInstanceLoopCharacteristics>" block)]
      (let [attrs (second mb)
            mi-body (nth mb 2)
            seq? (= "true" (attr #"isSequential=\"([^\"]*)\"" attrs))
            ratio (some-> (re-find #"nrOfCompletedInstances / nrOfInstances >= ([0-9.]+)" mi-body)
                          second Double/parseDouble)]
        {:mi-enable true
         :mi-sequential seq?
         :mi-ratio (when ratio (int (Math/round (* 100 ratio))))}))))


(defn- parse-node-config
  "元素块里的节点配置:先读 extensionElements 的 nodeConfig JSON,再叠加多实例回读值.
   JSON 非法时静默丢弃该部分, 不中断整个解析."
  [tag block body]
  (let [cfg (when-let [m (re-find #"name=\"nodeConfig\" value=\"([^\"]*)\"" body)]
              (try (json/parse-string (unescape-xml (second m)) true) (catch Exception _ nil)))]
    (merge cfg (parse-mi-config tag block))))


(defn- parse-element
  "单个 BPMN 元素块 -> 节点 map. 无 id 时返回 nil, 调用方据此跳过."
  [tag block]
  (when-let [id (attr #"id=\"([^\"]+)\"" block)]
    (let [body (or (attr (re-pattern (str "(?s)<" tag "\\b[^>]*?>(.*?)</" tag ">")) block) "")
          cfg (parse-node-config tag block body)]
      [id (cond-> {:type tag :name (or (attr #"name=\"([^\"]*)\"" block) "")}
            (attr #"flowable:assignee=\"([^\"]*)\"" block)
            (assoc :assignee (attr #"flowable:assignee=\"([^\"]*)\"" block))
            (attr #"flowable:candidateUsers=\"([^\"]*)\"" block)
            (assoc :candidate-users (str/split (attr #"flowable:candidateUsers=\"([^\"]*)\"" block) #",\s*"))
            (attr #"flowable:candidateGroups=\"([^\"]*)\"" block)
            (assoc :candidate-groups (str/split (attr #"flowable:candidateGroups=\"([^\"]*)\"" block) #",\s*"))
            cfg (assoc :config cfg))])))


(defn- parse-flow
  "单个 sequenceFlow 条目 -> 边 map. 缺 id 或 sourceRef 时返回 nil."
  [b]
  (let [el (if (string? b) b (first b))
        body (if (string? b) "" (second b))
        id (attr #"id=\"([^\"]+)\"" el)
        src (attr #"sourceRef=\"([^\"]+)\"" el)
        expr (some-> (attr #"(?s)conditionExpression[^>]*>(.*?)</conditionExpression>" body) unescape-xml)]
    (when (and id src)
      {:id id
       :src src
       :tgt (attr #"targetRef=\"([^\"]+)\"" el)
       :cond? (boolean expr)
       :expr expr})))


(defn- parse-elements
  "解析 BPMN XML:
   {:nodes {id {:type :name :assignee :candidate-users :candidate-groups :config}}
    :flows [{:id :src :tgt :cond? :expr}]}
   P1:callActivity 的 multiInstanceLoopCharacteristics 回读为子流程多实例配置(mi-*)."
  [x]
  (let [nodes (into {}
                    (keep identity
                          (for [tag element-tags
                                block (re-seq (re-pattern (str "(?s)<" tag "\\b[^>]*?(?:/>|>.*?</" tag ">)")) x)]
                            (parse-element tag block))))
        flows (into []
                    (keep identity
                          (for [b (concat (re-seq #"<sequenceFlow[^>]*?/>" x)
                                          (re-seq #"(?s)<sequenceFlow\b[^>]*?(?<!/)>(.*?)</sequenceFlow>" x))]
                            (parse-flow b))))]
    {:nodes nodes :flows flows}))


(defn- type-map
  "BPMN 元素类型 → 树节点类型(vben 风格)."
  [tag]
  (case tag
    "startEvent" "START_USER_NODE"
    "endEvent" "END_EVENT_NODE"
    "userTask" "USER_TASK_NODE"
    "serviceTask" "TRIGGER_NODE"
    "exclusiveGateway" "CONDITION_BRANCH_NODE"
    "parallelGateway" "PARALLEL_BRANCH_NODE"
    "inclusiveGateway" "INCLUSIVE_BRANCH_NODE"
    "intermediateCatchEvent" "DELAY_TIMER_NODE"
    "callActivity" "CHILD_PROCESS_NODE"
    "subProcess" "CHILD_PROCESS_NODE"
    "USER_TASK_NODE"))


(defn- tree-model-type
  "BPMN 节点 type + nodeConfig → 回读的树节点 m-type(还原抄送/办理人/路由节点)."
  [type config]
  (cond
    (= "COPY" (:node-kind config)) "COPY_TASK_NODE"
    (= "TRANSACTOR" (:nodeType config)) "TRANSACTOR_NODE"
    (and (= "exclusiveGateway" type) (seq (:groups config))) "ROUTER_BRANCH_NODE"
    :else (type-map type)))


(defn- tree-base-node
  "回读节点的基础字段(id/type/name)并带上 nodeConfig 与 flowable 原始审批人标识."
  [node-id m-type name config {:keys [assignee candidate-users candidate-groups]}]
  (cond-> {:id node-id :type m-type :name (if (str/blank? name) node-id name)}
    config (assoc :config config)
    ;; 直接以 BPMN 建模(无 nodeConfig)的模型仍携带 flowable 审批人原始标识, 供前端解析显示
    (seq candidate-users) (assoc :candidate-users candidate-users)
    (seq assignee) (assoc :assignee assignee)
    (seq candidate-groups) (assoc :candidate-groups candidate-groups)))


(defn- condition-node
  "条件分支里第 i 条条件出线 → 树节点(条件名的 child-node 递归展开)."
  [nodes i node-id c recurse]
  (when-let [ct (get nodes (:tgt c))]
    {:id (str "cond-" node-id "-" i)
     :name (str "条件" (inc i))
     :expression (:expr c)
     :child-node (recurse (:tgt c))}))


(defn- build-tree
  "BPMN 图 → 树.条件分支的默认出线目标若已被条件覆盖则不重复展开."
  [nodes flows node-id seen]
  (when (and node-id (not (contains? seen node-id)))
    (let [{:keys [type name config] :as node} (get nodes node-id)
          outs (filter #(= node-id (:src %)) flows)
          conds (filter :cond? outs)
          dflt (first (remove :cond? outs))
          m-type (tree-model-type type config)
          base (tree-base-node node-id m-type name config node)
          recurse (fn [id] (build-tree nodes flows id (conj seen node-id)))]
      (cond
        (and (str/includes? m-type "BRANCH") (seq conds))
        (let [cond-targets (set (map :tgt conds))
              child (when (and dflt (not (contains? cond-targets (:tgt dflt))))
                      (recurse (:tgt dflt)))]
          (assoc base
                 :condition-nodes
                 (vec (keep-indexed #(condition-node nodes %1 node-id %2 recurse) conds))
                 :child-node child))
        dflt (assoc base :child-node (recurse (:tgt dflt)))
        :else base))))


(defn bpmn->tree
  "BPMN XML 字符串 → 流程节点树(clojure 数据)."
  [xml]
  (let [{:keys [nodes flows]} (parse-elements xml)
        start-id (ffirst (filter (fn [[_ n]] (= "startEvent" (:type n))) nodes))]
    (when start-id
      (build-tree nodes flows start-id #{}))))


;; ── 树 → BPMN XML 生成 ──────────────────────────────────────────────

(defn- tree-node-type->bpmn
  "树节点类型 → BPMN 元素标签."
  [t]
  (case t
    "START_USER_NODE" "startEvent"
    "END_EVENT_NODE" "endEvent"
    "USER_TASK_NODE" "userTask"
    "TRANSACTOR_NODE" "userTask"
    "COPY_TASK_NODE" "userTask"
    "TRIGGER_NODE" "serviceTask"
    "CONDITION_BRANCH_NODE" "exclusiveGateway"
    "PARALLEL_BRANCH_NODE" "parallelGateway"
    "INCLUSIVE_BRANCH_NODE" "inclusiveGateway"
    "DELAY_TIMER_NODE" "intermediateCatchEvent"
    "CHILD_PROCESS_NODE" "callActivity"
    "ROUTER_BRANCH_NODE" "exclusiveGateway"
    "userTask"))


(defn- rules->expression
  "条件规则列表 → Flowable 表达式字符串(${days > 3 && amount < 100}).
   后端独立实现(与设计器 cljs 同名函数保持一致),供路由分支节点展开使用."
  [rules]
  (when (seq rules)
    (let [parts (keep (fn [{:keys [left-side op-code right-side]}]
                        (when (and (seq (str left-side)) (seq (str op-code)))
                          (str left-side " " op-code " " (or right-side ""))))
                      rules)]
      (when (seq parts)
        (str "${" (str/join " && " parts) "}")))))


(defn- listener-enabled?
  "nodeConfig.listeners 中某事件是否启用(兼容 keyword / 字符串 key)."
  [listeners event]
  (boolean (or (get-in listeners [(keyword event) :enable])
               (get-in listeners [(keyword event) "enable"])
               (get-in listeners [event :enable])
               (get-in listeners [event "enable"]))))


(defn- escape-xml
  [s]
  (-> (or s "")
      (str/replace "&" "&amp;")
      (str/replace "<" "&lt;")
      (str/replace ">" "&gt;")
      (str/replace "\"" "&quot;")))


(defn- group-ids
  "把 id 列表转成 Flowable identity group 格式:prefix:id1,prefix:id2."
  [prefix ids]
  (str/join "," (map #(str prefix ":" %) ids)))


(defn- users-attr
  [names]
  (str " flowable:candidateUsers=\"" (escape-xml names) "\""))


(defn- groups-attr
  [prefix ids]
  (str " flowable:candidateGroups=\"" (escape-xml (group-ids prefix ids)) "\""))


(def ^:private candidate-groups
  "候选策略 → [分组前缀, 取值参数字段]; 同类策略共用一种分组落地方式."
  {"ROLE" ["role" :role-ids]
   "DEPT_MEMBER" ["dept" :dept-ids]
   "DEPT_LEADER" ["dept-leader" :dept-ids]
   "MULTI_LEVEL_DEPT_LEADER" ["dept-leader" :dept-ids]
   "POST" ["post" :post-ids]})


(def ^:private candidate-users
  "候选策略 → 从 (candidate-param, groups) 取用户 id 序列的函数 (用户名在渲染时解析)."
  {"USER" (fn [param _] (or (:user-ids param) []))
   "USER_GROUP" (fn [param groups]
                  (mapcat #(get groups (str %) []) (map str (:user-group-ids param))))})


(defn- candidate-attrs
  "按 user-ids 类策略生成 candidateUsers; 用户名未知的不写出."
  [users id-fn param groups]
  (users-attr (str/join "," (keep #(get users (str %)) (id-fn param groups)))))


(defn- config->candidate-attrs
  "节点 config → Flowable 候选人属性(审批人设置落地为运行时可用).
   候选策略映射:
   USER                   → candidateUsers (逗号分隔用户名)
   ROLE/DEPT_MEMBER/POST  → candidateGroups (role:id / dept:id / post:id)
   DEPT_LEADER/MULTI...   → candidateGroups (dept-leader:id)
   USER_GROUP             → candidateUsers (分组 user_ids 展开为用户名,groups 为 {group-id [user-id]})
   抄送节点(copy-user-ids/copy-role-ids) → candidateUsers / candidateGroups(role:)
   INITIATOR_SELF/FORM_USER/FORM_DEPT_LEADER/EXPRESSION 等运行时策略
                          → 不生成静态候选,由 TaskListener create 事件解析(nodeConfig 保存配置)"
  [config users groups]
  (let [{:keys [candidate-strategy candidate-param copy-user-ids copy-role-ids]} config
        param (or candidate-param {})]
    (cond
      (seq copy-user-ids) (users-attr (str/join "," (keep #(get users (str %)) copy-user-ids)))
      (seq copy-role-ids) (groups-attr "role" copy-role-ids)
      (contains? candidate-users candidate-strategy)
      (candidate-attrs users (get candidate-users candidate-strategy) param groups)
      (contains? candidate-groups candidate-strategy)
      (let [[prefix key] (get candidate-groups candidate-strategy)]
        (groups-attr prefix (or (get param key) [])))
      :else "")))


(defn- delay-iso
  "延迟/超时 config → ISO8601 时长(如 PT6H,PT10S).固定日期时间模式(:time-date)不适用."
  [{:keys [time-duration time-unit]}]
  (when time-duration
    (let [suf (case (or time-unit "HOUR")
                "SECOND" "S" "MINUTE" "M" "DAY" "D" "H")]
      (str "PT" time-duration suf))))


(defn- delay-timer-body
  "P1 延迟器节点 body:固定日期时间模式(time-date)生成 timeDate,否则 timeDuration.
   附带 nodeConfig 属性保存模式配置,保证设计器回读还原."
  [config]
  (let [cfg (select-keys config [:time-duration :time-unit :timer-type :time-date])]
    (str "<extensionElements>"
         "<flowable:properties><flowable:property name=\"nodeConfig\" value=\""
         (escape-xml (json/generate-string cfg))
         "\"/></flowable:properties></extensionElements>"
         "<timerEventDefinition>"
         (if (seq (str (:time-date config)))
           (str "<timeDate xsi:type=\"tFormalExpression\">"
                (escape-xml (str (:time-date config))) "</timeDate>")
           (str "<timeDuration xsi:type=\"tFormalExpression\">"
                (delay-iso config) "</timeDuration>"))
         "</timerEventDefinition>")))


(defn- child-multi-instance-el
  "P1 子流程多实例元素:mi-enable 时在 callActivity 内生成 multiInstanceLoopCharacteristics.
   collection = ${miList_<id>}(发起时按 mi-source 注入);
   完成条件:mi-ratio ∈ [10,100) 时按比例通过,否则全部完成."
  [el-id config]
  (when (:mi-enable config)
    (let [ratio (some-> (:mi-ratio config) long)
          ratio-expr (when (and ratio (>= ratio 10) (< ratio 100))
                       (format "${nrOfCompletedInstances / nrOfInstances >= %.2f}" (double (/ ratio 100.0))))]
      (str "<multiInstanceLoopCharacteristics isSequential=\"" (boolean (:mi-sequential config)) "\""
           " flowable:collection=\"${miList_" el-id "}\""
           " flowable:elementVariable=\"miItem\">"
           "<completionCondition>"
           (or ratio-expr "${nrOfCompletedInstances >= nrOfInstances}")
           "</completionCondition></multiInstanceLoopCharacteristics>"))))


(defn- multi-completion-condition
  "多实例审批完成条件:ANY 或签(任一完成)/ALL 会签(全部)/RATIO 按比例."
  [method ratio]
  (case method
    "ANY" "${nrOfCompletedInstances >= 1}"
    "RATIO" (str "${nrOfCompletedInstances / nrOfInstances >= " (or ratio 0.6) "}")
    "${nrOfCompletedInstances >= nrOfInstances}"))


(defn- multi-instance-el
  "多实例审批元素:collection 按节点 id 命名(发起时注入 approverList_<id>).
   RANDOM 随机一人不是多实例,由 TaskListener create 时指定 assignee,不生成该元素."
  [el-id config]
  (when (and (= "USER" (:approve-type config))
             (not= "SEQUENTIAL" (or (:approve-method config) "SEQUENTIAL"))
             (not= "RANDOM" (:approve-method config)))
    (str "<multiInstanceLoopCharacteristics isSequential=\"false\""
         " flowable:collection=\"${approverList_" el-id "}\""
         " flowable:elementVariable=\"approver\">"
         "<completionCondition>"
         (multi-completion-condition (:approve-method config) (:approve-ratio config))
         "</completionCondition></multiInstanceLoopCharacteristics>")))


(defn- timeout-boundary-el
  "节点超时配置 → 非中断边界定时事件(触发时由 bpmTimeoutHandler 执行 REMINDER/AUTO_PASS/AUTO_REJECT).
   超时动作存边界事件自己的 nodeConfig 属性,TimeoutHandler 直接读取."
  [el-id config]
  (let [timeout (:timeout-handler config)]
    (when (and (:enable timeout)
               (pos? (or (:time-duration timeout) 0))
               (contains? #{"REMINDER" "AUTO_PASS" "AUTO_REJECT"} (:type timeout)))
      (str "<boundaryEvent id=\"timeout_" el-id "\" attachedToRef=\"" el-id "\" cancelActivity=\"false\">"
           "<extensionElements>"
           "<flowable:executionListener event=\"start\" delegateExpression=\"${bpmTimeoutHandler}\"/>"
           "<flowable:properties><flowable:property name=\"nodeConfig\" value=\""
           (escape-xml (json/generate-string {:timeout {:action (:type timeout)}}))
           "\"/></flowable:properties>"
           "</extensionElements>"
           "<timerEventDefinition><timeDuration xsi:type=\"tFormalExpression\">"
           (delay-iso timeout) "</timeDuration></timerEventDefinition>"
           "</boundaryEvent>"))))


(def ^:private task-node-types #{"USER_TASK_NODE" "TRANSACTOR_NODE" "COPY_TASK_NODE"})

(def ^:private user-task-types #{"USER_TASK_NODE" "TRANSACTOR_NODE"})


(defn- element-id
  "树节点 id → BPMN 元素 id. 结束节点保留原 id(
   路由分支可指向指定 end); 仅驳回类结束节点与旧 cond- 前缀需要改写成唯一 id."
  [id type counter]
  (cond
    (and (= type "END_EVENT_NODE") (str/starts-with? (or id "") "reject"))
    (str "rejectEnd" (swap! counter inc))
    (str/starts-with? (or id "") "cond-")
    (str "gw" (swap! counter inc))
    :else id))


(defn- node-attrs
  "元素开标签的属性串: id/name 加多实例 assignee, 跳过表达式, 触发器委托, 子流程
   calledElement 与网关 default 出线."
  [el-id node multi-el router? default-cid]
  (let [{:keys [id type name config]} node]
    (str " id=\"" el-id "\" name=\"" (escape-xml (or name id)) "\""
         (when multi-el " flowable:assignee=\"${approver}\"")
         (when (and (contains? user-task-types type) (seq (get-in config [:skip-expression])))
           (str " flowable:skipExpression=\"" (escape-xml (get-in config [:skip-expression])) "\""))
         (when (= type "TRIGGER_NODE")
           " flowable:delegateExpression=\"${bpmTriggerDelegate}\"")
         (when (and (= type "CHILD_PROCESS_NODE") (seq (:child-process-key config)))
           (str " flowable:calledElement=\"" (escape-xml (str (:child-process-key config))) "\""))
         (when default-cid
           (str " default=\"" el-id "_" default-cid "\"")))))


(defn- out-config
  "办理人/抄送节点写出前的 nodeConfig: 补 nodeType 供 TaskListener 分发."
  [node]
  (let [{:keys [type config]} node]
    (cond-> config
      (= "COPY_TASK_NODE" type) (assoc :nodeType "COPY_TASK")
      (= "TRANSACTOR_NODE" type) (assoc :nodeType "TRANSACTOR"))))


(defn- listener-el
  "节点 create/assignment/complete 监听器片段(仅带配置的人工节点)."
  [node]
  (let [{:keys [type config]} node]
    (when (and (contains? task-node-types type) (seq config))
      (str "<flowable:taskListener event=\"create\" delegateExpression=\"${bpmTaskListener}\"/>"
           (when (listener-enabled? (:listeners config) "assign")
             "<flowable:taskListener event=\"assignment\" delegateExpression=\"${bpmTaskListener}\"/>")
           (when (listener-enabled? (:listeners config) "complete")
             "<flowable:taskListener event=\"complete\" delegateExpression=\"${bpmTaskListener}\"/>")))))


(defn- child-process-body
  "子流程节点体: in/out 变量映射(发起人策略=START_USER 时自动透传 startUserId),
   nodeConfig 与多实例元素."
  [el-id config]
  (let [cfg (or config {})
        in-mappings (vec (:in-mappings cfg))
        in-mappings (if (and (= "START_USER" (:initiator-strategy cfg))
                             (not (some #(= "startUserId" (str (:source %))) in-mappings)))
                      (conj in-mappings {:source "startUserId" :target "startUserId"})
                      in-mappings)
        out-mappings (vec (:out-mappings cfg))
        mapping (fn [tag ms]
                  (apply str
                         (map (fn [{:keys [source target]}]
                                (when (and (seq (str source)) (seq (str target)))
                                  (str "<flowable:" tag " source=\"" (escape-xml (str source))
                                       "\" target=\"" (escape-xml (str target)) "\"/>")))
                              ms)))]
    (str "<extensionElements>"
         (mapping "in" in-mappings)
         (mapping "out" out-mappings)
         "<flowable:properties><flowable:property name=\"nodeConfig\" value=\""
         (escape-xml (json/generate-string (assoc cfg :in-mappings in-mappings)))
         "\"/></flowable:properties></extensionElements>"
         (child-multi-instance-el el-id cfg))))


(defn- node-config-ext
  "nodeConfig 扩展元素片段: 把 v 序列化为 JSON 放进 flowable:property."
  [v]
  (str "<extensionElements><flowable:properties><flowable:property name=\"nodeConfig\" value=\""
       (escape-xml (json/generate-string v))
       "\"/></flowable:properties></extensionElements>"))


(defn- task-node-body
  "人工节点体: 监听器 + nodeConfig + 多实例元素."
  [node multi-el]
  (str "<extensionElements>"
       (listener-el node)
       "<flowable:properties><flowable:property name=\"nodeConfig\" value=\""
       (escape-xml (json/generate-string (out-config node)))
       "\"/></flowable:properties></extensionElements>"
       (when multi-el multi-el)))


(defn- node-body
  "元素体(无体返回 nil): 路由/触发器/子流程各自结构, 人工节点带 nodeConfig 与多实例元素."
  [node el-id router? multi-el]
  (let [{:keys [type config]} node
        body-of {"TRIGGER_NODE" #(when (seq config) (node-config-ext config))
                 "CHILD_PROCESS_NODE" #(child-process-body el-id config)
                 "DELAY_TIMER_NODE" #(delay-timer-body config)}]
    (cond
      (and router? (seq config)) (node-config-ext (select-keys config [:groups]))
      (contains? body-of type) ((get body-of type))
      (and (contains? task-node-types type) (seq (out-config node))) (task-node-body node multi-el)
      :else nil)))


(defn- sequence-flow-xml
  "单条顺序流 → XML. cond? 为真时带 conditionExpression(缺省 approved==true)."
  [{:keys [src tgt cond? expr]}]
  (if cond?
    (str "<sequenceFlow id=\"" src "_" tgt "\" sourceRef=\"" src "\" targetRef=\"" tgt "\">"
         "<conditionExpression xsi:type=\"tFormalExpression\">"
         (escape-xml (or expr "${approved == true}"))
         "</conditionExpression></sequenceFlow>")
    (str "<sequenceFlow id=\"" src "_" tgt "\" sourceRef=\"" src "\" targetRef=\"" tgt "\"/>")))


(defn- branch-flow-specs
  "条件分支节点: 各条件出线 + 默认出线(如有). 返回顺序流描述列表."
  [el-id cond-flows default-cid]
  (cond-> (vec cond-flows)
    default-cid (conj {:src el-id :tgt default-cid :cond? false})))


(defn- router-flow-specs
  "路由分支节点: 每组 目标节点+规则 生成一条条件出线; 空目标跳过."
  [el-id config]
  (->> (:groups config)
       (keep (fn [{:keys [target-node-id rules]}]
               (when (seq (str target-node-id))
                 {:src el-id :tgt (str target-node-id)
                  :cond? true
                  :expr (or (rules->expression rules) "${approved == true}")})))
       vec))


(defn- element-xml
  "节点自身的元素 XML(自闭合或带 body)与可选超时边界事件 XML.
   返回 nil 或 {:element xml :timeout xml}."
  [tag el-id node cand multi-el router? default-cid]
  (let [attrs (node-attrs el-id node multi-el router? default-cid)
        body (node-body node el-id router? multi-el)
        element (if body
                  (str "<" tag attrs cand ">" body "</" tag ">")
                  (str "<" tag attrs cand "/>"))
        timeout-el (when (contains? user-task-types (:type node))
                     (timeout-boundary-el el-id (:config node)))]
    {:element element :timeout timeout-el}))


(defn- emit-children
  "按原展开次序先出线后递归: 分支节点出条件线/默认线; 路由节点先写规则线再递归子节点;
   普通节点只递归子节点."
  [emit el-id branch? router? cond-flows default-cid config child-node add-flow!]
  (if branch?
    (run! add-flow! (branch-flow-specs el-id cond-flows default-cid))
    (do
      (when router?
        (run! add-flow! (router-flow-specs el-id config)))
      (when child-node (emit child-node el-id)))))


(defn- condition-flow-specs
  "条件分支节点的各条件出线: 先展开子节点拿到目标 id, 再按条件表达式生成出线描述."
  [el-id condition-nodes emit]
  (mapv (fn [cn]
          (let [cid (emit (:child-node cn) nil)]
            {:src el-id :tgt cid :cond? true
             :expr (or (:expression cn) "${approved == true}")}))
        condition-nodes))


(defn- node-shape
  "树节点的 BPMN 形态: 路由分支渲染为排他网关, 条件分支需有子条件节点才成立."
  [{:keys [type condition-nodes]}]
  (let [router? (= type "ROUTER_BRANCH_NODE")]
    {:router? router?
     :tag (if router? "exclusiveGateway" (tree-node-type->bpmn type))
     :branch? (boolean (and (str/includes? (or type "") "BRANCH") (seq condition-nodes)))}))


(defn- emit-node
  "把一棵节点树展开为元素 XML 与出线: 先递归子节点拿到网关 default 目标 id, 再写本体."
  [node parent-id {:keys [parts flows gw-counter users groups emit]}]
  (let [{:keys [id type child-node condition-nodes config]} node
        {:keys [router? tag branch?]} (node-shape node)
        el-id (element-id id type gw-counter)
        cand (config->candidate-attrs config users groups)
        ;; 先递归子节点拿到出线目标 id(网关 default 属性需要默认线 id)
        cond-flows (when branch? (condition-flow-specs el-id condition-nodes emit))
        default-cid (when (and branch? child-node) (emit child-node nil))
        multi-el (when (contains? user-task-types type) (multi-instance-el el-id config))
        {:keys [element timeout]} (element-xml tag el-id node cand multi-el router? default-cid)
        add-flow! (fn [flow] (swap! flows conj flow))]
    (swap! parts conj element)
    (when timeout (swap! parts conj timeout))
    (when parent-id
      (add-flow! {:src parent-id :tgt el-id :cond? false}))
    (emit-children emit el-id branch? router? cond-flows default-cid config child-node
                   add-flow!)
    el-id))


(defn- bpmn-envelope
  "把已展开的元素与出线包成可部署的 BPMN XML; model-key 作为 process id."
  [model-key parts flows]
  (str "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
       "<definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\""
       " xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\""
       " xmlns:flowable=\"http://flowable.org/bpmn\""
       " xmlns:bpmndi=\"http://www.omg.org/spec/BPMN/20100524/DI\""
       " xmlns:dc=\"http://www.omg.org/spec/DD/20100524/DC\""
       " xmlns:di=\"http://www.omg.org/spec/DD/20100524/DI\""
       " id=\"def\" targetNamespace=\"http://bpmn.io/schema/bpmn\">"
       "<process id=\"" (escape-xml (or model-key "p")) "\" isExecutable=\"true\">"
       (apply str parts)
       (apply str (map sequence-flow-xml flows))
       "</process></definitions>"))


(defn tree->bpmn
  "流程节点树 → BPMN XML 字符串.
   model-key 作为 BPMN process id,保证部署后流程定义 key 与模型 key 一致.
   users 是 {user-id user-name} 映射,用于 USER/USER_GROUP/抄送策略生成 candidateUsers 用户名.
   groups 是 {group-id [user-id ...]} 映射(可选),用于 USER_GROUP 策略展开."
  ([root model-key] (tree->bpmn root model-key nil))
  ([root model-key users] (tree->bpmn root model-key users nil))
  ([root model-key users groups]
   (let [parts (atom [])
         flows (atom [])
         gw-counter (atom 0)
         ctx {:parts parts :flows flows :gw-counter gw-counter :users users :groups groups}
         emit (fn emit [node parent-id] (emit-node node parent-id (assoc ctx :emit emit)))]
     (emit root nil)
     (bpmn-envelope model-key @parts @flows))))
