(ns com.ruoyi.frontend.pages.pms.doc-workbench
  "项目文档交付包左右分栏工作台 (PPT P58): 层级号+无缝树连线+文件夹级联勾选+批量ZIP下载, 右侧版本切换下拉+内联预览/下载."
  (:require
    ["@ant-design/icons" :refer [DownloadOutlined EyeOutlined FileTextOutlined FolderFilled FolderOpenFilled]]
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.api :as api]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def ^:private class-labels
  {"public" "公开" "internal" "内部" "confidential" "机密"})


(def ^:private class-colors
  {"public" "green" "internal" "blue" "confidential" "red"})


(def ^:private status-labels
  {"draft" "正在工作" "registered" "正在工作" "in_review" "正在审阅"
   "approved" "已发布" "rejected" "已驳回" "discarded" "已作废"})


(def ^:private status-colors
  {"draft" "default" "registered" "blue" "in_review" "orange"
   "approved" "green" "rejected" "red" "discarded" "default"})


(defn- fetch-auth-blob!
  [path method body on-ok on-err]
  (let [token (api/get-token)
        opts (cond-> {:method (str/upper-case (name method))
                      :headers (cond-> {}
                                 token (assoc "Authorization" (str "Bearer " token))
                                 body (assoc "Content-Type" "application/json"))}
               body (assoc :body (js/JSON.stringify (clj->js body))))]
    (-> (js/fetch (str "/api/pms" path) (clj->js opts))
        (.then (fn [resp]
                 (if (.-ok resp)
                   (.blob resp)
                   (-> (.json resp)
                       (.then (fn [^js j] (throw (js/Error. (or (.-msg j) (str "HTTP " (.-status resp)))))))))))
        (.then on-ok)
        (.catch (fn [e] (when on-err (on-err (.-message e))))))))


