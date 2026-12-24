(ns com.ruoyi.frontend.pages.pms.urs-matrix
  "URS 全生命周期多阶段偏差矩阵视图 (PPT P16): 2行合并双列表头 + 五态语义偏差着色 + 修订状态列."
  (:require
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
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


(def ^:private badge-styles
  {:ok      {:color "#389e0d" :bg "#f6ffed" :border "#b7eb8f"}
   :pos-dev {:color "#08979c" :bg "#e6fffb" :border "#87e8de"}
   :neg-dev {:color "#d46b08" :bg "#fff7e6" :border "#ffd591"}
   :bad     {:color "#cf1322" :bg "#fff2f0" :border "#ffccc7"}
   :clarify {:color "#1677ff" :bg "#e6f4ff" :border "#91caff"}
   :default {:color "#64748b" :bg "#f8fafc" :border "#e2e8f0"}})


(defn- cell-badge
  [state label]
  (let [{:keys [color bg border]} (get badge-styles state (:default badge-styles))]
    [:span {:style {:display "inline-block" :padding "1px 7px" :borderRadius 4
                    :fontSize 11.5 :fontWeight 600 :lineHeight "18px" :whiteSpace "nowrap"
                    :color color :background bg :border (str "1px solid " border)}}
     label]))


(defn- detect-deviation
  "从追踪记录中识别五态偏差类型与说明文字."
  [r-traces]
  (reduce (fn [acc tr]
            (if acc
              acc
              (let [raw (str (or (:deviation_level tr) (:deviation tr) ""))
                    dl (str/lower-case (str/trim raw))
                    note (or (not-empty (:deviation_note tr)) (not-empty (:note tr)) (not-empty raw))]
                (cond
                  (or (str/blank? dl) (contains? #{"none" "无偏差" "无" "0"} dl)) nil
                  (or (str/includes? dl "正偏差") (str/includes? dl "positive")) {:kind :pos-dev :note note}
                  (or (str/includes? dl "澄清") (str/includes? dl "clarify")) {:kind :clarify :note note}
                  :else {:kind :neg-dev :note note}))))
          nil r-traces))


(defn- row-stages
  [req traces dqs gates]
  (let [rid (:id req)
        rcode (:code req)
        r-traces (filterv #(or (= rid (:requirement_id %)) (= rcode (:requirement_code %))) traces)
        design-traces (filterv #(= "satisfies" (:relation %)) r-traces)
        verify-traces (filterv #(= "verifies" (:relation %)) r-traces)
        has-design? (boolean (seq design-traces))
        has-verify? (boolean (seq verify-traces))
        dev (detect-deviation r-traces)
        dev-kind (:kind dev)
        dev-note (:note dev)
        g1 (first (filter #(= "requirement-confirm" (:gate_type %)) gates))
        g1-ok? (true? (:passed g1))
        approved-dqs (filterv #(= "approved" (:status %)) dqs)
        dq-ok? (boolean (seq approved-dqs))
        req-ok? (not= "rejected" (:status req))
        s-req (if req-ok?
                {:state :ok :label "响应" :note (or (not-empty (:acceptance_criteria req)) "满足需求")}
                {:state :bad :label "不响应" :note "需求已驳回"})
        s-g1 (cond
               g1-ok? {:state :ok :label "响应"
                       :note (str "G1已通过" (when-let [t (not-empty (:title g1))] (str " · " t)))}
               g1 {:state :clarify :label "澄清" :note "G1评审进行中"}
               :else {:state :default :label "待建G1" :note "尚未建立G1关口"})
        s-dq (cond
               (and dev-kind dq-ok?) {:state dev-kind
                                      :label (if (= dev-kind :pos-dev) "正偏差" (if (= dev-kind :clarify) "澄清" "负偏差"))
                                      :note (or dev-note "DQ带偏差签认")}
               dq-ok? {:state :ok :label "响应"
                       :note (str "DQ已签认" (when-let [t (not-empty (:title (first approved-dqs)))] (str " · " t)))}
               has-design? {:state :clarify :label "澄清" :note "已关联设计，待DQ签认"}
               :else {:state :bad :label "不响应" :note "未关联设计交付物"})
        s-bom (cond
                dev-kind {:state dev-kind
                          :label (if (= dev-kind :pos-dev) "正偏差" (if (= dev-kind :clarify) "澄清" "负偏差"))
                          :note (or dev-note "存在追踪偏差")}
                has-verify? {:state :ok :label "响应"
                             :note (str "已验证闭环 (" (count verify-traces) "项)")}
                has-design? {:state :clarify :label "澄清"
                             :note (str "已覆盖设计 (" (count design-traces) "项)，待验证")}
                :else {:state :bad :label "未追踪" :note "待关联试验/BOM"})
        rev-state (if (> (or (:revision req) 1) 1) [:revised "已修订"] [:new "新增"])
        stage-states (mapv :state [s-req s-g1 s-dq s-bom])
        deviated? (boolean (or (= :neg-dev dev-kind)
                               (some #{:neg-dev :bad} stage-states)))]
    {:s-req s-req :s-g1 s-g1 :s-dq s-dq :s-bom s-bom
     :rev-state rev-state :deviated? deviated?}))


(defn- stage-cells
  [stage-info sep-border]
  [:<>
   [:td {:style {:padding "7px 6px" :textAlign "center" :borderLeft sep-border :whiteSpace "nowrap"}}
    [cell-badge (:state stage-info) (:label stage-info)]]
   [:td {:style {:padding "7px 8px" :fontSize 11.5 :color "#475569" :maxWidth 170
                 :overflow "hidden" :textOverflow "ellipsis" :whiteSpace "nowrap"}
         :title (:note stage-info)}
    (or (not-empty (:note stage-info)) "—")]])


(defn urs-deviation-matrix
  "渲染 URS 全阶段偏差展开矩阵 (2行合并表头 + 五态着色)."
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
                                  (str/includes? (str/lower-case (str (:code r) " " (:title r) " " (:text r) " " (:category r))) ql))))
                       enriched)
        group-sep "2px solid #cbd5e1"
        th-base {:padding "7px 8px" :fontSize 12 :fontWeight 600 :color "#334155" :borderBottom "1px solid #cbd5e1"}]
    [:div {:style {:display "grid" :gap 12}}
     ;; 顶部统计 + 五态图例 + 筛选条
     [:div {:style {:display "flex" :alignItems "center" :gap 10 :flexWrap "wrap"
                    :padding "10px 14px" :borderRadius 8 :background "#f8fafc" :border "1px solid #e2e8f0"}}
      [antd/tag {:color (if (pos? dev-count) "red" "green")
                 :style {:fontSize 12.5 :padding "2px 10px" :fontWeight 600 :marginRight 0}}
       (str "偏差 / 待闭环数: " dev-count " / " (count enriched))]
      [antd/tag {:color "blue" :style {:marginRight 0}} (str "已完全覆盖: " (- (count enriched) dev-count))]
      [antd/input {:size "small" :allowClear true :placeholder "搜索编号 / 类别 / 需求内容"
                   :value query :onChange #(set-query! (.. % -target -value))
                   :style {:width 210 :height 30}}]
      [antd/checkbox {:checked only-dev :onChange #(set-only-dev! (.. % -target -checked))}
       "仅看偏差 / 待追踪项"]
      [:div {:style {:flex 1}}]
      [:div {:style {:display "flex" :alignItems "center" :gap 6 :flexWrap "wrap"}}
       [cell-badge :ok "响应"]
       [cell-badge :pos-dev "正偏差"]
       [cell-badge :neg-dev "负偏差"]
       [cell-badge :bad "不响应"]
       [cell-badge :clarify "澄清"]]]
     ;; 2 行合并双列表头矩阵表
     [:div {:style {:overflowX "auto" :border "1px solid #cbd5e1" :borderRadius 8 :background "#fff"}}
      [:table {:style {:width "100%" :borderCollapse "collapse" :fontSize 12 :minWidth 1280}}
       [:thead
        [:tr {:style {:background "#f1f5f9"}}
         [:th {:rowSpan 2 :style (merge th-base {:textAlign "left" :width 92})} "编号"]
         [:th {:rowSpan 2 :style (merge th-base {:textAlign "left" :width 80})} "类别"]
         [:th {:rowSpan 2 :style (merge th-base {:textAlign "left" :minWidth 190})} "需求描述"]
         [:th {:rowSpan 2 :style (merge th-base {:textAlign "center" :width 68})} "状态"]
         [:th {:rowSpan 2 :style (merge th-base {:textAlign "center" :width 56})} "版本"]
         [:th {:rowSpan 2 :style (merge th-base {:textAlign "center" :width 88 :whiteSpace "nowrap"})} "期望/必需"]
         [:th {:colSpan 2 :style (merge th-base {:textAlign "center" :borderLeft group-sep :background "#eff6ff" :color "#1e40af"})} "需求阶段"]
         [:th {:colSpan 2 :style (merge th-base {:textAlign "center" :borderLeft group-sep :background "#ecfeff" :color "#155e75"})} "需求确认 (G1)"]
         [:th {:colSpan 2 :style (merge th-base {:textAlign "center" :borderLeft group-sep :background "#f0fdf4" :color "#166534"})} "DQ 确认"]
         [:th {:colSpan 2 :style (merge th-base {:textAlign "center" :borderLeft group-sep :background "#fffbeb" :color "#92400e"})} "试验 / BOM 追踪"]]
        (into [:tr {:style {:background "#f8fafc"}}]
              (mapcat (fn [idx]
                        [^{:key (str "sub-r-" idx)}
                         [:th {:style (merge th-base {:textAlign "center" :width 82 :fontSize 11.5 :color "#64748b" :borderLeft group-sep})} "响应结果"]
                         ^{:key (str "sub-n-" idx)}
                         [:th {:style (merge th-base {:textAlign "left" :width 128 :fontSize 11.5 :color "#64748b"})} "响应结果说明"]])
                      (range 4)))]
       [:tbody
        (if (empty? shown)
          [:tr [:td {:colSpan 14 :style {:padding 24 :textAlign "center" :color "#94a3b8"}} "暂无匹配的 URS 需求条目"]]
          (for [row shown
                :let [[rev-k rev-label] (:rev-state row)]]
            ^{:key (or (:id row) (:code row))}
            [:tr {:style {:borderBottom "1px solid #f1f5f9"
                          :background (if (:deviated? row) "#fffaf5" "#fff")}}
             [:td {:style {:padding "7px 8px" :fontFamily "monospace" :fontWeight 600 :color "#334155" :whiteSpace "nowrap"}}
              (:code row)]
             [:td {:style {:padding "7px 8px" :color "#475569" :whiteSpace "nowrap"}}
              (or (:category row) "通用")]
             [:td {:style {:padding "7px 8px" :color "#0f172a" :maxWidth 260
                           :overflow "hidden" :textOverflow "ellipsis" :whiteSpace "nowrap"}
                   :title (or (:title row) (:text row) "")}
              (or (:title row) (:text row) "—")]
             [:td {:style {:padding "7px 6px" :textAlign "center" :whiteSpace "nowrap"}}
              [antd/tag {:color (if (= rev-k :revised) "orange" "green")
                         :style {:marginRight 0 :fontSize 11}}
               rev-label]]
             [:td {:style {:padding "7px 6px" :textAlign "center" :fontFamily "monospace" :whiteSpace "nowrap"}}
              (str "v" (or (:revision row) 1))]
             [:td {:style {:padding "7px 6px" :textAlign "center" :whiteSpace "nowrap"}}
              [antd/tag {:color (if (= "required" (:priority row)) "volcano" "default")
                         :style {:marginRight 0 :fontSize 11}}
               (if (= "required" (:priority row)) "必需" "期望")]]
             [stage-cells (:s-req row) group-sep]
             [stage-cells (:s-g1 row) group-sep]
             [stage-cells (:s-dq row) group-sep]
             [stage-cells (:s-bom row) group-sep]]))]]]]))