(ns com.ruoyi.frontend.pages.ai.markdown-view
  "XSS 安全的纯 Reagent Markdown 渲染组件 (适配 Ant Design 6 Token)."
  (:require
    [clojure.string :as str]
    [com.ruoyi.frontend.pages.ai.ai-chart :as ai-chart]
    [com.ruoyi.frontend.pages.ai.markdown-parser :as md]))


(defn- render-inline-node
  [idx [kind v1 v2]]
  (case kind
    :code ^{:key idx} [:code {:style {:padding "1px 6px" :borderRadius 4 :fontSize "0.9em"
                                      :background "var(--ant-color-fill-tertiary, #f5f7fa)"
                                      :color "var(--ant-color-text, #1f2937)"
                                      :fontFamily "ui-monospace, SFMono-Regular, Menlo, Consolas, monospace"}}
                       v1]
    :strong ^{:key idx} [:strong {:style {:fontWeight 600}} v1]
    :em ^{:key idx} [:em v1]
    :del ^{:key idx} [:del {:style {:opacity 0.72}} v1]
    :link ^{:key idx} [:a {:href v2 :target "_blank" :rel "noopener noreferrer"
                           :style {:color "var(--ant-color-link, #1677ff)" :textDecoration "underline"}}
                       v1]
    ^{:key idx} [:span v1]))


(defn- render-inline
  [text]
  (into [:<>] (map-indexed render-inline-node (md/parse-inline text))))


(defn- render-table
  [{:keys [headers aligns rows]}]
  [:div {:style {:overflowX "auto" :margin "8px 0" :borderRadius 8
                 :border "1px solid var(--ant-color-border, #d9d9d9)"}}
   [:table {:style {:width "100%" :borderCollapse "collapse" :fontSize 12.5
                    :lineHeight 1.5 :background "var(--ant-color-bg-container, #ffffff)"}}
    [:thead
     [:tr {:style {:background "var(--ant-color-fill-tertiary, #f5f7fa)"}}
      (for [[i h] (map-indexed vector headers)]
        ^{:key i}
        [:th {:style {:padding "7px 11px" :fontWeight 600 :whiteSpace "nowrap"
                      :textAlign (nth aligns i "left")
                      :color "var(--ant-color-text, #1f2937)"
                      :borderBottom "1px solid var(--ant-color-border, #d9d9d9)"
                      :borderRight (when (< i (dec (count headers)))
                                     "1px solid var(--ant-color-border-secondary, #e8e8e8)")}}
         (render-inline h)])]]
    [:tbody
     (for [[ri row] (map-indexed vector rows)]
       ^{:key ri}
       [:tr {:style {:background (if (odd? ri) "var(--ant-color-fill-quaternary, #fafafa)" "transparent")}}
        (for [[ci cell] (map-indexed vector row)]
          ^{:key ci}
          [:td {:style {:padding "6px 11px"
                        :textAlign (nth aligns ci "left")
                        :color "var(--ant-color-text-tertiary, #475569)"
                        :borderBottom (when (< ri (dec (count rows)))
                                        "1px solid var(--ant-color-border-secondary, #e8e8e8)")
                        :borderRight (when (< ci (dec (count headers)))
                                       "1px solid var(--ant-color-border-secondary, #e8e8e8)")}}
           (render-inline cell)])])]]])


(defn- render-code
  [{:keys [lang text]}]
  [:div {:style {:margin "8px 0" :borderRadius 8 :overflow "hidden"
                 :border "1px solid var(--ant-color-border-secondary, #e8e8e8)"
                 :background "var(--ant-color-fill-quaternary, #fafafa)"}}
   (when (seq lang)
     [:div {:style {:padding "4px 10px" :fontSize 11 :fontWeight 600
                    :color "var(--ant-color-text-secondary, #64748b)"
                    :background "var(--ant-color-fill-tertiary, #f5f7fa)"
                    :borderBottom "1px solid var(--ant-color-border-secondary, #e8e8e8)"}}
      lang])
   [:pre {:style {:margin 0 :padding "10px 12px" :overflowX "auto" :fontSize 12
                  :lineHeight 1.55 :color "var(--ant-color-text, #1f2937)"
                  :fontFamily "ui-monospace, SFMono-Regular, Menlo, Consolas, monospace"}}
    [:code text]]])


