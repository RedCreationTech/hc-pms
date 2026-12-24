(ns com.ruoyi.frontend.pages.ai.ai-chart
  "AI 智能助手纯矢量 SVG 图表引擎 (零外部 npm 依赖, 适配 Ant Design 6 Token).
   支持 kpi / bar / grouped-bar / hbar / donut / gauge 六类管理层可视化图表,
   内置图表/数据视图切换、悬浮高亮提示与 SVG 导出下载."
  (:require
    ["@ant-design/icons" :refer [BarChartOutlined DownloadOutlined TableOutlined]]
    ["antd" :refer [Button Segmented Space Tag Tooltip]]
    [clojure.string :as str]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def ^:private palette
  ["#2563eb" "#10b981" "#f59e0b" "#6366f1" "#ef4444" "#0ea5e9" "#8b5cf6" "#14b8a6"])


(defn- color-at [i c] (or c (nth palette (mod i (count palette)))))


(defn- safe-num
  [v]
  (let [n (js/parseFloat (str (or v 0)))]
    (if (js/Number.isFinite n) n 0)))


(defn- fmt-num
  [v]
  (let [n (safe-num v)]
    (cond
      (>= (js/Math.abs n) 10000) (str (.toFixed (/ n 10000.0) 1) "万")
      (== n (js/Math.floor n)) (str (js/Math.round n))
      :else (.toFixed n 1))))


(defn- parse-chart-spec
  [raw]
  (try
    (let [obj (js->clj (js/JSON.parse (str raw)) :keywordize-keys true)]
      (when (and (map? obj) (seq (:type obj))) obj))
    (catch :default _ nil)))


(defn- download-svg!
  [container-ref title]
  (when-let [root (.-current container-ref)]
    (when-let [svg (.querySelector root "svg.ai-chart-svg")]
      (let [xml (str "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" (.-outerHTML svg))
            blob (js/Blob. #js [xml] #js {:type "image/svg+xml;charset=utf-8"})
            url (.createObjectURL js/URL blob)
            a (.createElement js/document "a")]
        (set! (.-href a) url)
        (set! (.-download a) (str (or (not-empty (str/replace (str title) #"[^\w\u4e00-\u9fa5-]+" "_")) "ai-chart") ".svg"))
        (.click a)
        (.revokeObjectURL js/URL url)))))


(defn- kpi-view
  [{:keys [items]}]
  [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(108px, 1fr))" :gap 8}}
   (for [[i {:keys [label value unit color sub]}] (map-indexed vector items)
         :let [c (color-at i color)]]
     ^{:key (str label "-" i)}
     [:div {:style {:padding "10px 12px" :borderRadius 8 :borderTop (str "3px solid " c)
                    :border "1px solid var(--ant-color-border-secondary, #e8e8e8)"
                    :background "var(--ant-color-fill-quaternary, #f8fafc)"}}
      [:div {:style {:fontSize 11.5 :color "var(--ant-color-text-secondary, #64748b)" :marginBottom 4}} label]
      [:div {:style {:display "flex" :alignItems "baseline" :gap 3}}
       [:span {:style {:fontSize 21 :fontWeight 700 :color "var(--ant-color-text, #0f172a)" :lineHeight 1.15}}
        (str (or value "—"))]
       (when (seq unit)
         [:span {:style {:fontSize 11.5 :color "var(--ant-color-text-secondary, #64748b)"}} unit])]
      (when (seq sub)
        [:div {:style {:fontSize 10.5 :color c :marginTop 4 :fontWeight 500}} sub])])])


(defn- bar-svg-view
  [{:keys [data unit]}]
  (let [[hover set-hover!] (hooks/use-state nil)
        w 620 h 230 pad-l 48 pad-r 20 pad-t 26 pad-b 42
        pw (- w pad-l pad-r) ph (- h pad-t pad-b)
        max-v (max 1.0 (reduce max 0.0 (map #(safe-num (:value %)) data)))
        n (max 1 (count data))
        slot (/ pw n) bw (min 46 (* slot 0.56))]
    [:div {:style {:position "relative"}}
     [:svg {:class "ai-chart-svg" :viewBox (str "0 0 " w " " h) :style {:width "100%" :height "auto" :display "block"}}
      (for [t (range 5) :let [frac (/ t 4.0) y (+ pad-t (* ph (- 1.0 frac))) yv (* max-v frac)]]
        ^{:key t}
        [:g
         [:line {:x1 pad-l :y1 y :x2 (- w pad-r) :y2 y :stroke "#e2e8f0" :strokeDasharray (when (pos? t) "3 3")}]
         [:text {:x (- pad-l 8) :y (+ y 4) :textAnchor "end" :fontSize 10.5 :fill "#64748b"} (fmt-num yv)]])
      (for [[i d] (map-indexed vector data)
            :let [v (safe-num (:value d))
                  bh (max 2 (* ph (/ v max-v)))
                  cx (+ pad-l (* slot (+ i 0.5)))
                  x (- cx (/ bw 2.0)) y (- (+ pad-t ph) bh)
                  col (color-at i (:color d))
                  on? (= hover i)]]
        ^{:key i}
        [:g {:onMouseEnter #(set-hover! i) :onMouseLeave #(set-hover! nil) :style {:cursor "pointer"}}
         [:rect {:x x :y y :width bw :height bh :rx 5 :fill col :opacity (if (or (nil? hover) on?) 1 0.5)}]
         [:text {:x cx :y (- y 6) :textAnchor "middle" :fontSize 11 :fontWeight 600 :fill "#334155"}
          (str (fmt-num v) (when (and (= unit "%") (not= "" unit)) "%"))]
         [:text {:x cx :y (+ pad-t ph 18) :textAnchor "middle" :fontSize 11 :fill "#475569"}
          (let [lbl (str (:label d))] (if (> (count lbl) 9) (str (subs lbl 0 8) "…") lbl))]])]
     (when (some? hover)
       (let [d (nth data hover)]
         [:div {:style {:fontSize 11.5 :color "#475569" :textAlign "right" :marginTop 2}}
          (str (:label d) "：" (safe-num (:value d)) (or unit ""))]))]))


(defn- series-legend
  [series]
  [:div {:style {:display "flex" :flexWrap "wrap" :gap 12 :marginBottom 6 :fontSize 11.5}}
   (for [[si s] (map-indexed vector series)]
     ^{:key si}
     [:span {:style {:display "inline-flex" :alignItems "center" :gap 5 :color "#475569"}}
      [:span {:style {:width 10 :height 10 :borderRadius 2 :background (color-at si (:color s))}}]
      (:name s)])])


(defn- grouped-bar-view
  [{:keys [categories series unit]}]
  (let [[hover set-hover!] (hooks/use-state nil)
        w 640 h 250 pad-l 54 pad-r 18 pad-t 24 pad-b 46
        pw (- w pad-l pad-r) ph (- h pad-t pad-b)
        max-v (max 1.0 (reduce max 0.0 (for [s series v (:data s)] (safe-num v))))
        cn (max 1 (count categories)) sn (max 1 (count series))
        c-slot (/ pw cn) grp-w (min (* c-slot 0.78) (* sn 28)) bw (max 6 (/ (- grp-w (* (dec sn) 3)) sn))]
    [:div
     [series-legend series]
     [:svg {:class "ai-chart-svg" :viewBox (str "0 0 " w " " h) :style {:width "100%" :height "auto" :display "block"}}
      (for [t (range 5) :let [frac (/ t 4.0) y (+ pad-t (* ph (- 1.0 frac))) yv (* max-v frac)]]
        ^{:key t}
        [:g
         [:line {:x1 pad-l :y1 y :x2 (- w pad-r) :y2 y :stroke "#e2e8f0" :strokeDasharray (when (pos? t) "3 3")}]
         [:text {:x (- pad-l 8) :y (+ y 4) :textAnchor "end" :fontSize 10 :fill "#64748b"} (fmt-num yv)]])
      (for [[ci cat] (map-indexed vector categories)
            :let [cx (+ pad-l (* c-slot (+ ci 0.5))) gx (- cx (/ grp-w 2.0))]]
        ^{:key ci}
        [:g {:onMouseEnter #(set-hover! ci) :onMouseLeave #(set-hover! nil) :style {:cursor "pointer"}}
         [:rect {:x (- cx (/ c-slot 2.0)) :y pad-t :width c-slot :height ph :fill (if (= hover ci) "rgba(37,99,235,0.06)" "transparent")}]
         (for [[si s] (map-indexed vector series)
               :let [v (safe-num (nth (:data s) ci 0))
                     bh (max (if (pos? v) 2 0) (* ph (/ v max-v)))
                     bx (+ gx (* si (+ bw 3))) by (- (+ pad-t ph) bh)]]
           ^{:key si}
           [:rect {:x bx :y by :width bw :height bh :rx 3 :fill (color-at si (:color s))}])
         [:text {:x cx :y (+ pad-t ph 18) :textAnchor "middle" :fontSize 10.5 :fill "#475569"}
          (let [lbl (str cat)] (if (> (count lbl) 11) (str (subs lbl 0 10) "…") lbl))]])]
     (when (some? hover)
       [:div {:style {:fontSize 11.5 :color "#334155" :marginTop 4 :display "flex" :flexWrap "wrap" :gap 10}}
        [:strong (nth categories hover)]
        (for [[si s] (map-indexed vector series)]
          ^{:key si}
          [:span {:style {:color (color-at si (:color s))}}
           (str (:name s) ": " (fmt-num (nth (:data s) hover 0)) (or unit ""))])])]))


(defn- stacked-bar-view
  [{:keys [categories series unit]}]
  (let [[hover set-hover!] (hooks/use-state nil)
        w 640 h 250 pad-l 48 pad-r 18 pad-t 22 pad-b 46
        pw (- w pad-l pad-r) ph (- h pad-t pad-b)
        cn (max 1 (count categories))
        col-totals (mapv (fn [ci]
                           (reduce + 0.0 (map #(max 0.0 (safe-num (nth (:data %) ci 0))) series)))
                         (range cn))
        max-v (max 1.0 (reduce max 0.0 col-totals))
        slot (/ pw cn)
        bw (min 46 (* slot 0.56))]
    [:div
     [series-legend series]
     [:svg {:class "ai-chart-svg" :viewBox (str "0 0 " w " " h) :style {:width "100%" :height "auto" :display "block"}}
      (for [t (range 5) :let [frac (/ t 4.0) y (+ pad-t (* ph (- 1.0 frac))) yv (* max-v frac)]]
        ^{:key t}
        [:g
         [:line {:x1 pad-l :y1 y :x2 (- w pad-r) :y2 y :stroke "#e2e8f0" :strokeDasharray (when (pos? t) "3 3")}]
         [:text {:x (- pad-l 8) :y (+ y 4) :textAnchor "end" :fontSize 10 :fill "#64748b"} (fmt-num yv)]])
      (for [[ci cat] (map-indexed vector categories)
            :let [cx (+ pad-l (* slot (+ ci 0.5)))
                  x (- cx (/ bw 2.0))
                  tot (nth col-totals ci 0.0)]]
        ^{:key ci}
        [:g {:onMouseEnter #(set-hover! ci) :onMouseLeave #(set-hover! nil) :style {:cursor "pointer"}}
         [:rect {:x (- cx (/ slot 2.0)) :y pad-t :width slot :height ph :fill (if (= hover ci) "rgba(37,99,235,0.06)" "transparent")}]
         (loop [si 0 acc 0.0 nodes []]
           (if (>= si (count series))
             (into [:g] nodes)
             (let [s (nth series si)
                   v (max 0.0 (safe-num (nth (:data s) ci 0)))
                   bh (* ph (/ v max-v))
                   by (- (+ pad-t ph) acc bh)]
               (recur (inc si) (+ acc bh)
                      (if (pos? v)
                        (conj nodes ^{:key si} [:rect {:x x :y by :width bw :height (max 1.5 bh) :fill (color-at si (:color s))}])
                        nodes)))))
         (when (pos? tot)
           [:text {:x cx :y (- (+ pad-t ph) (* ph (/ tot max-v)) 5) :textAnchor "middle" :fontSize 10.5 :fontWeight 600 :fill "#334155"}
            (fmt-num tot)])
         [:text {:x cx :y (+ pad-t ph 18) :textAnchor "middle" :fontSize 10.5 :fill "#475569"}
          (let [lbl (str cat)] (if (> (count lbl) 9) (str (subs lbl 0 8) "…") lbl))]])]
     (when (some? hover)
       [:div {:style {:fontSize 11.5 :color "#334155" :marginTop 4 :display "flex" :flexWrap "wrap" :gap 10}}
        [:strong (nth categories hover)]
        (for [[si s] (map-indexed vector series)]
          ^{:key si}
          [:span {:style {:color (color-at si (:color s))}}
           (str (:name s) ": " (fmt-num (nth (:data s) hover 0)) (or unit ""))])])]))


(defn- hbar-view
  [{:keys [data unit]}]
  (let [max-v (max (if (= unit "%") 100.0 1.0) (reduce max 0.0 (map #(safe-num (:value %)) data)))
        row-h 32 w 620 lbl-w 185 val-w 56 bar-max (- w lbl-w val-w 20)
        h (+ 16 (* (max 1 (count data)) row-h))]
    [:svg {:class "ai-chart-svg" :viewBox (str "0 0 " w " " h) :style {:width "100%" :height "auto" :display "block"}}
     (for [[i d] (map-indexed vector data)
           :let [v (safe-num (:value d))
                 col (color-at i (:color d))
                 bw (max (cond (pos? v) 4 (= col "#ef4444") 6 :else 0) (* bar-max (min 1.0 (/ v max-v))))
                 y (+ 10 (* i row-h))
                 lbl (str (:label d))]]
       ^{:key i}
       [:g
        [:text {:x (- lbl-w 10) :y (+ y 14) :textAnchor "end" :fontSize 11.5 :fill "#334155"}
         (if (> (count lbl) 14) (str (subs lbl 0 13) "…") lbl)]
        [:rect {:x lbl-w :y (+ y 2) :width bar-max :height 14 :rx 7 :fill "#f1f5f9"}]
        [:rect {:x lbl-w :y (+ y 2) :width bw :height 14 :rx 7 :fill col}]
        [:text {:x (+ lbl-w bar-max 8) :y (+ y 13.5) :fontSize 11.5 :fontWeight 600 :fill "#0f172a"}
         (str (fmt-num v) (or unit ""))]])]))


(defn- donut-view
  [{:keys [data unit]}]
  (let [[hover set-hover!] (hooks/use-state nil)
        total (max 0.0001 (reduce + 0.0 (map #(safe-num (:value %)) data)))
        r 64 circ (* 2.0 js/Math.PI r)
        segments (first (reduce (fn [[acc off] [i d]]
                                  (let [v (safe-num (:value d))
                                        len (* circ (/ v total))]
                                    [(conj acc (assoc d :idx i :len len :off off :pct (js/Math.round (* 100 (/ v total)))
                                                      :col (color-at i (:color d))))
                                     (+ off len)]))
                                [[] 0.0] (map-indexed vector data)))]
    [:div {:style {:display "flex" :alignItems "center" :gap 24 :flexWrap "wrap"}}
     [:svg {:class "ai-chart-svg" :viewBox "0 0 180 180" :style {:width 168 :height 168 :flexShrink 0}}
      [:circle {:cx 90 :cy 90 :r r :fill "none" :stroke "#f1f5f9" :strokeWidth 22}]
      (for [{:keys [idx len off col]} segments]
        ^{:key idx}
        [:circle {:cx 90 :cy 90 :r r :fill "none" :stroke col
                  :strokeWidth (if (= hover idx) 26 22)
                  :strokeDasharray (str len " " circ)
                  :strokeDashoffset (- off)
                  :transform "rotate(-90 90 90)"
                  :style {:cursor "pointer" :transition "stroke-width .15s ease"}
                  :onMouseEnter #(set-hover! idx) :onMouseLeave #(set-hover! nil)}])
      [:text {:x 90 :y 88 :textAnchor "middle" :fontSize 22 :fontWeight 700 :fill "#0f172a"}
       (if (some? hover) (fmt-num (:value (nth segments hover))) (fmt-num total))]
      [:text {:x 90 :y 108 :textAnchor "middle" :fontSize 11 :fill "#64748b"}
       (if (some? hover) (:label (nth segments hover)) (str "合计(" (or unit "项") ")"))]]
     [:div {:style {:display "grid" :gap 7 :flex 1 :minWidth 160}}
      (for [{:keys [idx label value pct col]} segments]
        ^{:key idx}
        [:div {:onMouseEnter #(set-hover! idx) :onMouseLeave #(set-hover! nil)
               :style {:display "flex" :alignItems "center" :justifyContent "space-between" :gap 12
                       :fontSize 12.5 :cursor "pointer" :padding "3px 6px" :borderRadius 6
                       :background (when (= hover idx) "var(--ant-color-fill-tertiary, #f1f5f9)")}}
         [:span {:style {:display "inline-flex" :alignItems "center" :gap 7 :color "#334155"}}
          [:span {:style {:width 9 :height 9 :borderRadius "50%" :background col}}]
          label]
         [:span {:style {:fontWeight 600 :color "#0f172a"}} (str (fmt-num value) (or unit "") " · " pct "%")]])]]))


(defn- gauge-view
  [{:keys [items]}]
  [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(210px, 1fr))" :gap 10}}
   (for [[i {:keys [label value actual target unit]}] (map-indexed vector items)
         :let [pct (safe-num value)
               clamped (min 100 (max 0 pct))
               col (cond (>= pct 100) "#10b981" (>= pct 60) "#2563eb" :else "#f59e0b")
               st-lbl (cond (>= pct 100) "已达标" (>= pct 60) "推进中" :else "需关注")]]
     ^{:key i}
     [:div {:style {:padding "11px 13px" :borderRadius 8 :border "1px solid var(--ant-color-border-secondary, #e8e8e8)"
                    :background "var(--ant-color-fill-quaternary, #f8fafc)"}}
      [:div {:style {:display "flex" :justifyContent "space-between" :alignItems "center" :marginBottom 6}}
       [:strong {:style {:fontSize 12.5 :color "#1e293b"}} label]
       [:> Tag {:color (cond (>= pct 100) "success" (>= pct 60) "processing" :else "warning") :style {:margin 0}} st-lbl]]
      [:div {:style {:fontSize 22 :fontWeight 700 :color col :lineHeight 1.15 :marginBottom 6}} (str (fmt-num pct) "%")]
      [:div {:style {:height 7 :borderRadius 99 :background "#e2e8f0" :overflow "hidden" :marginBottom 6}}
       [:div {:style {:width (str clamped "%") :height "100%" :borderRadius 99 :background col}}]]
      [:div {:style {:fontSize 11.5 :color "#64748b"}}
       (str "实际 " (or actual "—") " / 目标 " (or target "—") " " (or unit ""))]])])


(defn- data-table-view
  [{:keys [type items data categories series unit]}]
  (let [[headers rows]
        (case type
          "kpi" [["指标" "数值" "说明"] (mapv #(vector (:label %) (str (:value %) (or (:unit %) "")) (or (:sub %) "—")) items)]
          "gauge" [["指标" "实际值" "目标值" "达成率"] (mapv #(vector (:label %) (str (:actual %) (or (:unit %) "")) (str (:target %) (or (:unit %) "")) (str (fmt-num (:value %)) "%")) items)]
          ("grouped-bar" "stacked-bar") [(into ["分类"] (map :name series))
                         (mapv (fn [ci cat] (into [cat] (map #(str (fmt-num (nth (:data %) ci 0)) (or unit "")) series)))
                               (range (count categories)) categories)]
          [["维度" "数值"] (mapv #(vector (:label %) (str (fmt-num (:value %)) (or unit ""))) data)])]
    [:div {:style {:overflowX "auto"}}
     [:table {:style {:width "100%" :borderCollapse "collapse" :fontSize 12}}
      [:thead [:tr {:style {:background "#f1f5f9"}}
               (for [[i h] (map-indexed vector headers)]
                 ^{:key i} [:th {:style {:padding "6px 10px" :textAlign (if (zero? i) "left" "right") :borderBottom "1px solid #cbd5e1"}} h])]]
      [:tbody
       (for [[ri row] (map-indexed vector rows)]
         ^{:key ri} [:tr (for [[ci cell] (map-indexed vector row)]
                           ^{:key ci} [:td {:style {:padding "5px 10px" :textAlign (if (zero? ci) "left" "right") :borderBottom "1px solid #e2e8f0"}} cell])])]]]))


(defn render-chart-block
  "渲染 ```chart 围栏 JSON 为带工具栏的矢量 SVG 图表卡片; 解析失败优雅回退代码块."
  [raw-json]
  (let [spec (parse-chart-spec raw-json)
        [mode set-mode!] (hooks/use-state "chart")
        box-ref (hooks/use-ref nil)]
    (if-not spec
      [:pre {:style {:margin "8px 0" :padding 10 :borderRadius 8 :background "#f8fafc" :fontSize 12}}
       [:code raw-json]]
      (let [t (:type spec)
            svg-able? (contains? #{"bar" "grouped-bar" "stacked-bar" "hbar" "donut"} t)]
        [:div {:ref box-ref :class "ai-chart-card" :data-chart-type t
               :style {:margin "10px 0" :padding "12px 14px" :borderRadius 10
                       :border "1px solid var(--ant-color-border-secondary, #e2e8f0)"
                       :background "var(--ant-color-bg-container, #ffffff)"
                       :boxShadow "0 1px 3px rgba(15,23,42,0.05)"}}
         [:div {:style {:display "flex" :alignItems "flex-start" :justifyContent "space-between" :gap 8 :marginBottom 10 :flexWrap "wrap"}}
          [:div
           [:div {:style {:fontWeight 650 :fontSize 13.5 :color "var(--ant-color-text, #0f172a)"}} (or (:title spec) "数据图表")]
           (when (seq (:subtitle spec))
             [:div {:style {:fontSize 11.5 :color "var(--ant-color-text-secondary, #64748b)" :marginTop 2}} (:subtitle spec)])]
          [:> Space {:size 6}
           [:> Segmented {:size "small" :value mode :onChange set-mode!
                          :options #js [#js {:value "chart" :label "图表" :icon (r/as-element [:> BarChartOutlined])}
                                        #js {:value "data" :label "数据" :icon (r/as-element [:> TableOutlined])}]}]
           (when (and svg-able? (= mode "chart"))
             [:> Tooltip {:title "导出矢量 SVG 图片"}
              [:> Button {:size "small" :icon (r/as-element [:> DownloadOutlined])
                          :onClick #(download-svg! box-ref (:title spec))} "导出"]])]]
         (if (= mode "data")
           [data-table-view spec]
           (case t
             "kpi" [kpi-view spec]
             "bar" [bar-svg-view spec]
             "grouped-bar" [grouped-bar-view spec]
             "stacked-bar" [stacked-bar-view spec]
             "hbar" [hbar-view spec]
             "donut" [donut-view spec]
             "gauge" [gauge-view spec]
             [data-table-view spec]))]))))
