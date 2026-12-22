(ns com.ruoyi.frontend.pages.pms.finance-matrix
  "成本分项预核算差异矩阵 (F08 蓝图 Slide 54-56)."
  (:require
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.pms.shared :as shared]))


(def category-labels
  [["material" "材料"] ["labor" "人工"] ["manufacturing" "制造"]
   ["travel" "差旅"] ["other" "其他"] ["change_loss" "变更损失"]])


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
  [by-kind]
  (let [items (for [[k lbl] [["estimate" "概算毛利"] ["budget" "预算毛利"] ["actual" "核算毛利"] ["settlement" "决算毛利"]]
                    :let [cv (get by-kind k)]
                    :when cv
                    :let [rev (parse-money (:revenue cv))
                          cost (parse-money (:total cv))
                          margin (- rev cost)
                          pct (if (pos? rev) (* 100 (/ margin rev)) 0)]]
                {:key k :label lbl :rev (fmt-money rev) :margin (fmt-money margin) :pct (.toFixed pct 1)})]
    (when (seq items)
      [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(180px, 1fr))" :gap 12 :marginBottom 16}}
       (for [it items]
         ^{:key (:key it)}
         [:div {:style {:padding "12px 16px" :borderRadius 8 :border "1px solid var(--ant-color-border-secondary)"}}
          [:div {:style {:fontSize 12 :color "#718096"}} (:label it)]
          [:div {:style {:fontSize 18 :fontWeight 650 :margin "4px 0"}} (str (:margin it) " 元")]
          [:div {:style {:fontSize 12 :color "#64748b"}} (str "收入 " (:rev it) " · 毛利率 " (:pct it) "%")]])])))


(defn cost-matrix-section
  "分项预核算差异矩阵面板."
  [model]
  (let [by-kind (latest-approved-by-kind (:cost_versions model))
        rows (matrix-rows by-kind)]
    [shared/panel "成本分项预核算差异矩阵 (F08)" "按最新已批准版本横向对比概/预/核/决及预核算差异（预算 - 核算）" nil
     (if (empty? by-kind)
       [shared/empty-state "暂无已批准的成本版本，批准后自动生成分项对比矩阵" nil]
       [:div
        [margin-cards by-kind]
        [antd/table {:rowKey "key" :size "small" :pagination false :scroll {:x 760}
                     :dataSource (clj->js rows)
                     :columns (clj->js [{:title "费用类别" :dataIndex "category" :width 120}
                                        {:title "概算" :dataIndex "estimate" :width 120 :align "right"}
                                        {:title "预算" :dataIndex "budget" :width 120 :align "right"}
                                        {:title "核算" :dataIndex "actual" :width 120 :align "right"}
                                        {:title "决算" :dataIndex "settlement" :width 120 :align "right"}
                                        {:title "预核算差异 (预算-核算)" :dataIndex "variance" :width 160 :align "right"}])}]])]))
