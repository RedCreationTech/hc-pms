(ns com.ruoyi.frontend.pages.pms.finance-matrix
  "四算全景、按产品线展开、10 项工业成本差异矩阵、决算双毛利率对照与变更成本专表 (F08 + PPT P54-57)."
  (:require
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [reagent.core :as r]))


(def category-labels
  [["material" "直接材料"] ["debugging" "新增调试试制"] ["project_fee" "项目费用"]
   ["labor" "直接人工"] ["manufacturing" "制造费用"] ["commission" "佣金"]
   ["freight" "运输费"] ["travel" "差旅/销售费用"] ["change_loss" "变更损失"]
   ["other" "其他分摊"]])


(defn- latest-approved-by-kind
  [cost-versions]
  (reduce (fn [acc cv]
            (if (not= "approved" (:status cv))
              acc
              (let [k (:kind cv)
                    prior (get acc k)]
                (if (or (nil? prior) (>= (or (:version_no cv) 0) (or (:version_no prior) 0)))
                  (assoc acc k cv)
                  acc))))
          {} cost-versions))


(defn- parse-money
  [v]
  (let [n (js/parseFloat (str (or v "0")))]
    (if (js/Number.isFinite n) n 0)))


(defn- fmt-money
  [n]
  (.toFixed (double (or n 0)) 2))


(defn- fmt-pct
  [v]
  (when (some? v)
    (str (.toFixed (double v) 1) "%")))