(def ^:private heading-sizes {1 17 2 15.5 3 14.5 4 13.5})


(defn- render-heading
  [{:keys [level text]}]
  [:div {:style {:fontSize (get heading-sizes level 14) :fontWeight 700
                 :margin "8px 0 6px" :color "var(--ant-color-text, #1f2937)"}}
   (render-inline text)])


(defn- render-list
  [tag items]
  [tag {:style {:margin "6px 0" :paddingLeft 20}}
   (for [[i item] (map-indexed vector items)]
     ^{:key i} [:li {:style {:margin "3px 0"}} (render-inline item)])])


(defn- render-quote
  [{:keys [lines]}]
  [:blockquote {:style {:margin "8px 0" :padding "6px 12px"
                        :borderLeft "3px solid var(--ant-color-primary, #1677ff)"
                        :background "var(--ant-color-fill-quaternary, #fafafa)"
                        :color "var(--ant-color-text-secondary, #64748b)"
                        :borderRadius "0 6px 6px 0"}}
   (render-inline (str/join "\n" lines))])


(defn- render-paragraph
  [{:keys [lines]}]
  [:p {:style {:margin "4px 0" :whiteSpace "pre-wrap"}}
   (for [[i line] (map-indexed vector lines)]
     ^{:key i} [:<> (when (pos? i) [:br]) (render-inline line)])])


(defn- render-suggestions
  [raw-json on-pick]
  (let [items (try (js->clj (js/JSON.parse (str raw-json))) (catch :default _ nil))]
    (when (and (sequential? items) (seq items))
      [:div {:class "ai-suggestions" :style {:marginTop 10 :paddingTop 8 :borderTop "1px dashed #e2e8f0"
                                             :display "flex" :flexWrap "wrap" :gap 6 :alignItems "center"}}
       [:span {:style {:fontSize 11.5 :color "#64748b" :marginRight 4}} "继续追问："]
       (for [[i q] (map-indexed vector items)]
         ^{:key i}
         [:button {:type "button"
                   :onClick #(when on-pick (on-pick (str q)))
                   :style {:padding "4px 11px" :borderRadius 999 :fontSize 12 :cursor "pointer"
                           :border "1px solid #bfdbfe" :background "#eff6ff" :color "#1d4ed8"}}
          (str q " →")])])))


(defn- render-block
  [opts idx blk]
  (let [lang (str/lower-case (str (or (:lang blk) "")))
        el (case (:type blk)
             :table (render-table blk)
             :code (cond
                     (= lang "chart") [ai-chart/render-chart-block (:text blk)]
                     (= lang "suggestions") (render-suggestions (:text blk) (:on-pick opts))
                     :else (render-code blk))
             :heading (render-heading blk)
             :ul (render-list :ul (:items blk))
             :ol (render-list :ol (:items blk))
             :quote (render-quote blk)
             :hr [:hr {:style {:border "none" :borderTop "1px solid var(--ant-color-border-secondary, #e8e8e8)" :margin "10px 0"}}]
             (render-paragraph blk))]
    (when el (with-meta el {:key idx}))))


(defn render-markdown
  "渲染 AI 助手返回的 Markdown 文本 (含 ```chart 矢量图表、```suggestions 追问胶囊与 GFM 表格)."
  ([text] (render-markdown text nil))
  ([text opts]
   (let [blocks (md/parse-blocks text)]
     [:div {:class "ai-markdown-body" :style {:lineHeight 1.65 :fontSize 13.5 :wordBreak "break-word"}}
      (keep-indexed (partial render-block opts) blocks)])))
