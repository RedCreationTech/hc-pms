(ns com.ruoyi.frontend.pages.pms.plan-gantt
  "原生 SVG 交互式甘特图视图 (PPT P12/P13 表格视图切换): 支持按周/按月缩放, 汇总括号条,
   关键路径高亮, 红色里程碑菱形, 橙色关口标记, 依赖连线, 今日红线与悬停提示."
  (:require
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(defn- parse-iso-day
  [s]
  (when (and (string? s) (>= (count s) 10))
    (let [parts (str/split (subs s 0 10) #"-")]
      (when (= 3 (count parts))
        (let [y (js/parseInt (nth parts 0) 10)
              m (js/parseInt (nth parts 1) 10)
              d (js/parseInt (nth parts 2) 10)]
          (when (and (not (js/isNaN y)) (not (js/isNaN m)) (not (js/isNaN d)))
            (Math/round (/ (js/Date.UTC y (dec m) d) 86400000.0))))))))


(defn- day->label
  [epoch-day fmt]
  (let [dt (js/Date. (* epoch-day 86400000))
        y (.getUTCFullYear dt)
        m (inc (.getUTCMonth dt))
        d (.getUTCDate dt)
        pad (fn [n] (if (< n 10) (str "0" n) (str n)))]
    (if (= fmt :month)
      (str y "-" (pad m))
      (str (pad m) "/" (pad d)))))


(defn- today-epoch-day
  []
  (let [now (js/Date.)]
    (Math/round (/ (js/Date.UTC (.getFullYear now) (.getMonth now) (.getDate now)) 86400000.0))))


(defn- row-range
  [row fallback-s]
  (let [s (or (parse-iso-day (:planned_start row))
              (parse-iso-day (:start_date row))
              fallback-s)
        dur (max 1 (or (:duration_days row) 1))
        e (or (parse-iso-day (:planned_end row))
              (if (= "milestone" (:task_type row)) s (+ s (dec dur))))]
    [s (max s e)]))


(defn- mini-icon
  [row]
  (let [nm (str (:name row))
        gate? (or (= "gate" (:task_type row))
                  (boolean (re-find #"关口|Gate|DQ确认|需求确认|交底|SAT确认" nm)))]
    (cond
      (or (:is_root row) (= "summary" (:task_type row)))
      [:span {:style {:display "inline-block" :width 8 :height 8 :borderRadius 2 :background "#22c55e" :flexShrink 0}}]
      (= "milestone" (:task_type row))
      [:span {:style {:display "inline-block" :width 8 :height 8 :background "#ef4444" :transform "rotate(45deg)" :flexShrink 0}}]
      gate?
      [:span {:style {:display "inline-block" :width 8 :height 8 :borderRadius "50%" :background "#ea580c" :flexShrink 0}}]
      :else
      [:span {:style {:display "inline-block" :width 8 :height 8 :borderRadius 2 :background "#f59e0b" :flexShrink 0}}])))


(defn- ticks-for
  [min-d max-d scale px-per-day]
  (let [step (if (= scale "month") 30 7)
        start (- min-d (mod min-d step))]
    (loop [d start out []]
      (if (> d max-d)
        out
        (recur (+ d step)
               (conj out {:day d
                          :x (* (- d min-d) px-per-day)
                          :label (day->label d (if (= scale "month") :month :week))}))))))


(defn gantt-view
  "原生 SVG 交互式甘特图组件."
  [{:keys [rows dependencies project expanded toggle! on-edit]}]
  (let [[scale set-scale!] (hooks/use-state "month")
        [hover set-hover!] (hooks/use-state nil)
        row-h 38
        header-h 34
        today-d (today-epoch-day)
        fallback-s (or (parse-iso-day (:start_date project)) today-d)
        ranges (mapv #(row-range % fallback-s) rows)
        raw-min (if (seq ranges) (reduce min (map first ranges)) (- today-d 14))
        raw-max (if (seq ranges) (reduce max (map second ranges)) (+ today-d 30))
        min-d (- (min raw-min today-d) 10)
        max-d (+ (max raw-max today-d) 18)
        span-days (max 30 (- max-d min-d))
        px-per-day (if (= scale "month") 4.2 14.0)
        canvas-w (max 760 (int (Math/ceil (* span-days px-per-day))))
        canvas-h (+ header-h (* (max 1 (count rows)) row-h) 12)
        day->x (fn [d] (* (- d min-d) px-per-day))
        ticks (ticks-for min-d max-d scale px-per-day)
        row-pos (into {}
                      (map-indexed
                        (fn [idx row]
                          (let [[sd ed] (nth ranges idx)
                                x1 (day->x sd)
                                x2 (max (+ x1 6) (day->x (inc ed)))]
                            [(:task_id row) {:idx idx :x1 x1 :x2 x2 :y (+ header-h (* idx row-h) (/ row-h 2.0)) :row row}]))
                        rows))
        dep-paths (keep (fn [dep]
                          (let [p (get row-pos (:predecessor_id dep))
                                s (get row-pos (:successor_id dep))]
                            (when (and p s)
                              (let [crit? (and (:critical (:row p)) (:critical (:row s)))
                                    sx (+ (:x2 p) 1) sy (:y p)
                                    tx (- (:x1 s) 2) ty (:y s)
                                    mid (+ sx 10)]
                                {:id (:dependency_id dep)
                                 :crit? crit?
                                 :d (if (<= sx tx)
                                      (str "M " sx " " sy " L " mid " " sy " L " mid " " ty " L " tx " " ty)
                                      (let [my (if (> ty sy) (+ sy 16) (- sy 16))]
                                        (str "M " sx " " sy " L " (+ sx 8) " " sy " L " (+ sx 8) " " my
                                             " L " (- tx 10) " " my " L " (- tx 10) " " ty " L " tx " " ty)))}))))
                        (or dependencies []))]
    [:div {:style {:display "grid" :gap 8}}
     [:div {:style {:display "flex" :alignItems "center" :justifyContent "space-between" :flexWrap "wrap" :gap 8}}
      [antd/space {:size 12 :wrap true}
       [:span {:style {:fontSize 12 :color "#64748b" :display "inline-flex" :alignItems "center" :gap 4}}
        [:span {:style {:width 12 :height 6 :background "#1e293b" :borderRadius 2 :display "inline-block"}}] "汇总计划"]
       [:span {:style {:fontSize 12 :color "#64748b" :display "inline-flex" :alignItems "center" :gap 4}}
        [:span {:style {:width 12 :height 6 :background "#3b82f6" :borderRadius 2 :display "inline-block"}}] "普通任务"]
       [:span {:style {:fontSize 12 :color "#64748b" :display "inline-flex" :alignItems "center" :gap 4}}
        [:span {:style {:width 12 :height 6 :background "#ef4444" :borderRadius 2 :display "inline-block"}}] "关键路径"]
       [:span {:style {:fontSize 12 :color "#64748b" :display "inline-flex" :alignItems "center" :gap 4}}
        [:span {:style {:width 8 :height 8 :background "#ef4444" :transform "rotate(45deg)" :display "inline-block"}}] "里程碑"]
       [:span {:style {:fontSize 12 :color "#64748b" :display "inline-flex" :alignItems "center" :gap 4}}
        [:span {:style {:width 8 :height 8 :background "#ea580c" :borderRadius "50%" :display "inline-block"}}] "关口"]
       [:span {:style {:fontSize 12 :color "#cf1322" :display "inline-flex" :alignItems "center" :gap 4}}
        [:span {:style {:width 10 :height 0 :borderTop "2px dashed #ef4444" :display "inline-block"}}] "今日"]]
      [antd/segmented {:size "small" :value scale :onChange set-scale!
                       :options [{:value "week" :label "按周"}
                                 {:value "month" :label "按月"}]}]]
     [:div {:style {:display "grid" :gridTemplateColumns "290px 1fr" :border "1px solid #e2e8f0" :borderRadius 8 :overflow "hidden" :background "#fff"}}
      ;; Left task labels
      [:div {:style {:borderRight "1px solid #e2e8f0" :background "#fafcff"}}
       [:div {:style {:height header-h :padding "0 12px" :display "flex" :alignItems "center" :fontSize 12
                      :fontWeight 650 :color "#334155" :background "#f1f5f9" :borderBottom "1px solid #e2e8f0"}}
        "WBS 任务名称"]
       (for [[idx row] (map-indexed vector rows)
             :let [depth (or (:tree_depth row) 0)
                   has-kids (:has_children row)
                   exp? (contains? expanded (:tree_key row))]]
         ^{:key (or (:tree_key row) idx)}
         [:div {:style {:height row-h :padding "0 8px" :paddingLeft (+ 8 (* 12 depth))
                        :display "flex" :alignItems "center" :gap 6 :fontSize 12
                        :borderBottom "1px solid #f1f5f9"
                        :background (if (even? idx) "#fff" "#f8fafc")
                        :overflow "hidden" :whiteSpace "nowrap"}}
          (when has-kids
            [:button {:type "button" :on-click #(toggle! (:tree_key row))
                      :style {:width 14 :height 14 :lineHeight "11px" :fontSize 10 :padding 0 :flexShrink 0
                              :border "1px solid #91caff" :borderRadius 2 :background "#e6f4ff" :color "#1677ff" :cursor "pointer"}}
             (if exp? "−" "+")])
          [mini-icon row]
          [:span {:title (:name row)
                  :style {:overflow "hidden" :textOverflow "ellipsis"
                          :fontWeight (if (or (:is_root row) (= "summary" (:task_type row))) 600 400)
                          :color (cond (:is_root row) "#1677ff" (= "cancelled" (:status row)) "#94a3b8" :else "#1e293b")}}
           (:name row)]])]
      ;; Right scrollable SVG canvas
      [:div {:style {:overflowX "auto" :position "relative"}}
       [:svg {:width canvas-w :height canvas-h :style {:display "block"}}
        [:defs
         [:marker {:id "gantt-arrow" :viewBox "0 0 8 8" :refX 7 :refY 4 :markerWidth 5 :markerHeight 5 :orient "auto"}
          [:path {:d "M 0 0 L 8 4 L 0 8 z" :fill "#94a3b8"}]]
         [:marker {:id "gantt-arrow-red" :viewBox "0 0 8 8" :refX 7 :refY 4 :markerWidth 5 :markerHeight 5 :orient "auto"}
          [:path {:d "M 0 0 L 8 4 L 0 8 z" :fill "#ef4444"}]]]
        ;; Header strip
        [:rect {:x 0 :y 0 :width canvas-w :height header-h :fill "#f1f5f9"}]
        [:line {:x1 0 :y1 header-h :x2 canvas-w :y2 header-h :stroke "#cbd5e1"}]
        ;; Time grid ticks
        (for [{:keys [day x label]} ticks]
          ^{:key day}
          [:g
           [:line {:x1 x :y1 0 :x2 x :y2 canvas-h :stroke "#e2e8f0" :strokeWidth 0.7}]
           [:text {:x (+ x 5) :y 21 :fontSize 10.5 :fill "#64748b"} label]])
        ;; Alternating row bands
        (for [[idx _] (map-indexed vector rows)
              :let [ry (+ header-h (* idx row-h))]]
          ^{:key (str "band-" idx)}
          [:g
           [:rect {:x 0 :y ry :width canvas-w :height row-h :fill (if (even? idx) "transparent" "rgba(248,250,252,0.55)")}]
           [:line {:x1 0 :y1 (+ ry row-h) :x2 canvas-w :y2 (+ ry row-h) :stroke "#f1f5f9"}]])
        ;; Dependency connectors
        (for [{:keys [id crit? d]} dep-paths]
          ^{:key id}
          [:path {:d d :fill "none" :stroke (if crit? "#ef4444" "#94a3b8") :strokeWidth (if crit? 1.4 1.0)
                  :markerEnd (if crit? "url(#gantt-arrow-red)" "url(#gantt-arrow)")}])
        ;; Bars
        (for [[idx row] (map-indexed vector rows)
              :let [[sd ed] (nth ranges idx)
                    x1 (day->x sd)
                    x2 (max (+ x1 8) (day->x (inc ed)))
                    bw (- x2 x1)
                    cy (+ header-h (* idx row-h) (/ row-h 2.0))
                    pct (max 0 (min 100 (or (if (or (:is_root row) (= "summary" (:task_type row)))
                                              (:rollup_percent row)
                                              (:percent_complete row))
                                            0)))
                    pw (* bw (/ pct 100.0))
                    nm (str (:name row))
                    sum? (or (:is_root row) (= "summary" (:task_type row)))
                    ms? (= "milestone" (:task_type row))
                    gate? (or (= "gate" (:task_type row)) (boolean (re-find #"关口|Gate|DQ确认|需求确认|交底|SAT确认" nm)))
                    muted? (contains? #{"paused" "cancelled"} (:status row))]]
          ^{:key (or (:tree_key row) idx)}
          [:g {:style {:cursor (when (and on-edit (not (:virtual? row))) "pointer")}
               :onMouseEnter #(set-hover! {:row row :sd sd :ed ed :pct pct})
               :onMouseLeave #(set-hover! nil)
               :onClick #(when (and on-edit (not (:virtual? row))) (on-edit row))}
           (cond
             ms?
             [:polygon {:points (str x1 "," (- cy 7) " " (+ x1 7) "," cy " " x1 "," (+ cy 7) " " (- x1 7) "," cy)
                        :fill "#ef4444" :stroke "#fff" :strokeWidth 1}]
             gate?
             [:circle {:cx x1 :cy cy :r 7 :fill "#ea580c" :stroke "#fff" :strokeWidth 1.2}]
             sum?
             [:g
              [:rect {:x x1 :y (- cy 4) :width bw :height 8 :rx 2 :fill "#334155" :opacity 0.85}]
              (when (pos? pw)
                [:rect {:x x1 :y (- cy 4) :width pw :height 8 :rx 2 :fill "#22c55e"}])]
             :else
             [:g
              [:rect {:x x1 :y (- cy 8) :width bw :height 16 :rx 4
                      :fill (cond muted? "#cbd5e1" (:critical row) "#fca5a5" :else "#bfdbfe")
                      :stroke (cond muted? "#94a3b8" (:critical row) "#dc2626" :else "#3b82f6")
                      :strokeWidth 1
                      :strokeDasharray (when muted? "3 2")}]
              (when (pos? pw)
                [:rect {:x x1 :y (- cy 8) :width pw :height 16 :rx 4
                        :fill (cond muted? "#94a3b8" (:critical row) "#dc2626" :else "#2563eb")}])
              (when (>= bw 52)
                [:text {:x (+ x1 6) :y (+ cy 3.5) :fontSize 9.5 :fontWeight 600
                        :fill (if (> pct 35) "#fff" "#1e3a8a")}
                 (str pct "%")])])])
        ;; Today line
        (let [tx (day->x today-d)]
          [:g
           [:line {:x1 tx :y1 header-h :x2 tx :y2 canvas-h :stroke "#ef4444" :strokeWidth 1.3 :strokeDasharray "4 3"}]
           [:rect {:x (- tx 16) :y 5 :width 32 :height 16 :rx 8 :fill "#ef4444"}]
           [:text {:x tx :y 16.5 :textAnchor "middle" :fontSize 9.5 :fontWeight 600 :fill "#fff"} "今日"]])]]]
     (when hover
       (let [{:keys [row sd ed pct]} hover]
         [:div {:style {:padding "6px 12px" :borderRadius 6 :background "#f8fafc" :border "1px solid #e2e8f0"
                        :fontSize 12 :color "#334155" :display "flex" :gap 14 :flexWrap "wrap"}}
          [:strong (:name row)]
          [:span (str "编码：" (or (:wbs_code row) "—"))]
          [:span (str "排程：" (day->label sd :week) " → " (day->label ed :week))]
          [:span (str "进度：" pct "%")]
          [:span (str "执行人：" (or (:owner_name row) "未指派"))]]))]))
