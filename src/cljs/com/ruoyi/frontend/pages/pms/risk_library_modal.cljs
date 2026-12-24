(ns com.ruoyi.frontend.pages.pms.risk-library-modal
  "企业级典型风险分类库 2 栏勾选导入弹窗 (PPT P59)."
  (:require
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(defn risk-library-modal
  [{:keys [base project-version options on-close on-saved]}]
  (let [res (shared/use-resource "/risk-library" {} [])
        cats (get-in res [:data :categories] [])
        [active-cat set-active-cat!] (hooks/use-state "__all__")
        [selected-key set-selected-key!] (hooks/use-state nil)
        [owner-id set-owner-id!] (hooks/use-state (:currentUserId options))
        [due-date set-due-date!] (hooks/use-state "")
        [busy? set-busy!] (hooks/use-state false)
        [err set-err!] (hooks/use-state nil)
        all-items (get-in res [:data :items] [])
        shown (if (= active-cat "__all__")
                all-items
                (filterv #(= active-cat (:category %)) all-items))
        submit! (fn []
                  (cond
                    (nil? selected-key) (set-err! "请先勾选一条典型风险")
                    (nil? owner-id) (set-err! "请选择风险责任人")
                    :else
                    (do (set-busy! true)
                        (set-err! nil)
                        (shared/request! :post (str base "/risks/from-library")
                                         (cond-> {:version project-version
                                                  :template_key selected-key
                                                  :owner_id owner-id}
                                           (seq due-date) (assoc :due_date due-date))
                                         (fn [_]
                                           (set-busy! false)
                                           (antd/success! "已从典型风险库导入风险")
                                           (on-saved))
                                         (fn [msg]
                                           (set-busy! false)
                                           (set-err! msg))))))]
    [antd/modal {:title "从典型风险分类库选用"
                 :open true :centered true :width 860
                 :onCancel on-close :confirmLoading busy?
                 :okText "确认导入风险" :cancelText "取消"
                 :onOk submit! :destroyOnHidden true}
     (when err [shared/error-panel err nil])
     (cond
       (:error res) [shared/error-panel (:error res) (:refresh! res)]
       (and (:loading? res) (nil? (:data res))) [antd/spin]
       :else
       [:div {:style {:display "grid" :gridTemplateColumns "190px 1fr" :gap 14 :alignItems "start"}}
        ;; 左栏: 分类树
        [:div {:style {:border "1px solid #e2e8f0" :borderRadius 8 :padding 8 :background "#f8fafc" :display "grid" :gap 4}}
         [:div {:style {:padding "6px 10px" :borderRadius 6 :cursor "pointer" :fontSize 13
                        :background (if (= active-cat "__all__") "#e6f4ff" "transparent")
                        :color (if (= active-cat "__all__") "#0958d9" "#334155")
                        :fontWeight (if (= active-cat "__all__") 600 400)}
                :on-click #(set-active-cat! "__all__")}
          (str "全部分类 (" (count all-items) ")")]
         (for [c cats]
           ^{:key (:category c)}
           [:div {:style {:padding "6px 10px" :borderRadius 6 :cursor "pointer" :fontSize 12.5
                          :background (if (= active-cat (:category c)) "#e6f4ff" "transparent")
                          :color (if (= active-cat (:category c)) "#0958d9" "#334155")
                          :fontWeight (if (= active-cat (:category c)) 600 400)}
                  :on-click #(set-active-cat! (:category c))}
            (str (:label c) " (" (:count c) ")")])]
        ;; 右栏: 风险列表 + 责任人/期限
        [:div {:style {:display "grid" :gap 10}}
         [:div {:style {:border "1px solid #e2e8f0" :borderRadius 8 :maxHeight 300 :overflowY "auto"}}
          [:table {:style {:width "100%" :borderCollapse "collapse" :fontSize 12.5}}
           [:thead {:style {:position "sticky" :top 0 :background "#f1f5f9" :borderBottom "1px solid #cbd5e1"}}
            [:tr
             [:th {:style {:padding "7px 8px" :width 34}}]
             [:th {:style {:padding "7px 8px" :textAlign "left"}} "风险名称 / 应对措施"]
             [:th {:style {:padding "7px 8px" :width 80 :textAlign "center"}} "评分"]
             [:th {:style {:padding "7px 8px" :width 76 :textAlign "center"}} "阶段"]]]
           [:tbody
            (for [item shown
                  :let [sel? (= selected-key (:key item))]]
              ^{:key (:key item)}
              [:tr {:style {:borderBottom "1px solid #f1f5f9" :cursor "pointer"
                            :background (if sel? "#e6f4ff" "#fff")}
                    :on-click #(set-selected-key! (:key item))}
               [:td {:style {:padding "7px 8px" :textAlign "center"}}
                [:input {:type "radio" :checked sel? :onChange #(set-selected-key! (:key item))}]]
               [:td {:style {:padding "7px 8px"}}
                [:div {:style {:fontWeight 600 :color "#0f172a"}} (:title item)]
                [:div {:style {:fontSize 11.5 :color "#64748b" :marginTop 2}} (:mitigation item)]]
               [:td {:style {:padding "7px 8px" :textAlign "center"}}
                [antd/tag {:color (cond (>= (:score item) 16) "red" (>= (:score item) 9) "orange" :else "blue")
                           :style {:marginRight 0}}
                 (str (:score item))]]
               [:td {:style {:padding "7px 8px" :textAlign "center" :color "#475569"}} (:stage item)]])]]]
         [:div {:style {:display "grid" :gridTemplateColumns "1fr 1fr" :gap 12}}
          [:div
           [:div {:style {:fontSize 12 :color "#475569" :marginBottom 4}} "风险责任人"]
           [antd/select {:value owner-id :style {:width "100%"} :showSearch true :optionFilterProp "label"
                         :onChange set-owner-id!
                         :options (mapv (fn [u] {:value (:user_id u) :label (or (:nick_name u) (:user_name u))})
                                        (:users options))}]]
          [:div
           [:div {:style {:fontSize 12 :color "#475569" :marginBottom 4}} "复评/到期日期（选填）"]
           [antd/input {:type "date" :value due-date :onChange #(set-due-date! (.. % -target -value))}]]]]])]))