(defn- sum-cat
  [cv cat]
  (if-not cv
    nil
    (reduce + 0 (map #(parse-money (:amount %))
                     (filter #(= cat (:category %)) (:entries cv))))))


(defn- matrix-rows
  [by-kind]
  (mapv (fn [[cat label]]
          (let [est (sum-cat (get by-kind "estimate") cat)
                bud (sum-cat (get by-kind "budget") cat)
                act (sum-cat (get by-kind "actual") cat)
                settle (sum-cat (get by-kind "settlement") cat)
                diff (when (and (some? bud) (some? act)) (- bud act))]
            {:key cat :category label
             :estimate (if (some? est) (fmt-money est) "—")
             :budget (if (some? bud) (fmt-money bud) "—")
             :actual (if (some? act) (fmt-money act) "—")
             :settlement (if (some? settle) (fmt-money settle) "—")
             :variance (if (some? diff) (fmt-money diff) "—")
             :variance_num diff}))
        category-labels))


(defn- margin-cards
  [by-kind model]
  (let [hours-total (get-in model [:time_summary :approved_hours]
                            (get-in model [:timesheet_review :hours-approved]
                                    (get-in model [:earned_value :ac_days] 0)))
        items (for [[k lbl] [["estimate" "概算毛利"] ["budget" "预算毛利"] ["actual" "核算毛利"] ["settlement" "决算毛利"]]
                    :let [cv (get by-kind k)]
                    :when cv
                    :let [rev (parse-money (:revenue cv))
                          cost (parse-money (:total cv))
                          margin (- rev cost)
                          pct (if (pos? rev) (* 100 (/ margin rev)) 0)]]
                {:key k :label lbl :rev (fmt-money rev) :margin (fmt-money margin) :pct (.toFixed pct 1)})]
    (when (or (seq items) (pos? (or hours-total 0)))
      [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(180px, 1fr))" :gap 12 :marginBottom 16}}
       (for [it items]
         ^{:key (:key it)}
         [:div {:style {:padding "12px 16px" :borderRadius 8 :border "1px solid #e2e8f0" :background "#f8fafc"}}
          [:div {:style {:fontSize 12 :color "#64748b"}} (:label it)]
          [:div {:style {:fontSize 18 :fontWeight 700 :margin "4px 0" :color "#0f172a"}} (str (:margin it) " 元")]
          [:div {:style {:fontSize 12 :color "#64748b"}} (str "收入 " (:rev it) " · 毛利率 " (:pct it) "%")]])
       [:div {:style {:padding "12px 16px" :borderRadius 8 :border "1px solid #dbeafe" :background "#f0f7ff"}}
        [:div {:style {:fontSize 12 :color "#1d4ed8"}} "已审批研发/交付工时"]
        [:div {:style {:fontSize 18 :fontWeight 700 :margin "4px 0" :color "#1e40af"}} (str hours-total " h")]
        [:div {:style {:fontSize 12 :color "#64748b"}} "与四算人工/核算实时联动"]]])))


(defn- entry-node-id
  "尝试把成本条目按 node_id / task_id / source_ref 精确归属到子项目或单机节点; 无匹配则返回 nil."
  [entry task->node node-codes]
  (or (not-empty (:node_id entry))
      (when-let [tid (:task_id entry)] (get task->node tid))
      (let [sref (str (or (:source_ref entry) "") " " (or (:label entry) "") " " (or (:note entry) ""))]
        (some (fn [[code nid]]
                (when (and (seq code) (str/includes? sref code)) nid))
              node-codes))))


(defn- sum-for-node
  [cv node-id task->node node-codes]
  (when cv
    (let [matched (filter #(= node-id (entry-node-id % task->node node-codes)) (:entries cv))]
      (when (seq matched)
        (reduce + 0 (map #(parse-money (:amount %)) matched))))))


(defn- product-line-summary
  "按子项目/单机节点真实归集四算, 无节点级分摊的条目如实标注「归集在主项目」, 零伪造数据."
  [by-kind planning]
  (let [nodes (vec (or (:nodes planning) []))
        tasks (vec (or (:tasks planning) []))
        sub-nodes (filterv #(contains? #{"sub" "machine"} (:node_type %)) nodes)
        task->node (into {} (keep (fn [t] (when (and (:task_id t) (:node_id t)) [(:task_id t) (:node_id t)])) tasks))
        node-codes (mapv (juxt :node_code :node_id) sub-nodes)
        est (get by-kind "estimate")
        bud (get by-kind "budget")
        act (get by-kind "actual")
        stl (get by-kind "settlement")
        node-rows (mapv (fn [nd]
                          (let [nid (:node_id nd)
                                e-sum (sum-for-node est nid task->node node-codes)
                                b-sum (sum-for-node bud nid task->node node-codes)
                                a-sum (sum-for-node act nid task->node node-codes)
                                s-sum (sum-for-node stl nid task->node node-codes)
                                any-hit? (some some? [e-sum b-sum a-sum s-sum])
                                diff (when (and (some? b-sum) (some? a-sum)) (- b-sum a-sum))
                                type-lbl (case (:node_type nd) "sub" "子项目" "machine" "单机" "节点")]
                            {:key (str "nd-" nid)
                             :row_kind "node"
                             :line (str type-lbl " · " (:name nd) (when (seq (:node_code nd)) (str " (" (:node_code nd) ")")))
                             :estimate (cond (some? e-sum) (fmt-money e-sum) any-hit? "—" :else "归集在主项目")
                             :budget (cond (some? b-sum) (fmt-money b-sum) any-hit? "—" :else "归集在主项目")
                             :actual (cond (some? a-sum) (fmt-money a-sum) any-hit? "—" :else "归集在主项目")
                             :settlement (cond (some? s-sum) (fmt-money s-sum) any-hit? "—" :else "归集在主项目")
                             :variance (if (some? diff) (fmt-money diff) "—")
                             :variance_num diff
                             :unattributed? (not any-hit?)}))
                        sub-nodes)
        b-tot (when bud (parse-money (:total bud)))
        a-tot (when act (parse-money (:total act)))
        diff (when (and (some? b-tot) (some? a-tot)) (- b-tot a-tot))
        total-row {:key "main-line"
                   :row_kind "total"
                   :line "项目总计（全单元/产品线汇总）"
                   :estimate (if est (fmt-money (parse-money (:total est))) "—")
                   :budget (if (some? b-tot) (fmt-money b-tot) "—")
                   :actual (if (some? a-tot) (fmt-money a-tot) "—")
                   :settlement (if stl (fmt-money (parse-money (:total stl))) "—")
                   :variance (if (some? diff) (fmt-money diff) "—")
                   :variance_num diff
                   :unattributed? false}
        variance-row (when (some? diff)
                       {:key "main-diff"
                        :row_kind "diff"
                        :line "项目预核算差异（预算 − 核算）"
                        :estimate "—"
                        :budget (fmt-money b-tot)
                        :actual (fmt-money a-tot)
                        :settlement "—"
                        :variance (fmt-money diff)
                        :variance_num diff
                        :unattributed? false})]
    (cond-> (conj node-rows total-row)
      variance-row (conj variance-row))))


(defn- diff-pp-badge
  [delta]
  (if (nil? delta)
    [:span {:style {:color "#94a3b8"}} "—"]
    (let [s (.toFixed (double delta) 1)
          pos-or-zero? (>= delta 0)]
      [antd/tag {:color (if pos-or-zero? "green" "red")
                 :style {:marginRight 0 :fontFamily "monospace" :fontWeight 600 :fontSize 11.5}}
       (str (when pos-or-zero? "+") s " pp")])))


(defn- settlement-margin-section
  "决算与回款 / 开票 / 双毛利率对照表 (PPT P54): 严格基于 cost_margin 与 commitment_closure 真实字段."
  [model]
  (let [cm (:cost_margin model)
        by-kind (into {} (map (juxt :kind identity) (or (:by-kind cm) [])))
        est-pct (:margin-pct (get by-kind "estimate"))
        bud-pct (:margin-pct (get by-kind "budget"))
        act-pct (:margin-pct (get by-kind "actual"))
        stl-pct (:margin-pct (get by-kind "settlement"))
        eff-act-pct (if (some? stl-pct) stl-pct act-pct)
        net-pct (or (:net_margin_pct (get by-kind "settlement"))
                    (:net_margin_pct (get by-kind "actual")))
        est-vs-act (when (and (some? est-pct) (some? eff-act-pct)) (- eff-act-pct est-pct))
        bud-vs-act (when (and (some? bud-pct) (some? eff-act-pct)) (- eff-act-pct bud-pct))
        cc (:commitment_closure model)
        commit-str (if (:available cc)
                     (str (or (:base-amount cc) "0.00") " / 已付 " (or (:released-amount cc) "0.00"))
                     "—")
        rows [{:key "project-margin"
               :scope "项目总计（真实四算口径）"
               :estimate_pct (or (fmt-pct est-pct) "—")
               :budget_pct (or (fmt-pct bud-pct) "—")
               :actual_pct (or (fmt-pct act-pct) "—")
               :settlement_pct (or (fmt-pct stl-pct) "—")
               :net_pct (or (fmt-pct net-pct) "待税率表")
               :est_vs_act est-vs-act
               :bud_vs_act bud-vs-act
               :commitment commit-str
               :receipt_invoice "待ERP/开票对接"}]]
    [:div {:style {:marginTop 16}}
     [:div {:style {:display "flex" :alignItems "center" :justifyContent "space-between"
                    :marginBottom 8 :flexWrap "wrap" :gap 8}}
      [:div {:style {:display "flex" :alignItems "center" :gap 6 :paddingLeft 8
                     :borderLeft "3px solid #1677ff" :fontSize 13 :fontWeight 600 :color "#0f172a"}}
       "决算与回款 / 开票 / 双毛利率对照"]
      [:span {:style {:fontSize 11.5 :color "#64748b"}}
       (str "实际对比口径优先取已批准决算，次取已批准核算"
            (when-not (get-in model [:cost_margin :comparable]) " · 注意：币种不一致"))]]
     [antd/table {:rowKey "key" :size "small" :pagination false :scroll {:x 1060}
                  :dataSource (clj->js rows)
                  :columns (clj->js
                             [{:title "口径维度" :dataIndex "scope" :width 175}
                              {:title "概算毛利率" :dataIndex "estimate_pct" :width 92 :align "right"}
                              {:title "预算毛利率" :dataIndex "budget_pct" :width 92 :align "right"}
                              {:title "核算毛利率" :dataIndex "actual_pct" :width 92 :align "right"}
                              {:title "决算毛利率" :dataIndex "settlement_pct" :width 92 :align "right"}
                              {:title "税后净利率" :dataIndex "net_pct" :width 92 :align "right"}
                              {:title "概算vs实际毛利差" :dataIndex "est_vs_act" :width 128 :align "center"
                               :render (fn [v] (r/as-element [diff-pp-badge v]))}
                              {:title "预算vs实际毛利差" :dataIndex "bud_vs_act" :width 128 :align "center"
                               :render (fn [v] (r/as-element [diff-pp-badge v]))}
                              {:title "承诺 / 已转实付" :dataIndex "commitment" :width 140 :align "right"}
                              {:title "累计回款 / 累计开票" :dataIndex "receipt_invoice" :width 132 :align "center"
                               :render (fn [v] (r/as-element [:span {:style {:fontSize 11.5 :color "#94a3b8"}} v]))}])}]]))


(defn- change-loss-tab
  [model by-kind]
  (let [cl-rows (vec (or (:change_losses model) []))
        by-pl (vec (or (get-in model [:change_loss :by_product_line]) []))
        cat-entries (for [[k cv] by-kind
                          e (:entries cv)
                          :when (= "change_loss" (:category e))]
                      {:key (str k "-" (or (:entry_id e) (:id e)))
                       :code (str k " v" (:version_no cv))
                       :title (or (:note e) (:label e) "变更损失计提")
                       :amount (fmt-money (parse-money (:amount e)))
                       :status (:status cv)})
        merged (if (seq cl-rows)
                 (mapv (fn [r] {:key (:id r) :code (:code r) :title (:title r)
                                :amount (fmt-money (parse-money (:amount r))) :status (:status r)})
                       cl-rows)
                 (vec cat-entries))
        total (reduce + 0 (map #(parse-money (:amount %)) merged))]
    [:div {:style {:display "grid" :gap 12}}
     [antd/space {:wrap true}
      [antd/tag {:color "orange"} (str "变更成本条数 " (count merged))]
      [antd/tag {:color (if (pos? total) "red" "green")} (str "累计变更损失 " (fmt-money total) " 元")]]
     (when (seq by-pl)
       [antd/space {:wrap true :size 6}
        (for [pl by-pl]
          ^{:key (:key pl)}
          [antd/tag {:color "purple" :style {:marginRight 0 :fontSize 11.5}}
           (str (:key pl) " · " (:count pl) "笔 · " (:amount pl) "元")])])
     (if (empty? merged)
       [shared/empty-state "暂无变更损失或变更成本记录（可在成本明细中选用「变更损失」科目或登记变更成本）" nil]
       [antd/table {:rowKey "key" :size "small" :pagination false :dataSource (clj->js merged)
                    :columns (clj->js [{:title "来源/编号" :dataIndex "code" :width 140}
                                       {:title "变更成本说明" :dataIndex "title"}
                                       {:title "金额 (元)" :dataIndex "amount" :width 140 :align "right"}
                                       {:title "状态" :dataIndex "status" :width 100}])}])]))


(defn- render-money-cell
  [v row]
  (let [rk (aget row "row_kind")
        unattr? (true? (aget row "unattributed?"))]
    (r/as-element
      [:span {:style {:fontWeight (if (= "total" rk) 700 400)
                      :fontSize (if unattr? 11.5 12.5)
                      :color (cond unattr? "#94a3b8"
                                   (= "total" rk) "#0f172a"
                                   :else "#334155")}}
       v])))


(defn cost-matrix-section
  ([model] (cost-matrix-section model nil))
  ([model planning]
   (let [by-kind (latest-approved-by-kind (:cost_versions model))
         rows (matrix-rows by-kind)
         pl-rows (product-line-summary by-kind planning)]
     [shared/panel "四算全景与 10 项工业成本差异矩阵 (F08)" "横向对比产品线/汇总概预核决、双毛利率对照与变更成本" nil
      (if (empty? by-kind)
        [shared/empty-state "暂无已批准的成本版本，批准后自动生成分项对比矩阵" nil]
        [antd/tabs
         {:items
          [{:key "overview" :label "四算全景（按产品线/汇总）"
            :children (r/as-element
                        [:div
                         [margin-cards by-kind model]
                         [antd/table {:rowKey "key" :size "small" :pagination false :scroll {:x 820}
                                      :dataSource (clj->js pl-rows)
                                      :columns (clj->js [{:title "产品线 / 归集层级" :dataIndex "line" :width 250
                                                          :render (fn [v row]
                                                                    (let [rk (aget row "row_kind")]
                                                                      (r/as-element
                                                                        [:span {:style {:fontWeight (if (#{"total" "diff"} rk) 700 500)
                                                                                        :color (case rk "diff" "#1d4ed8" "total" "#0f172a" "#334155")}}
                                                                         v])))}
                                                         {:title "概算 (元)" :dataIndex "estimate" :width 115 :align "right" :render render-money-cell}
                                                         {:title "预算 (元)" :dataIndex "budget" :width 115 :align "right" :render render-money-cell}
                                                         {:title "核算 (元)" :dataIndex "actual" :width 115 :align "right" :render render-money-cell}
                                                         {:title "决算 (元)" :dataIndex "settlement" :width 115 :align "right" :render render-money-cell}
                                                         {:title "预核算差异" :dataIndex "variance" :width 125 :align "right"
                                                          :render (fn [v r]
                                                                    (let [n (aget r "variance_num")]
                                                                      (r/as-element [:span {:style {:fontWeight 600
                                                                                                    :color (cond (nil? n) "#94a3b8" (neg? n) "#cf1322" :else "#389e0d")}}
                                                                                     v])))}])}]
                         [settlement-margin-section model]])}
           {:key "detail" :label "10 项工业成本差异矩阵"
            :children (r/as-element
                        [antd/table {:rowKey "key" :size "small" :pagination false :scroll {:x 760}
                                     :dataSource (clj->js rows)
                                     :columns (clj->js [{:title "费用类别" :dataIndex "category" :width 140}
                                                        {:title "概算" :dataIndex "estimate" :width 115 :align "right"}
                                                        {:title "预算" :dataIndex "budget" :width 115 :align "right"}
                                                        {:title "核算" :dataIndex "actual" :width 115 :align "right"}
                                                        {:title "决算" :dataIndex "settlement" :width 115 :align "right"}
                                                        {:title "预核算差异 (预算-核算)" :dataIndex "variance" :width 160 :align "right"
                                                         :render (fn [v r]
                                                                   (let [n (aget r "variance_num")]
                                                                     (r/as-element [:span {:style {:fontWeight 600
                                                                                                   :color (cond (nil? n) "#64748b" (neg? n) "#cf1322" :else "#389e0d")}}
                                                                                    v])))}])}])}
           {:key "change" :label "变更成本专表"
            :children (r/as-element [change-loss-tab model by-kind])}]}])])))
