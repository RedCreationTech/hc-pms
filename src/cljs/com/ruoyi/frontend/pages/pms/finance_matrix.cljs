(ns com.ruoyi.frontend.pages.pms.finance-matrix
  "四算全景、10 项工业成本预核算差异矩阵与变更成本专表 (F08 + PPT P54-57)."
  (:require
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
  (let [hours-total (get-in model [:time_summary :approved_hours] (get-in model [:earned_value :ac_days] 0))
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
        [:div {:style {:fontSize 18 :fontWeight 700 :margin "4px 0" :color "#1e40af"}} (str hours-total " h / 人天")]
        [:div {:style {:fontSize 12 :color "#64748b"}} "与四算人工/核算实时联动"]]])))


(defn- change-loss-tab
  [model by-kind]
  (let [cl-rows (vec (or (:change_losses model) []))
        cat-entries (for [[k cv] by-kind
                          e (:entries cv)
                          :when (= "change_loss" (:category e))]
                      {:key (str k "-" (:entry_id e))
                       :code (str k " v" (:version_no cv))
                       :title (or (:note e) "变更损失计提")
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
     (if (empty? merged)
       [shared/empty-state "暂无变更损失或变更成本记录（可在成本明细中选用「变更损失」科目或登记变更成本）" nil]
       [antd/table {:rowKey "key" :size "small" :pagination false :dataSource (clj->js merged)
                    :columns (clj->js [{:title "来源/编号" :dataIndex "code" :width 140}
                                       {:title "变更成本说明" :dataIndex "title"}
                                       {:title "金额 (元)" :dataIndex "amount" :width 140 :align "right"}
                                       {:title "状态" :dataIndex "status" :width 100}])}])]))


(defn- product-line-summary
  [by-kind]
  (let [est (get by-kind "estimate")
        bud (get by-kind "budget")
        act (get by-kind "actual")
        stl (get by-kind "settlement")
        b-tot (when bud (parse-money (:total bud)))
        a-tot (when act (parse-money (:total act)))
        diff (when (and b-tot a-tot) (- b-tot a-tot))]
    [{:key "main-line" :line "项目总计（全单元/产品线汇总）"
      :estimate (if est (fmt-money (parse-money (:total est))) "—")
      :budget (if bud (fmt-money b-tot) "—")
      :actual (if act (fmt-money a-tot) "—")
      :settlement (if stl (fmt-money (parse-money (:total stl))) "—")
      :variance (if (some? diff) (fmt-money diff) "—")
      :variance_num diff}]))


(defn cost-matrix-section
  [model]
  (let [by-kind (latest-approved-by-kind (:cost_versions model))
        rows (matrix-rows by-kind)]
    [shared/panel "四算全景与 10 项工业成本差异矩阵 (F08)" "横向对比概/预/核/决、毛利/工时基线与变更成本" nil
     (if (empty? by-kind)
       [shared/empty-state "暂无已批准的成本版本，批准后自动生成分项对比矩阵" nil]
       [antd/tabs
        {:items
         [{:key "overview" :label "四算全景（按产品线/汇总）"
           :children (r/as-element
                       [:div
                        [margin-cards by-kind model]
                        [antd/table {:rowKey "key" :size "small" :pagination false :scroll {:x 780}
                                     :dataSource (clj->js (product-line-summary by-kind))
                                     :columns (clj->js [{:title "产品线 / 归集层级" :dataIndex "line" :width 220}
                                                        {:title "概算 (元)" :dataIndex "estimate" :width 120 :align "right"}
                                                        {:title "预算 (元)" :dataIndex "budget" :width 120 :align "right"}
                                                        {:title "核算 (元)" :dataIndex "actual" :width 120 :align "right"}
                                                        {:title "决算 (元)" :dataIndex "settlement" :width 120 :align "right"}
                                                        {:title "预核算差异" :dataIndex "variance" :width 130 :align "right"
                                                         :render (fn [v r]
                                                                   (let [n (aget r "variance_num")]
                                                                     (r/as-element [:span {:style {:fontWeight 600
                                                                                                   :color (cond (nil? n) "#64748b" (neg? n) "#cf1322" :else "#389e0d")}}
                                                                                    v])))}])}]])}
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
           :children (r/as-element [change-loss-tab model by-kind])}]}])]))
