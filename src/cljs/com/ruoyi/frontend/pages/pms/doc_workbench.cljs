(ns com.ruoyi.frontend.pages.pms.doc-workbench
  "项目文档交付包左右分栏工作台 (PPT P58): 左侧阶段→节点→文档树+层级筛选+多选批量ZIP下载, 右侧详情检查器+在线预览."
  (:require
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.api :as api]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [com.ruoyi.frontend.pages.pms.widgets :as w]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def ^:private class-labels
  {"public" "公开" "internal" "内部" "confidential" "机密"})


(def ^:private class-colors
  {"public" "green" "internal" "blue" "confidential" "red"})


(def ^:private status-labels
  {"draft" "正在工作" "in_review" "正在审阅" "approved" "已发布" "rejected" "已驳回" "discarded" "已作废"})


(def ^:private status-colors
  {"draft" "default" "in_review" "orange" "approved" "green" "rejected" "red" "discarded" "default"})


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


(defn- build-tree-rows
  [docs nodes query depth-limit]
  (let [ql (str/lower-case (str/trim (or query "")))
        node-by-id (into {} (map (juxt :node_id identity) nodes))
        filtered (filterv (fn [d]
                            (or (empty? ql)
                                (str/includes? (str/lower-case (str (:code d) " " (:title d) " " (:category d) " " (:filename d))) ql)))
                          docs)
        grouped (group-by #(or (not-empty (:stage %)) "未分阶段") filtered)
        rows (atom [])]
    (doseq [[stage s-docs] (sort-by key grouped)]
      (swap! rows conj {:row_key (str "stg::" stage) :kind :stage :depth 0 :title stage :count (count s-docs)})
      (when (>= depth-limit 1)
        (let [by-node (group-by #(or (not-empty (:node_id %)) "__main__") s-docs)]
          (doseq [[nid n-docs] (sort-by key by-node)
                  :let [nlabel (if (= nid "__main__") "主项目交付包"
                                   (if-let [nd (get node-by-id nid)] (str (:name nd) " (" (:node_code nd) ")") "关联节点"))]]
            (swap! rows conj {:row_key (str "nd::" stage "::" nid) :kind :node :depth 1 :title nlabel :count (count n-docs)})
            (when (>= depth-limit 2)
              (let [by-cat (group-by #(or (not-empty (:category %)) "通用交付件") n-docs)]
                (doseq [[cat c-docs] (sort-by key by-cat)]
                  (swap! rows conj {:row_key (str "cat::" stage "::" nid "::" cat) :kind :folder :depth 2 :title cat :count (count c-docs)})
                  (when (>= depth-limit 3)
                    (doseq [d c-docs]
                      (swap! rows conj (assoc d :row_key (:id d) :kind :doc :depth 3)))))))))))
    @rows))


(defn doc-deliverables-workbench
  "左右分栏项目文档交付包工作台."
  [{:keys [base documents nodes on-preview-action on-new-doc on-revise on-submit on-decide editable? approve?]}]
  (let [active-docs (filterv #(not= "discarded" (:status %)) (or documents []))
        [query set-query!] (hooks/use-state "")
        [depth-limit set-depth-limit!] (hooks/use-state 4)
        [selected-id set-selected-id!] (hooks/use-state (:id (first active-docs)))
        [checked-ids set-checked-ids!] (hooks/use-state #{})
        [downloading? set-downloading!] (hooks/use-state false)
        [preview-url set-preview-url!] (hooks/use-state nil)
        [preview-kind set-preview-kind!] (hooks/use-state nil)
        [preview-err set-preview-err!] (hooks/use-state nil)
        selected (first (filter #(= selected-id (:id %)) active-docs))
        rows (build-tree-rows active-docs (or nodes []) query depth-limit)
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
    [:div {:style {:display "grid" :gridTemplateColumns "minmax(0, 1.35fr) minmax(300px, 0.85fr)" :gap 14 :alignItems "start"}}
     ;; 左栏: 交付包文件夹树表
     [:div {:style {:border "1px solid #e2e8f0" :borderRadius 8 :background "#fff" :padding 12 :minWidth 0}}
      [:div {:style {:display "flex" :gap 8 :flexWrap "wrap" :alignItems "center" :marginBottom 10}}
       [antd/input {:size "small" :allowClear true :placeholder "搜索编号 / 名称 / 文件名"
                    :value query :onChange #(set-query! (.. % -target -value))
                    :style {:width 210 :height 32}}]
       [antd/space {:size 4}
        (for [[n lbl] [[4 "All"] [1 "1"] [2 "2"] [3 "3"] [4 "4"]]]
          ^{:key (str n "-" lbl)}
          [antd/button {:size "small" :type (if (and (= depth-limit n) (not= lbl "4")) "primary" "default")
                        :on-click #(set-depth-limit! n)} lbl])]
       [:div {:style {:flex 1}}]
       (when (seq checked-ids)
         [antd/button {:size "small" :type "primary" :loading downloading? :on-click batch-zip!}
          (str "批量下载 (" (count checked-ids) ")")])
       (when (and editable? on-new-doc)
         [antd/button {:size "small" :on-click on-new-doc} "+ 新增文档"])]
      [:div {:style {:maxHeight 460 :overflowY "auto" :border "1px solid #f1f5f9" :borderRadius 6}}
       [:table {:style {:width "100%" :borderCollapse "collapse" :fontSize 12.5}}
        [:thead {:style {:position "sticky" :top 0 :background "#f8fafc" :zIndex 2 :borderBottom "1px solid #e2e8f0"}}
         [:tr
          [:th {:style {:padding "7px 6px" :width 28}}]
          [:th {:style {:padding "7px 8px" :textAlign "left"}} "交付包 / 受控文档"]
          [:th {:style {:padding "7px 8px" :width 64 :textAlign "center"}} "版本"]
          [:th {:style {:padding "7px 8px" :width 88 :textAlign "center"}} "状态"]
          [:th {:style {:padding "7px 8px" :width 68 :textAlign "center"}} "密级"]]]
        [:tbody
         (if (empty? rows)
           [:tr [:td {:colSpan 5 :style {:padding 24 :textAlign "center" :color "#94a3b8"}} "暂无匹配的交付文档"]]
           (for [row rows
                 :let [doc? (= :doc (:kind row))
                       sel? (and doc? (= selected-id (:id row)))
                       chk? (and doc? (contains? checked-ids (:id row)))
                       indent (* 16 (:depth row))]]
             ^{:key (:row_key row)}
             [:tr {:style {:background (if sel? "#e6f4ff" (if doc? "#fff" "#fafbfd"))
                           :borderBottom "1px solid #f1f5f9"
                           :cursor (if doc? "pointer" "default")}
                   :on-click (when doc? #(do (set-selected-id! (:id row)) (set-preview-url! nil) (set-preview-err! nil)))}
              [:td {:style {:padding "6px 6px" :textAlign "center"}}
               (when doc?
                 [:input {:type "checkbox" :checked chk?
                          :onClick #(.stopPropagation %)
                          :onChange (fn [e]
                                      (let [on? (.. e -target -checked)]
                                        (set-checked-ids! (if on? (conj checked-ids (:id row)) (disj checked-ids (:id row))))))}])]
              [:td {:style {:padding (str "7px 8px 7px " (+ 8 indent) "px") :whiteSpace "nowrap" :overflow "hidden" :textOverflow "ellipsis" :maxWidth 340}}
               [:span {:style {:marginRight 6 :color (case (:kind row) :stage "#1677ff" :node "#0891b2" :folder "#d97706" "#52c41a")}}
                (case (:kind row) :stage "▸" :node "◈" :folder "▤" "●")]
               [:span {:style {:fontWeight (if doc? 400 600) :color (if sel? "#0958d9" "#1e293b")}}
                (if doc? (str (:code row) " · " (:title row)) (str (:title row) " (" (:count row) ")"))]]
              [:td {:style {:padding "6px 8px" :textAlign "center" :fontFamily "monospace" :fontSize 11.5}}
               (when doc? (str "v" (or (:revision row) 1)))]
              [:td {:style {:padding "6px 8px" :textAlign "center"}}
               (when doc?
                 [antd/tag {:color (get status-colors (:status row) "default") :style {:marginRight 0 :fontSize 11}}
                  (get status-labels (:status row) (:status row))])]
              [:td {:style {:padding "6px 8px" :textAlign "center"}}
               (when doc?
                 [antd/tag {:color (get class-colors (:classification row) "default") :style {:marginRight 0 :fontSize 11}}
                  (get class-labels (:classification row) (or (:classification row) "内部"))])]]))]]]]
     ;; 右栏: 文档详情检查器与在线预览
     [:div {:style {:border "1px solid #e2e8f0" :borderRadius 8 :background "#fff" :padding 14 :position "sticky" :top 12}}
      (if-not selected
        [:div {:style {:padding "40px 12px" :textAlign "center" :color "#94a3b8" :fontSize 13}}
         "点击左侧任意受控文档查看详情、在线预览或下载"]
        [:div {:style {:display "grid" :gap 12}}
         [:div {:style {:display "flex" :alignItems "flex-start" :justifyContent "space-between" :gap 8}}
          [:div
           [:div {:style {:fontWeight 700 :fontSize 15 :color "#0f172a"}} (:title selected)]
           [:div {:style {:fontSize 12 :color "#64748b" :fontFamily "monospace" :marginTop 2}}
            (str (:code selected) " · v" (or (:revision selected) 1))]]
          [antd/tag {:color (get status-colors (:status selected) "default")}
           (get status-labels (:status selected) (:status selected))]]
         [:div {:style {:display "grid" :gridTemplateColumns "1fr 1fr" :gap "8px 12px" :fontSize 12.5 :background "#f8fafc" :padding 10 :borderRadius 6}}
          [:div [:div {:style {:color "#64748b" :fontSize 11.5}} "密级"]
           [antd/tag {:color (get class-colors (:classification selected) "default") :style {:marginTop 2}}
            (get class-labels (:classification selected) "内部")]]
          [:div [:div {:style {:color "#64748b" :fontSize 11.5}} "分类 / 阶段"]
           [:div {:style {:fontWeight 500 :marginTop 2}} (str (or (:category selected) "通用") " · " (or (:stage selected) "未分阶段"))]]
          [:div [:div {:style {:color "#64748b" :fontSize 11.5}} "文件名"]
           [:div {:style {:fontFamily "monospace" :fontSize 11.5 :wordBreak "break-all" :marginTop 2}} (or (:filename selected) "文本记录")]]
          [:div [:div {:style {:color "#64748b" :fontSize 11.5}} "更新时间"]
           [:div {:style {:marginTop 2}} (or (:updated_at selected) (:created_at selected) "—")]]]
         [antd/space {:wrap true :size 8}
          [antd/button {:size "small" :type "primary" :on-click #(open-preview! selected)} "在线预览"]
          [antd/button {:size "small" :on-click #(download-one! selected)} "下载文件"]
          (when (and editable? on-revise)
            [antd/button {:size "small" :on-click #(on-revise selected)} "新版本"])
          (when (and editable? on-submit (= "draft" (:status selected)))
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
