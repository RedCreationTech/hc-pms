(ns com.ruoyi.frontend.pages.pms.targets
  "经营目标看板 (F09 + PPT P60): 4 大圆角核心指标卡 + 达成率可视化柱状图 + 趋势箭头 + 版本化目标表."
  (:require
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.ai.ai-chart :as ai-chart]
    [com.ruoyi.frontend.pages.pms.config :as config]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [com.ruoyi.frontend.pages.pms.todo :as todo]
    [com.ruoyi.frontend.pages.pms.widgets :as w]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def metric-labels {"revenue" "收入" "gross_margin" "毛利" "closed_projects" "结项数" "on_time_rate" "准时结项率%"})


(defn- target-dialog
  [path initial]
  {:title (if (:year initial) "修订季度目标" "下达季度目标") :path path :initial (or initial {:year 2026 :quarter 4 :metric "revenue" :currency "CNY"})
   :fields [{:key :year :label "年度" :type :number :min 2000 :max 2100 :required? true}
            {:key :quarter :label "季度" :type :select :required? true :options (mapv (fn [qn] {:value qn :label (str "Q" qn)}) [1 2 3 4])}
            {:key :metric :label "指标" :type :select :required? true :options (mapv (fn [[v l]] {:value v :label l}) metric-labels)}
            {:key :target_value :label "目标值" :required? true :hint "收入/毛利为金额 (两位小数); 结项数为整数; 准时率为 0-100"}
            {:key :currency :label "币种 (金额指标)" :type :select :options (mapv (fn [c] {:value c :label c}) ["CNY" "USD" "EUR" "GBP" "HKD"])}
            {:key :basis :label "目标来源/口径" :type :textarea}]
   :transform (fn [data]
                (let [v (:target_value data)]
                  (cond-> (dissoc data :currency)
                    (contains? #{"revenue" "gross_margin"} (:metric data)) (assoc :currency (or (:currency data) "CNY"))
                    (= "closed_projects" (:metric data)) (assoc :target_value (js/parseInt v))
                    (= "on_time_rate" (:metric data)) (assoc :target_value (js/parseFloat v)))))})


(defn- achievement-cell
  [pct]
  (let [p (or pct 0)
        arrow (cond (>= p 100) " ↑" (>= p 60) " →" :else " ↓")
        color (cond (>= p 100) "#389e0d" (>= p 60) "#d97706" :else "#cf1322")]
    (r/as-element [:div {:style {:display "flex" :alignItems "center" :gap 6}}
                   [antd/progress {:percent (min 100 p) :size "small" :style {:width 120 :marginBottom 0}
                                   :format (fn [_] (str p "%"))
                                   :strokeColor color}]
                   [:span {:style {:fontWeight 700 :color color :fontSize 13}} arrow]])))


(defn- kpi-tiles
  [att rows]
  (let [rev-row (first (filter #(= "revenue" (:metric %)) rows))
        gm-row (first (filter #(= "gross_margin" (:metric %)) rows))
        tiles [["在跟踪目标" (str (:total att 0) " 项") "版本化季度指标" "#1677ff"]
               ["季度综合达标率" (str (:met-pct att 0) "%") (str "达标 " (:met att 0) " / 接近 " (:near att 0) " / 落后 " (:behind att 0)) (if (>= (:met-pct att 0) 80) "#389e0d" "#d97706")]
               ["收入目标达成" (if rev-row (str (:achievement_pct rev-row 0) "%") "—") (if rev-row (str "目标 " (:target_value rev-row)) "未下达收入目标") "#0891b2"]
               ["毛利目标达成" (if gm-row (str (:achievement_pct gm-row 0) "%") "—") (if gm-row (str "目标 " (:target_value gm-row)) "未下达毛利目标") "#722ed1"]]]
    [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(210px, 1fr))" :gap 14 :marginBottom 16}}
     (for [[lbl val sub color] tiles]
       ^{:key lbl}
       [:div {:style {:padding "16px 20px" :borderRadius 12 :background "linear-gradient(135deg, #f8fafc 0%, #f0f7ff 100%)"
                      :border "1px solid #dbeafe"}}
        [:div {:style {:fontSize 12.5 :color "#475569" :fontWeight 500}} lbl]
        [:div {:style {:fontSize 30 :fontWeight 750 :color color :margin "4px 0" :fontVariantNumeric "tabular-nums"}} val]
        [:div {:style {:fontSize 11.5 :color "#64748b"}} sub]])]))


(defn- attainment-chart
  [att]
  (let [items (filterv #(pos? (:total %)) (or (:by-metric att) []))]
    (when (seq items)
      [ai-chart/render-chart-block
       (js/JSON.stringify
         (clj->js {:type "bar"
                   :title "各经营指标平均达成率 (%)"
                   :subtitle "绿色达标 >=100%，黄色接近 >=60%"
                   :unit "%"
                   :data (mapv (fn [bm] {:label (get metric-labels (:metric bm) (:metric bm))
                                         :value (or (:avg-pct bm) 0)})
                               items)}))])))


(defn- dept-matrix-panel
  [portfolio-data]
  (let [projects (vec (or (:projects portfolio-data) []))
        groups (->> (group-by #(or (not-empty (:dept_name %)) "项目管理部") projects)
                    (mapv (fn [[dept ps]]
                            (let [n (count ps)
                                  active (count (filter #(contains? #{"initiated" "planning" "execution" "paused" "closing"} (:status %)) ps))
                                  overdue (count (filter #(and (some? (:days_to_end %)) (neg? (:days_to_end %)) (not (contains? #{"closed" "cancelled"} (:status %)))) ps))
                                  avg-p (if (pos? n) (int (Math/round (/ (reduce + 0 (map #(or (:overall_percent %) 0) ps)) n))) 0)
                                  b-sum (reduce + 0.0 (keep #(when-let [s (get-in % [:finance :budget])] (js/parseFloat s)) ps))
                                  a-sum (reduce + 0.0 (keep #(when-let [s (get-in % [:finance :actual])] (js/parseFloat s)) ps))]
                              {:dept dept :total n :active active :overdue overdue :avg_pct avg-p
                               :budget (.toFixed b-sum 2) :actual (.toFixed a-sum 2)})))
                    (sort-by (comp - :total)))]
    (when (seq groups)
      [shared/panel "各部门 / 项目组执行与交付达成矩阵" "按归属部门聚合项目规模、进度、逾期与四算对比（PPT P60）" nil
       [antd/table {:rowKey "dept" :size "small" :pagination false :dataSource (clj->js groups)
                    :columns (clj->js
                               [{:title "部门 / 项目组" :dataIndex "dept" :width 180}
                                {:title "项目总数" :dataIndex "total" :width 100}
                                {:title "进行中" :dataIndex "active" :width 95}
                                {:title "逾期数" :dataIndex "overdue" :width 95
                                 :render #(r/as-element (if (pos? %) [antd/tag {:color "red"} (str %)] "0"))}
                                {:title "平均进度 / 趋势" :dataIndex "avg_pct" :width 210
                                 :render (fn [v] (achievement-cell v))}
                                {:title "预算合计(元)" :dataIndex "budget" :width 140}
                                {:title "核算合计(元)" :dataIndex "actual" :width 140}])}]])))


(defn targets-page
  []
  (let [resource (shared/use-resource "/targets/board" {} [])
        pf-res (shared/use-resource "/portfolio" {} [])
        [dialog set-dialog!] (hooks/use-state nil)
        editable? (shared/use-permission "pms:target:edit")]
    [:div {:style {:padding 24}}
     [shared/page-heading "PROJECT MANAGEMENT" "经营目标看板"
      "季度经营目标 (收入/毛利/结项数/准时率) 版本化下达, 实际值按季度内关闭项目已批准决算复算"
      [antd/space
       [antd/button {:on-click #(do ((:refresh! resource)) ((:refresh! pf-res)))} "刷新"]
       (when editable? [antd/button {:type "primary" :on-click #(set-dialog! (target-dialog "/config/quarterly-target" nil))} "下达季度目标"])]]
     [w/resource-view resource
      (fn [data]
        [:div {:style {:display "grid" :gap 16}}
         [kpi-tiles (:attainment data) (:rows data)]
         [attainment-chart (:attainment data)]
         [dept-matrix-panel (:data pf-res)]
         [shared/panel "季度目标与达成明细" (if (:finance_visible data) "实际值口径: 季度内关闭项目的已批准决算 (收入/毛利) 与关闭项目数" "当前账号无财务权限, 仅显示结项数口径") nil
          [w/record-table (:rows data)
           [{:title "季度" :key "quarter" :width 100 :render (fn [_ row] (str (aget row "year") " Q" (aget row "quarter")))}
            {:title "指标" :dataIndex "metric" :width 110 :render #(get metric-labels % %)}
            (w/text-column :revision "版本")
            {:title "目标" :dataIndex "target_value" :width 140 :render (fn [v row] (str v (when-let [c (aget row "currency")] (str " " c))))}
            {:title "实际" :dataIndex "actual" :width 140 :render (fn [v] (str v))}
            {:title "达成率 / 趋势" :dataIndex "achievement_pct" :width 200 :render (fn [v] (achievement-cell v))}
            {:title "关闭项目" :dataIndex "closed_projects" :width 220
             :render (fn [v]
                       (r/as-element (into [antd/space {:wrap true}]
                                           (map (fn [p] [antd/button {:type "link" :size "small" :style {:padding 0} :on-click #(todo/open-project! (:project_id p))} (:project_no p)])
                                                (js->clj v :keywordize-keys true)))))}
            (w/text-column :basis "口径")
            {:title "状态" :dataIndex "status" :width 100 :render #(r/as-element [config/status-badge %])}]
           (fn [row]
             (when editable?
               [antd/space
                (when (= "draft" (:status row))
                  [w/edit-button "发布" #(set-dialog! {:title "发布目标版本" :path (str "/config/quarterly-target/" (:id row) "/publish") :fields [{:key :reason :label "说明" :type :textarea}]})])
                (when (= "published" (:status row))
                  [w/edit-button "修订" (fn [] (set-dialog! (target-dialog (str "/config/quarterly-target/" (:id row) "/revisions") (select-keys row [:year :quarter :metric :target_value :currency :basis]))))])
                (when (contains? #{"draft" "published"} (:status row))
                  [w/edit-button "退役" #(set-dialog! {:title "退役目标版本" :path (str "/config/quarterly-target/" (:id row) "/retire") :fields [{:key :reason :label "原因" :type :textarea :required? true}]})])]))]]])]
     (when dialog [config/config-dialog (merge dialog {:on-close #(set-dialog! nil) :on-saved (fn [_] (set-dialog! nil) ((:refresh! resource)))})])]))