(defn- trigger-download!
  [blob filename]
  (let [url (.createObjectURL js/URL blob)
        a (.createElement js/document "a")]
    (set! (.-href a) url)
    (set! (.-download a) filename)
    (.appendChild (.-body js/document) a)
    (.click a)
    (.remove a)
    (js/setTimeout #(.revokeObjectURL js/URL url) 5000)))


(defn- group-revisions
  "按文档 :code 分组并按版本号降序排列, 返回 [revisions-by-code latest-docs]."
  [docs]
  (let [by-code (reduce (fn [acc d]
                          (let [k (or (not-empty (:code d)) (:id d))]
                            (update acc k (fnil conj []) d)))
                        {} docs)
        sorted (into {} (map (fn [[k vs]]
                               [k (vec (sort-by #(or (:revision %) 0) > vs))])
                             by-code))
        latest (->> sorted vals (map first) (sort-by #(or (:code %) (:title %) "")) vec)]
    [sorted latest]))


(defn- build-tree-rows
  "构造带 ancestors/last?/leaf_ids/has_children? 的扁平树表行, 供无缝竖线/折线与级联勾选."
  [latest-docs nodes query depth-limit collapsed]
  (let [ql (str/lower-case (str/trim (or query "")))
        searching? (not (str/blank? ql))
        node-by-id (into {} (map (juxt :node_id identity) nodes))
        filtered (filterv (fn [d]
                            (or (not searching?)
                                (str/includes? (str/lower-case (str (:code d) " " (:title d) " " (:category d) " " (:filename d))) ql)))
                          latest-docs)
        grouped (vec (sort-by first (group-by #(or (not-empty (:stage %)) "未分阶段") filtered)))
        stg-count (count grouped)
        rows (atom [])]
    (doseq [[si [stage s-docs]] (map-indexed vector grouped)]
      (let [s-key (str "stg::" stage)
            s-last? (= si (dec stg-count))
            s-leaf-ids (mapv :id s-docs)
            s-show-kids? (and (>= depth-limit 1) (or searching? (not (contains? collapsed s-key))))]
        (swap! rows conj {:row_key s-key :kind :stage :depth 0 :title stage
                          :count (count s-docs) :leaf_ids s-leaf-ids
                          :ancestors [] :last? s-last?
                          :has_children? (>= depth-limit 1)
                          :expanded? s-show-kids?})
        (when s-show-kids?
          (let [by-node (vec (sort-by first (group-by #(or (not-empty (:node_id %)) "__main__") s-docs)))
                nd-count (count by-node)
                s-anc [(not s-last?)]]
            (doseq [[ni [nid n-docs]] (map-indexed vector by-node)]
              (let [n-key (str "nd::" stage "::" nid)
                    n-last? (= ni (dec nd-count))
                    n-leaf-ids (mapv :id n-docs)
                    nlabel (if (= nid "__main__")
                             "主项目交付包"
                             (if-let [nd (get node-by-id nid)]
                               (str (:name nd) " (" (:node_code nd) ")")
                               "关联节点"))
                    n-show-kids? (and (>= depth-limit 2) (or searching? (not (contains? collapsed n-key))))]
                (swap! rows conj {:row_key n-key :kind :node :depth 1 :title nlabel
                                  :count (count n-docs) :leaf_ids n-leaf-ids
                                  :ancestors s-anc :last? n-last?
                                  :has_children? (>= depth-limit 2)
                                  :expanded? n-show-kids?})
                (when n-show-kids?
                  (let [by-cat (vec (sort-by first (group-by #(or (not-empty (:category %)) "通用交付件") n-docs)))
                        cat-count (count by-cat)
                        n-anc (conj s-anc (not n-last?))]
                    (doseq [[ci [cat c-docs]] (map-indexed vector by-cat)]
                      (let [c-key (str "cat::" stage "::" nid "::" cat)
                            c-last? (= ci (dec cat-count))
                            c-leaf-ids (mapv :id c-docs)
                            c-show-kids? (and (>= depth-limit 3) (or searching? (not (contains? collapsed c-key))))]
                        (swap! rows conj {:row_key c-key :kind :folder :depth 2 :title cat
                                          :count (count c-docs) :leaf_ids c-leaf-ids
                                          :ancestors n-anc :last? c-last?
                                          :has_children? (>= depth-limit 3)
                                          :expanded? c-show-kids?})
                        (when c-show-kids?
                          (let [d-count (count c-docs)
                                c-anc (conj n-anc (not c-last?))]
                            (doseq [[di d] (map-indexed vector c-docs)]
                              (swap! rows conj (assoc d
                                                      :row_key (:id d)
                                                      :kind :doc
                                                      :depth 3
                                                      :leaf_ids [(:id d)]
                                                      :ancestors c-anc
                                                      :last? (= di (dec d-count))
                                                      :has_children? false
                                                      :expanded? false)))))))))))))))
    @rows))


(defn- semantic-icon
  [kind expanded?]
  (case kind
    :stage [:span {:style {:display "inline-flex" :alignItems "center" :color "#1677ff" :fontSize 13}}
            (if expanded? [:> FolderOpenFilled] [:> FolderFilled])]
    :node [:span {:style {:display "inline-flex" :alignItems "center" :color "#0891b2" :fontSize 13}}
           (if expanded? [:> FolderOpenFilled] [:> FolderFilled])]
    :folder [:span {:style {:display "inline-flex" :alignItems "center" :color "#d97706" :fontSize 13}}
             (if expanded? [:> FolderOpenFilled] [:> FolderFilled])]
    [:span {:style {:display "inline-flex" :alignItems "center" :color "#16a34a" :fontSize 13}}
     [:> FileTextOutlined]]))


(defn- tree-name-cell
  "无缝竖线与折线锚定到外层 position:relative 且零纵向 padding 的 td."
  [row toggle-collapse!]
  (let [depth (or (:depth row) 0)
        anc (or (:ancestors row) [])
        last? (:last? row)
        has-kids? (:has_children? row)
        expanded? (:expanded? row)
        doc? (= :doc (:kind row))
        slot-w 18
        line-color "#cbd5e1"
        trunk-x (fn [k] (+ 14 (* k slot-w)))]
    [:div {:style {:display "flex" :alignItems "center" :minHeight 36 :paddingRight 8 :whiteSpace "nowrap"}}
     ;; 1. 祖先层级持续竖线
     (for [k (range (max 0 (dec depth)))
           :when (nth anc k false)]
       ^{:key (str "anc-" k)}
       [:span {:style {:position "absolute" :left (trunk-x k) :top 0 :bottom -1
                       :borderLeft (str "1px solid " line-color) :pointerEvents "none" :zIndex 0}}])
     ;; 2. 当前层级来自父级的竖线 + 横向折线
     (when (pos? depth)
       [:<>
        [:span {:style (merge {:position "absolute" :left (trunk-x (dec depth)) :top 0
                               :borderLeft (str "1px solid " line-color) :pointerEvents "none" :zIndex 0}
                              (if last? {:height "50%"} {:bottom -1}))}]
        [:span {:style {:position "absolute" :left (trunk-x (dec depth)) :top "50%"
                        :width (if has-kids? 11 15)
                        :borderTop (str "1px solid " line-color) :pointerEvents "none" :zIndex 0}}]])
     ;; 3. 已展开父节点的向下引出主干线
     (when (and has-kids? expanded?)
       [:span {:style {:position "absolute" :left (trunk-x depth) :top "50%" :bottom -1
                       :borderLeft (str "1px solid " line-color) :pointerEvents "none" :zIndex 0}}])
     ;; 层级缩进
     (when (pos? depth)
       [:span {:style {:display "inline-block" :width (* depth slot-w) :flexShrink 0}}])
     ;; 当前节点槽位: 容器放 [−]/[+], 文档直接放绿色文件图标
     [:span {:style {:display "inline-flex" :alignItems "center" :justifyContent "center"
                     :width 18 :marginLeft 5 :flexShrink 0 :position "relative" :zIndex 1}}
      (if has-kids?
        [:button {:type "button"
                  :aria-label (if expanded? "折叠" "展开")
                  :onClick (fn [e] (.stopPropagation e) (toggle-collapse! (:row_key row)))
                  :style {:width 14 :height 14 :lineHeight "11px" :fontSize 11 :padding 0
                          :border "1px solid #91caff" :borderRadius 2 :background "#e6f4ff"
                          :color "#1677ff" :cursor "pointer" :textAlign "center" :fontWeight 600}}
         (if expanded? "−" "+")]
        [semantic-icon (:kind row) false])]
     ;; 容器图标跟在折叠按钮右侧
     (if has-kids?
       [:span {:style {:display "inline-flex" :alignItems "center" :marginLeft 4 :marginRight 5 :flexShrink 0}}
        [semantic-icon (:kind row) expanded?]]
       [:span {:style {:display "inline-block" :width 4 :flexShrink 0}}])
     [:span {:style {:overflow "hidden" :textOverflow "ellipsis" :minWidth 0
                     :fontWeight (if doc? 400 600)
                     :color (if (:selected? row) "#0958d9" "#1e293b")}}
      (if doc?
        (str (:title row) (when (seq (:code row)) (str " · " (:code row))))
        (str (:title row) " (" (:count row) ")"))]]))


(defn- cascade-checkbox
  "支持 indeterminate 半选状态的原生复选框."
  [{:keys [checked? indeterminate? aria-label on-change]}]
  [:input {:type "checkbox"
           :aria-label aria-label
           :checked (boolean checked?)
           :ref (fn [el] (when el (set! (.-indeterminate el) (boolean indeterminate?))))
           :onClick #(.stopPropagation %)
           :onChange on-change
           :style {:cursor "pointer" :width 14 :height 14 :accentColor "#1677ff"}}])


(defn doc-deliverables-workbench
  "左右分栏项目文档交付包工作台."
  [{:keys [base documents nodes on-new-doc on-revise on-submit on-decide editable? approve?]}]
  (let [active-docs (filterv #(not= "discarded" (:status %)) (or documents []))
        [revisions-by-code latest-docs] (group-revisions active-docs)
        active-by-id (into {} (map (juxt :id identity) active-docs))
        [query set-query!] (hooks/use-state "")
        [depth-limit set-depth-limit!] (hooks/use-state 4)
        [collapsed set-collapsed!] (hooks/use-state #{})
        [selected-id set-selected-id!] (hooks/use-state (:id (first latest-docs)))
        [checked-ids set-checked-ids!] (hooks/use-state #{})
        [downloading? set-downloading!] (hooks/use-state false)
        [preview-url set-preview-url!] (hooks/use-state nil)
        [preview-kind set-preview-kind!] (hooks/use-state nil)
        [preview-err set-preview-err!] (hooks/use-state nil)
        selected (or (get active-by-id selected-id) (first latest-docs))
        doc-revisions (when selected
                        (get revisions-by-code (or (not-empty (:code selected)) (:id selected)) [selected]))
        toggle-collapse! (fn [k]
                           (set-collapsed! (fn [prev]
                                             (if (contains? prev k) (disj prev k) (conj prev k)))))
        rows (build-tree-rows latest-docs (or nodes []) query depth-limit collapsed)
        open-preview! (fn [doc]
                        (set-preview-err! nil)
                        (when preview-url (.revokeObjectURL js/URL preview-url))
                        (set-preview-url! nil)
                        (fetch-auth-blob!
                          (str base "/documents/" (:id doc) "/preview")
                          :get nil
                          (fn [blob]
                            (let [url (.createObjectURL js/URL blob)
                                  ct (or (.-type blob) "")]
                              (set-preview-kind! (cond (str/includes? ct "image") :image
                                                       (str/includes? ct "pdf") :pdf
                                                       :else :text))
                              (set-preview-url! url)))
                          (fn [msg] (set-preview-err! (str "在线预览暂不可用：" msg)))))
        batch-zip! (fn []
                     (when (and (seq checked-ids) (not downloading?))
                       (set-downloading! true)
                       (fetch-auth-blob!
                         (str base "/documents/batch-download")
                         :post {:document_ids (vec checked-ids)}
                         (fn [blob]
                           (set-downloading! false)
                           (trigger-download! blob "project-documents.zip")
                           (antd/success! (str "已打包下载 " (count checked-ids) " 份交付文档")))
                         (fn [msg]
                           (set-downloading! false)
                           (antd/error! (str "批量下载失败：" msg))))))
        download-one! (fn [doc]
                        (fetch-auth-blob!
                          (str base "/documents/" (:id doc) "/download")
                          :get nil
                          (fn [blob] (trigger-download! blob (or (:filename doc) (str (:code doc) ".bin"))))
                          (fn [msg] (antd/error! (str "下载失败：" msg)))))]
    [:div {:style {:display "grid" :gridTemplateColumns "minmax(0, 1.38fr) minmax(320px, 0.88fr)" :gap 14 :alignItems "start"}}
     ;; 左栏: 交付包文件夹树表
     [:div {:style {:border "1px solid #e2e8f0" :borderRadius 8 :background "#fff" :padding 12 :minWidth 0}}
      [:div {:style {:display "flex" :gap 8 :flexWrap "wrap" :alignItems "center" :marginBottom 10}}
       [antd/input {:size "small" :allowClear true :placeholder "搜索编号 / 名称 / 文件名"
                    :value query :onChange #(set-query! (.. % -target -value))
                    :style {:width 210 :height 30}}]
       [antd/space {:size 4}
        (for [[n lbl] [[4 "All"] [1 "1"] [2 "2"] [3 "3"]]]
          ^{:key lbl}
          [antd/button {:size "small" :type (if (= depth-limit n) "primary" "default")
                        :on-click #(do (set-depth-limit! n) (set-collapsed! #{}))} lbl])]
       [:div {:style {:flex 1}}]
       (when (seq checked-ids)
         [antd/button {:size "small" :type "primary" :loading downloading? :on-click batch-zip!}
          (str "批量下载 (" (count checked-ids) ")")])
       (when (and editable? on-new-doc)
         [antd/button {:size "small" :on-click on-new-doc} "+ 新增文档"])]
      [:div {:style {:maxHeight 480 :overflowY "auto" :border "1px solid #e2e8f0" :borderRadius 6}}
       [:table {:style {:width "100%" :borderCollapse "collapse" :fontSize 12.5}}
        [:thead {:style {:position "sticky" :top 0 :background "#f8fafc" :zIndex 3 :borderBottom "1px solid #e2e8f0"}}
         [:tr
          [:th {:style {:padding "7px 4px" :width 30 :textAlign "center" :color "#64748b" :fontSize 11.5}} "级"]
          [:th {:style {:padding "7px 8px" :textAlign "left"}} "交付包 / 受控文档"]
          [:th {:style {:padding "7px 6px" :width 56 :textAlign "center"}} "版本"]
          [:th {:style {:padding "7px 6px" :width 82 :textAlign "center"}} "状态"]
          [:th {:style {:padding "7px 6px" :width 58 :textAlign "center"}} "密级"]
          [:th {:style {:padding "7px 4px" :width 38 :textAlign "center"}} "勾选"]]]
        [:tbody
         (if (empty? rows)
           [:tr [:td {:colSpan 6 :style {:padding 24 :textAlign "center" :color "#94a3b8"}} "暂无匹配的交付文档"]]
           (for [row rows
                 :let [doc? (= :doc (:kind row))
                       sel? (and doc? selected (= (:code selected) (:code row)))
                       leaf-ids (or (:leaf_ids row) [])
                       hit-count (count (filter #(contains? checked-ids %) leaf-ids))
                       all-checked? (and (pos? (count leaf-ids)) (= hit-count (count leaf-ids)))
                       some-checked? (and (pos? hit-count) (< hit-count (count leaf-ids)))]]
             ^{:key (:row_key row)}
             [:tr {:style {:background (if sel? "#e6f4ff" (if doc? "#fff" "#fafbfd"))
                           :borderBottom "1px solid #f1f5f9"
                           :cursor (if doc? "pointer" "default")}
                   :onClick (when doc?
                              #(do (set-selected-id! (:id row))
                                   (set-preview-url! nil)
                                   (set-preview-err! nil)))}
              [:td {:style {:padding 0 :textAlign "center" :fontSize 11 :color "#8c8c8c"
                            :fontVariantNumeric "tabular-nums" :fontFamily "monospace"}}
               (:depth row)]
              [:td {:style {:padding 0 :position "relative" :maxWidth 340 :overflow "hidden"}}
               [tree-name-cell (assoc row :selected? sel?) toggle-collapse!]]
              [:td {:style {:padding "0 6px" :textAlign "center" :fontFamily "monospace" :fontSize 11.5}}
               (when doc?
                 [:span {:style {:display "inline-block" :padding "1px 6px" :borderRadius 4
                                 :border "1px solid #e2e8f0" :background "#f8fafc" :color "#334155"}}
                  (str "v" (or (:revision row) 1))])]
              [:td {:style {:padding "0 6px" :textAlign "center"}}
               (when doc?
                 [antd/tag {:color (get status-colors (:status row) "default") :style {:marginRight 0 :fontSize 11}}
                  (get status-labels (:status row) (:status row))])]
              [:td {:style {:padding "0 6px" :textAlign "center"}}
               (when doc?
                 [antd/tag {:color (get class-colors (:classification row) "default") :style {:marginRight 0 :fontSize 11}}
                  (get class-labels (:classification row) (or (:classification row) "内部"))])]
              [:td {:style {:padding 0 :textAlign "center"}}
               (when (seq leaf-ids)
                 [cascade-checkbox
                  {:checked? all-checked?
                   :indeterminate? some-checked?
                   :aria-label (str "选择 " (:title row))
                   :on-change (fn [e]
                                (let [on? (.. e -target -checked)]
                                  (set-checked-ids!
                                    (fn [prev]
                                      (if on?
                                        (into prev leaf-ids)
                                        (reduce disj prev leaf-ids))))))}] )]]))]]]]
     ;; 右栏: 文档详情检查器、版本切换下拉与在线预览
     [:div {:style {:border "1px solid #e2e8f0" :borderRadius 8 :background "#fff" :padding 14 :position "sticky" :top 12}}
      (if-not selected
        [:div {:style {:padding "40px 12px" :textAlign "center" :color "#94a3b8" :fontSize 13}}
         "点击左侧任意受控文档查看详情、在线预览或下载"]
        [:div {:style {:display "grid" :gap 12}}
         ;; 抬头 + 右上角版本切换下拉
         [:div {:style {:display "flex" :alignItems "center" :justifyContent "space-between" :gap 8 :flexWrap "wrap"}}
          [:div {:style {:display "flex" :alignItems "center" :gap 6 :minWidth 0 :flex 1}}
           [:span {:style {:color "#16a34a" :fontSize 15 :flexShrink 0}} [:> FileTextOutlined]]
           [:span {:title (:title selected)
                   :style {:fontWeight 700 :fontSize 14.5 :color "#0f172a"
                           :overflow "hidden" :textOverflow "ellipsis" :whiteSpace "nowrap"}}
            (:title selected)]
           (when (seq (:code selected))
             [:span {:style {:fontSize 12 :color "#64748b" :fontFamily "monospace" :flexShrink 0}}
              (:code selected)])]
          [antd/select {:size "small"
                        :aria-label "切换文档版本"
                        :value (:id selected)
                        :style {:minWidth 154}
                        :options (mapv (fn [rev]
                                         {:value (:id rev)
                                          :label (str "v" (or (:revision rev) 1) " | "
                                                      (get status-labels (:status rev) (:status rev)))})
                                       doc-revisions)
                        :onChange (fn [id]
                                    (set-selected-id! id)
                                    (set-preview-url! nil)
                                    (set-preview-err! nil))}]]
         ;; 基本信息分区抬头
         [:div {:style {:display "flex" :alignItems "center" :gap 6 :paddingLeft 8
                        :borderLeft "3px solid #1677ff" :fontSize 13 :fontWeight 600 :color "#0f172a"}}
          "基本信息"]
         [:div {:style {:display "grid" :gridTemplateColumns "1fr 1fr" :gap "10px 14px" :fontSize 12.5
                        :background "#f8fafc" :padding 12 :borderRadius 6 :border "1px solid #f1f5f9"}}
          [:div [:div {:style {:color "#64748b" :fontSize 11.5}} "名称"]
           [:div {:style {:fontWeight 500 :color "#0f172a" :marginTop 2}} (:title selected)]]
          [:div [:div {:style {:color "#64748b" :fontSize 11.5}} "编码"]
           [:div {:style {:fontFamily "monospace" :marginTop 2}} (or (:code selected) "—")]]
          [:div [:div {:style {:color "#64748b" :fontSize 11.5}} "状态"]
           [antd/tag {:color (get status-colors (:status selected) "default") :style {:marginTop 3 :marginRight 0}}
            (get status-labels (:status selected) (:status selected))]]
          [:div [:div {:style {:color "#64748b" :fontSize 11.5}} "版本"]
           [:div {:style {:fontFamily "monospace" :fontWeight 600 :marginTop 2}}
            (str "v" (or (:revision selected) 1)
                 (when (> (count doc-revisions) 1)
                   (str " (共 " (count doc-revisions) " 版)")))]]
          [:div [:div {:style {:color "#64748b" :fontSize 11.5}} "密级"]
           [antd/tag {:color (get class-colors (:classification selected) "default") :style {:marginTop 3 :marginRight 0}}
            (get class-labels (:classification selected) "内部")]]
          [:div [:div {:style {:color "#64748b" :fontSize 11.5}} "分类 / 阶段"]
           [:div {:style {:fontWeight 500 :marginTop 2}}
            (str (or (not-empty (:category selected)) "通用") " · " (or (not-empty (:stage selected)) "未分阶段"))]]
          [:div {:style {:gridColumn "1 / -1"}}
           [:div {:style {:color "#64748b" :fontSize 11.5}} "主文件"]
           [:div {:style {:display "flex" :alignItems "center" :gap 8 :marginTop 3 :flexWrap "wrap"}}
            [:span {:style {:fontFamily "monospace" :fontSize 12 :wordBreak "break-all" :color "#0f172a"}}
             (or (:filename selected) "文本记录")]
            [antd/button {:type "text" :size "small" :title "在线预览"
                          :style {:padding "0 4px" :height 22 :color "#1677ff"}
                          :icon (r/as-element [:> EyeOutlined])
                          :on-click #(open-preview! selected)}]
            [antd/button {:type "text" :size "small" :title "下载文件"
                          :style {:padding "0 4px" :height 22 :color "#1677ff"}
                          :icon (r/as-element [:> DownloadOutlined])
                          :on-click #(download-one! selected)}]]]
          [:div [:div {:style {:color "#64748b" :fontSize 11.5}} "创建人"]
           [:div {:style {:marginTop 2}} (or (:created_by_name selected) (:actor_name selected) (:uploaded_by selected) "项目成员")]]
          [:div [:div {:style {:color "#64748b" :fontSize 11.5}} "更新时间"]
           [:div {:style {:marginTop 2 :fontSize 12}} (or (:updated_at selected) (:created_at selected) "—")]]]
         [antd/space {:wrap true :size 8}
          [antd/button {:size "small" :type "primary" :icon (r/as-element [:> EyeOutlined])
                        :on-click #(open-preview! selected)} "在线预览"]
          [antd/button {:size "small" :icon (r/as-element [:> DownloadOutlined])
                        :on-click #(download-one! selected)} "下载文件"]
          (when (and editable? on-revise)
            [antd/button {:size "small" :on-click #(on-revise selected)} "新版本"])
          (when (and editable? on-submit (contains? #{"draft" "registered" "rejected"} (:status selected)))
            [antd/button {:size "small" :on-click #(on-submit selected)} "提审"])
          (when (and approve? on-decide (= "in_review" (:status selected)))
            [antd/button {:size "small" :type "primary" :ghost true :on-click #(on-decide selected)} "审批"])]
         (when preview-err
           [:div {:style {:fontSize 12 :color "#cf1322" :background "#fff2f0" :padding 8 :borderRadius 6}} preview-err])
         (when preview-url
           [:div {:style {:border "1px solid #e2e8f0" :borderRadius 6 :overflow "hidden" :background "#f8fafc"}}
            (case preview-kind
              :image [:img {:src preview-url :alt (:filename selected) :style {:width "100%" :maxHeight 280 :objectFit "contain" :display "block"}}]
              :pdf [:iframe {:src preview-url :style {:width "100%" :height 300 :border 0}}]
              [:iframe {:src preview-url :style {:width "100%" :height 220 :border 0 :background "#fff"}}])])])]]))