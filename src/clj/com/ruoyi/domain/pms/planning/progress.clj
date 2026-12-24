(ns com.ruoyi.domain.pms.planning.progress
  "阶段权重进度卷积与主/子/单机结构进度只读派生 (B02/B03): 读取时按叶子任务完成百分比与工期加权计算, 不落库."
  (:require
    [com.ruoyi.domain.pms.read-model :as rm]))


(defn- inherit
  "任务未直接声明阶段/节点时, 沿 WBS 父链向上继承最近的声明值."
  [by-id task key]
  (loop [current task depth 0]
    (cond (nil? current) nil
          (some? (get current key)) (get current key)
          (> depth 40) nil
          :else (recur (get by-id (:parent_id current)) (inc depth)))))


(defn task-node
  "返回任务直接声明或沿父链继承的结构节点 id."
  [tasks task]
  (inherit (into {} (map (juxt :task_id identity) tasks)) task :node_id))


(defn- weighted-percent
  "按工期加权的完成百分比 (整数), 无任务返回 0."
  [tasks]
  (let [weights (map #(max 1 (or (:duration_days %) 1)) tasks)
        total (reduce + 0 weights)]
    (rm/mean-int total (reduce + 0 (map * (map #(or (:percent_complete %) 0) tasks) weights)))))


(defn leaf-rows
  "为每个叶子任务标注其阶段与节点归属 (沿父链继承)."
  [tasks]
  (let [by-id (into {} (map (juxt :task_id identity) tasks))]
    (->> tasks
         (remove #(= "summary" (:task_type %)))
         (mapv #(assoc % :stage (inherit by-id % :stage_code) :node (inherit by-id % :node_id))))))


(defn node-descendants
  "返回节点及其全部后代节点 id 集合."
  [nodes node-id]
  (loop [result #{node-id} frontier [node-id]]
    (let [children (map :node_id (filter #(contains? (set frontier) (:parent_id %)) nodes))]
      (if (empty? children) result (recur (into result children) (vec children))))))


(defn rollup
  "输出阶段卷积 (权重来自模板实例, 无模板时等权), 结构节点卷积与总体进度."
  [tasks nodes stages]
  (let [leaves (leaf-rows tasks)
        declared (seq stages)
        stage-defs (if declared
                     stages
                     (let [codes (distinct (remove nil? (map :stage leaves)))]
                       (mapv (fn [code] {:code code :name code :weight (if (seq codes) (int (/ 100 (count codes))) 100)}) codes)))
        stage-rows (mapv (fn [stage]
                           (let [rows (filter #(= (:code stage) (:stage %)) leaves)]
                             (assoc stage :task_count (count rows) :done_count (count (filter #(= "done" (:status %)) rows))
                                    :percent (weighted-percent rows))))
                         stage-defs)
        unassigned (filter #(nil? (:stage %)) leaves)
        weight-total (reduce + 0 (map :weight stage-rows))
        overall (if (pos? weight-total)
                  (rm/mean-int weight-total (reduce + 0 (map #(* (:weight %) (:percent %)) stage-rows)))
                  (weighted-percent leaves))
        main? (fn [node] (= "main" (:node_type node)))
        node-rows (mapv (fn [node]
                          (let [ids (node-descendants nodes (:node_id node))
                                rows (if (main? node) leaves (filter #(contains? ids (:node %)) leaves))]
                            {:node_id (:node_id node) :parent_id (:parent_id node) :node_type (:node_type node)
                             :node_code (:node_code node) :name (:name node)
                             :task_count (count rows) :done_count (count (filter #(= "done" (:status %)) rows))
                             :percent (weighted-percent rows)}))
                        nodes)]
    {:source (if declared "template" "equal_weights")
     :overall_percent overall :leaf_count (count leaves)
     :stages stage-rows
     :unassigned_task_count (count unassigned) :unassigned_percent (weighted-percent unassigned)
     :nodes node-rows}))


(def ^:private level-labels
  "汇总计划层级中文名称."
  {1 "一级计划" 2 "二级计划" 3 "三级计划" 4 "四级计划" 5 "五级计划"})


(defn plan-level-label
  "根据任务类型与树深度生成计划层级标签."
  [task-type level]
  (case task-type
    "summary" (get level-labels level (str level "级计划"))
    "milestone" "里程碑"
    "任务"))


(defn- wbs-depth
  "沿 parent_id 计算 1-based WBS 层级, 带环检测."
  [by-id task-id]
  (loop [id task-id seen #{} depth 1]
    (let [pid (when-let [t (get by-id id)] (not-empty (:parent_id t)))]
      (if (or (nil? pid) (seen pid) (not (contains? by-id pid)) (> depth 40))
        depth
        (recur pid (conj seen id) (inc depth))))))


(defn- descendant-leaves
  "收集某个汇总任务下所有后代非汇总任务 (带 visited 环守卫)."
  [children-by-parent root-id]
  (loop [stack (vec (get children-by-parent root-id)) seen #{root-id} leaves []]
    (if (empty? stack)
      leaves
      (let [cur (peek stack)
            rest-stack (pop stack)
            tid (:task_id cur)]
        (if (seen tid)
          (recur rest-stack seen leaves)
          (if (= "summary" (:task_type cur))
            (recur (into rest-stack (get children-by-parent tid)) (conj seen tid) leaves)
            (recur rest-stack (conj seen tid) (conj leaves cur))))))))


(defn- rollup-status
  "按后代叶子状态派生汇总节点展示状态 (不写库)."
  [leaves percent]
  (cond
    (empty? leaves) "todo"
    (every? #(= "done" (:status %)) leaves) "done"
    (some #(= "blocked" (:status %)) leaves) "blocked"
    (or (some #(#{"in_progress" "done"} (:status %)) leaves) (pos? percent)) "in_progress"
    :else "todo"))


(defn tree-rollup
  "计算每个任务的树形只读派生信息: wbs_level / child_count / rollup_percent / rollup_status."
  [tasks]
  (let [by-id (into {} (map (juxt :task_id identity) tasks))
        children-by-parent (group-by :parent_id tasks)]
    (into {} (map (fn [t]
                    (let [tid (:task_id t)
                          level (wbs-depth by-id tid)
                          child-count (count (get children-by-parent tid))]
                      [tid (if (= "summary" (:task_type t))
                             (let [leaves (descendant-leaves children-by-parent tid)
                                   pct (weighted-percent leaves)]
                               {:wbs_level level :child_count child-count
                                :rollup_percent pct :rollup_status (rollup-status leaves pct)})
                             {:wbs_level level :child_count child-count
                              :rollup_percent (or (:percent_complete t) 0)
                              :rollup_status (or (:status t) "todo")})]))
                  tasks))))
