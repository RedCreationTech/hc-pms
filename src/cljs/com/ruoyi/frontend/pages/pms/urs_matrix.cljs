(ns com.ruoyi.frontend.pages.pms.urs-matrix
  "URS 全生命周期多阶段偏差矩阵视图 (PPT P16): 顶部偏差计数 + 需求→需求确认(G1)→DQ确认→试验/BOM 横向穿透."
  (:require
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(defn- latest-reqs
  [reqs]
  (->> (or reqs [])
       (filter #(not= "discarded" (:status %)))
       (reduce (fn [acc rec]
                 (let [code (:code rec)
                       prior (get acc code)]
                   (if (or (nil? prior) (> (or (:revision rec) 0) (or (:revision prior) 0)))
                     (assoc acc code rec)
                     acc)))
               {})
       vals
       (sort-by :code)
       vec))


(defn- cell-badge
  [state label]
  (let [[color bg] (case state
                     :ok ["green" "#f6ffed"]
                     :warn ["orange" "#fff7e6"]
                     :bad ["red" "#fff2f0"]
                     ["default" "#f8fafc"])]
    [antd/tag {:color color :style {:marginRight 0 :background bg :fontSize 11.5}} label]))


(defn- row-stages
  [req traces dqs gates]
  (let [rid (:id req)
        rcode (:code req)
        r-traces (filterv #(or (= rid (:requirement_id %)) (= rcode (:requirement_code %))) traces)
        has-design? (some #(= "satisfies" (:relation %)) r-traces)
        has-verify? (some #(= "verifies" (:relation %)) r-traces)
        has-dev? (some #(let [d (str/lower-case (str (or (:deviation_level %) (:deviation %) "")))]
                          (and (not (str/blank? d)) (not (#{"none" "无偏差" "0"} d))))
                       r-traces)
        g1 (first (filter #(= "requirement-confirm" (:gate_type %)) gates))
        g1-ok? (true? (:passed g1))
        dq-ok? (some #(= "approved" (:status %)) dqs)
        req-ok? (not= "rejected" (:status req))]
    {:s-req (if req-ok? [:ok "已响应"] [:bad "不响应"])
     :s-g1 (cond g1-ok? [:ok "满足(G1通过)"]
                 g1 [:warn "评审中"]
                 :else [:default "待建G1"])
     :s-dq (cond (and has-dev? dq-ok?) [:warn "有偏差·已签"]
                 dq-ok? [:ok "满足(DQ签认)"]
                 has-design? [:warn "待DQ签认"]
                 :else [:bad "未关联设计"])
     :s-bom (cond has-dev? [:warn "正/负偏差"]
                  has-verify? [:ok "已验证追踪"]
                  has-design? [:ok "已覆盖WBS"]
                  :else [:bad "待追踪"])
     :deviated? (boolean (or has-dev? (not req-ok?) (and (not has-design?) (not has-verify?))))}))


(defn urs-deviation-matrix
  "渲染 URS 全阶段偏差展开矩阵."
  [model]
  (let [[only-dev set-only-dev!] (hooks/use-state false)
        [query set-query!] (hooks/use-state "")
        reqs (latest-reqs (:requirements model))
        traces (or (:traces model) [])
        dqs (or (:dqs model) [])
        gates (or (:gate_progress model) [])
        enriched (mapv (fn [r] (merge r (row-stages r traces dqs gates))) reqs)
        dev-count (count (filter :deviated? enriched))
        ql (str/lower-case (str/trim (or query "")))
        shown (filterv (fn [r]
                         (and (or (not only-dev) (:deviated? r))
                              (or (empty? ql)
                                  (str/includes? (str/lower-case (str (:code r) " " (:title r) " " (:category r))) ql))))
                       enriched)]
    [:div {:style {:display "grid" :gap 12}}
     [:div {:style {:display "flex" :alignItems "center" :gap 10 :flexWrap "wrap"
                    :padding "10px 14px" :borderRadius 8 :background "#f8fafc" :border "1px solid #e2e8f0"}}
      [antd/tag {:color (if (pos? dev-count) "red" "green") :style {:fontSize 13 :padding "2px 10px" :fontWeight 600}}
       (str "偏差 / 待闭环数: " dev-count " / " (count enriched))]
      [antd/tag {:color "blue"} (str "已完全覆盖: " (- (count enriched) dev-count))]
      [antd/input {:size "small" :allowClear true :placeholder "搜索编号 / 类别 / 需求内容"
                   :value query :onChange #(set-query! (.. % -target -value))
                   :style {:width 220 :height 32}}]
      [antd/checkbox {:checked only-dev :onChange #(set-only-dev! (.. % -target -checked))}
       "仅看偏差 / 待追踪项"]]
     [:div {:style {:overflowX "auto" :border "1px solid #e2e8f0" :borderRadius 8 :background "#fff"}}
      [:table {:style {:width "100%" :borderCollapse "collapse" :fontSize 12.5 :minWidth 880}}
       [:thead {:style {:background "#f1f5f9" :borderBottom "1px solid #cbd5e1"}}
        [:tr
         [:th {:style {:padding "9px 10px" :textAlign "left" :width 110}} "编号"]
         [:th {:style {:padding "9px 10px" :textAlign "left" :width 100}} "类别"]
         [:th {:style {:padding "9px 10px" :textAlign "left"}} "需求描述"]
         [:th {:style {:padding "9px 10px" :textAlign "center" :width 72}} "版本"]
         [:th {:style {:padding "9px 10px" :textAlign "center" :width 78}} "属性"]
         [:th {:style {:padding "9px 10px" :textAlign "center" :width 108}} "需求阶段"]
         [:th {:style {:padding "9px 10px" :textAlign "center" :width 120}} "需求确认 (G1)"]
         [:th {:style {:padding "9px 10px" :textAlign "center" :width 120}} "DQ 确认"]
         [:th {:style {:padding "9px 10px" :textAlign "center" :width 120}} "试验 / BOM 追踪"]]]
       [:tbody
        (if (empty? shown)
          [:tr [:td {:colSpan 9 :style {:padding 24 :textAlign "center" :color "#94a3b8"}} "暂无匹配的 URS 需求条目"]]
          (for [row shown]
            ^{:key (or (:id row) (:code row))}
            [:tr {:style {:borderBottom "1px solid #f1f5f9"
                          :background (if (:deviated? row) "#fffaf5" "#fff")}}
             [:td {:style {:padding "8px 10px" :fontFamily "monospace" :fontWeight 600 :color "#334155"}} (:code row)]
             [:td {:style {:padding "8px 10px" :color "#475569"}} (or (:category row) "通用")]
             [:td {:style {:padding "8px 10px" :color "#0f172a"}} (or (:title row) (:text row) "—")]
             [:td {:style {:padding "8px 10px" :textAlign "center" :fontFamily "monospace"}} (str "v" (or (:revision row) 1))]
             [:td {:style {:padding "8px 10px" :textAlign "center"}}
              [antd/tag {:color (if (= "required" (:priority row)) "volcano" "default") :style {:marginRight 0 :fontSize 11}}
               (if (= "required" (:priority row)) "必需" "期望")]]
             [:td {:style {:padding "8px 10px" :textAlign "center"}} (apply cell-badge (:s-req row))]
             [:td {:style {:padding "8px 10px" :textAlign "center"}} (apply cell-badge (:s-g1 row))]
             [:td {:style {:padding "8px 10px" :textAlign "center"}} (apply cell-badge (:s-dq row))]
             [:td {:style {:padding "8px 10px" :textAlign "center"}} (apply cell-badge (:s-bom row))]]))]]]]))
