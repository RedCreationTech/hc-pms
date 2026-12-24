(ns com.ruoyi.frontend.pages.pms.team-modal
  "团队设置双栏按角色分组管理弹窗 (PPT P18): 左侧全部成员+角色筛选+生命周期计数, 右侧添加人员+搜索+成员表."
  (:require
    ["@ant-design/icons" :refer [DeleteOutlined PlusOutlined SearchOutlined TeamOutlined]]
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.pms.form :as project-form]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [com.ruoyi.frontend.pages.pms.widgets :as w]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def ^:private base-roles
  [["manager" "项目经理" "blue"]
   ["editor" "协作成员" "cyan"]
   ["viewer" "只读成员" "default"]])


(def ^:private role-meta
  (into {} (map (fn [[k label color]] [k {:label label :color color}]) base-roles)))


(def ^:private avatar-palette
  ["#1677ff" "#13c2c2" "#52c41a" "#722ed1" "#fa8c16" "#eb2f96"])


(defn- avatar-color
  [name-str]
  (let [s (str (or name-str "U"))
        h (reduce #(+ (* 31 %1) (.charCodeAt (str %2) 0)) 0 s)]
    (nth avatar-palette (mod (Math/abs h) (count avatar-palette)))))


(defn- lifecycle-tag
  [member]
  (let [state (:lifecycle-state member)
        ends (:ends_on member)
        days (:days-left member)]
    (case state
      "expired" [antd/tag {:color "red" :style {:marginRight 0 :fontSize 11.5}} (str "已过期 " (or ends ""))]
      "expiring-soon" [antd/tag {:color "gold" :style {:marginRight 0 :fontSize 11.5}}
                       (str "即将到期" (when (some? days) (str " 剩" days "天")))]
      "active" [antd/tag {:color "green" :style {:marginRight 0 :fontSize 11.5}} (str "有效至 " (or ends ""))]
      "open-ended" [antd/tag {:color "default" :style {:marginRight 0 :fontSize 11.5}} "长期有效"]
      [:span {:style {:color "#94a3b8" :fontSize 12}} "—"])))


(defn- add-member-modal
  "新增或更新项目成员 (注意 POST /members 白名单仅含 user_id/role/ends_on, 不含 version)."
  [project options on-close on-saved]
  (let [[form] (antd/form-use-form)
        {:keys [busy? error run!]} (shared/use-action on-saved)]
    [antd/modal {:title "添加项目人员" :open true :centered true :width 480
                 :onCancel on-close :onOk #(.submit form)
                 :okText "保存成员" :cancelText "取消"
                 :confirmLoading busy? :destroyOnHidden true}
     (when error [shared/error-panel error nil])
     [:p {:style {:color "#64748b" :fontSize 12.5 :marginTop 0}}
      "选择已有成员可更新其项目角色；项目经理由基本信息统一维护。"]
     [antd/form {:form form :layout "vertical" :disabled busy? :initialValues {:role "editor"}
                 :onFinish (fn [values]
                             (let [raw (js->clj values :keywordize-keys true)
                                   payload (cond-> (select-keys raw [:user_id :role :ends_on])
                                             (str/blank? (str (or (:ends_on raw) ""))) (dissoc :ends_on))]
                               (run! :post (str "/projects/" (:project_id project) "/members")
                                     payload "项目成员已更新")))}
      [antd/form-item {:name "user_id" :label "成员" :rules [{:required true :message "请选择成员"}]}
       [antd/select {:showSearch true :optionFilterProp "label" :placeholder "搜索组织成员"
                     :options (project-form/user-options (:users options))}]]
      [antd/form-item {:name "role" :label "项目角色" :rules [{:required true}]}
       [antd/select {:options [{:value "editor" :label "协作成员"}
                               {:value "viewer" :label "只读成员"}]}]]
      [antd/form-item {:name "ends_on" :label "委派到期日"
                       :extra "留空表示长期有效；填写后到期成员在台账中自动标记为已过期。"}
       [antd/input {:type "date"}]]]]))


(defn- role-nav-item
  [{:keys [active? label count color on-click]}]
  [:div {:role "button"
         :tabIndex 0
         :onClick on-click
         :onKeyDown (fn [e] (when (contains? #{"Enter" " "} (.-key e)) (.preventDefault e) (on-click)))
         :style {:display "flex" :alignItems "center" :justifyContent "space-between"
                 :padding "7px 10px" :borderRadius 6 :cursor "pointer"
                 :fontSize 13 :transition "background 0.15s"
                 :background (if active? "#e6f4ff" "transparent")
                 :color (if active? "#0958d9" "#334155")
                 :fontWeight (if active? 600 400)}}
   [:span {:style {:display "inline-flex" :alignItems "center" :gap 6 :minWidth 0
                   :overflow "hidden" :textOverflow "ellipsis" :whiteSpace "nowrap"}}
    (when color
      [:span {:style {:width 7 :height 7 :borderRadius "50%" :flexShrink 0
                      :background (case color "blue" "#1677ff" "cyan" "#13c2c2" "#94a3b8")}}])
    label]
   [:span {:style {:fontSize 12 :fontVariantNumeric "tabular-nums"
                   :padding "0 6px" :borderRadius 10
                   :background (if active? "#bae0ff" "#eef2f6")
                   :color (if active? "#0958d9" "#64748b")}}
    count]])


(defn team-settings-modal
  "双栏团队设置弹窗: 左侧按角色分组筛选与生命周期概览, 右侧人员检索与增删."
  [{:keys [project members-data options editable? on-close on-change]}]
  (let [can-edit? (and (shared/use-permission "pms:member:edit") editable?)
        rows (vec (or (:rows members-data) []))
        lc (:lifecycle members-data)
        lc-counts (:counts lc)
        revoked (vec (or (:revoked members-data) []))
        users-by-id (into {} (map (juxt :user_id identity) (or (:users options) [])))
        [selected-role set-selected-role!] (hooks/use-state "all")
        [role-query set-role-query!] (hooks/use-state "")
        [member-query set-member-query!] (hooks/use-state "")
        [adding? set-adding!] (hooks/use-state false)
        [removing set-removing!] (hooks/use-state nil)
        extra-roles (->> (map :role rows)
                         distinct
                         (remove #(contains? role-meta %))
                         (mapv (fn [r] [r r "default"])))
        all-roles (into base-roles extra-roles)
        counts-by-role (frequencies (map :role rows))
        rql (str/lower-case (str/trim (or role-query "")))
        visible-roles (filterv (fn [[rk label]]
                                 (or (str/blank? rql)
                                     (str/includes? (str/lower-case (str label " " rk)) rql)))
                               all-roles)
        mql (str/lower-case (str/trim (or member-query "")))
        filtered-rows (filterv (fn [m]
                                 (let [u (get users-by-id (:user_id m))
                                       hay (str/lower-case
                                             (str (or (:nick_name m) "") " "
                                                  (or (:user_name m) "") " "
                                                  (or (:email m) (:email u) "") " "
                                                  (or (:phonenumber m) (:phonenumber u) "")))]
                                   (and (or (= "all" selected-role) (= selected-role (:role m)))
                                        (or (str/blank? mql) (str/includes? hay mql)))))
                               rows)
        table-data (mapv (fn [m]
                           (let [u (get users-by-id (:user_id m))
                                 dname (or (:nick_name m) (:user_name m) (str (:user_id m)))]
                             (assoc m
                                    :display_name dname
                                    :contact_phone (or (:phonenumber m) (:phonenumber u) "")
                                    :contact_email (or (:email m) (:email u) ""))))
                         filtered-rows)
        columns (cond->
                  [{:title "成员" :dataIndex "display_name" :width 180
                    :render (fn [v row]
                              (let [uname (aget row "user_name")
                                    nm (str (or v uname "?"))
                                    ch (subs nm 0 (min 1 (count nm)))]
                                (r/as-element
                                  [:div {:style {:display "flex" :alignItems "center" :gap 8}}
                                   [:span {:style {:width 26 :height 26 :borderRadius "50%" :flexShrink 0
                                                   :background (avatar-color nm) :color "#fff"
                                                   :display "inline-flex" :alignItems "center" :justifyContent "center"
                                                   :fontSize 12 :fontWeight 600}} ch]
                                   [:div {:style {:minWidth 0 :lineHeight 1.25}}
                                    [:div {:style {:fontWeight 500 :color "#0f172a" :overflow "hidden"
                                                   :textOverflow "ellipsis" :whiteSpace "nowrap"}} nm]
                                    (when (and (seq uname) (not= uname nm))
                                      [:div {:style {:fontSize 11 :color "#64748b"}} uname])]])))}
                   {:title "联系方式" :dataIndex "contact_phone" :width 100
                    :render (fn [v] (r/as-element [:span {:style {:fontSize 12 :color (if (seq v) "#334155" "#94a3b8")}}
                                                   (if (seq v) v "—")]))}
                   {:title "邮箱" :dataIndex "contact_email" :width 135 :ellipsis true
                    :render (fn [v] (r/as-element [:span {:style {:fontSize 12 :color (if (seq v) "#334155" "#94a3b8")}}
                                                   (if (seq v) v "—")]))}
                   {:title "项目角色" :dataIndex "role" :width 92 :align "center"
                    :render (fn [v]
                              (let [{:keys [label color]} (get role-meta v {:label v :color "default"})]
                                (r/as-element [antd/tag {:color color :style {:marginRight 0 :fontSize 11.5}} label])))}
                   {:title "委派有效期" :dataIndex "lifecycle-state" :width 110 :align "center"
                    :render (fn [_ row]
                              (r/as-element [lifecycle-tag (js->clj row :keywordize-keys true)]))}]
                  can-edit?
                  (conj {:title "操作" :key "actions" :width 68 :align "center"
                         :render (fn [_ row]
                                   (let [role (aget row "role")
                                         m (js->clj row :keywordize-keys true)]
                                     (r/as-element
                                       (if (= "manager" role)
                                         [:span {:style {:fontSize 11 :color "#94a3b8"}} "主责"]
                                         [antd/button {:type "link" :danger true :size "small"
                                                       :style {:padding 0}
                                                       :title "移除该成员"
                                                       :icon (r/as-element [:> DeleteOutlined])
                                                       :on-click #(set-removing! m)}
                                          "移除"]))))}))]
    [antd/modal {:title (r/as-element
                          [:div {:style {:display "flex" :alignItems "center" :gap 8}}
                           [:> TeamOutlined {:style {:color "#1677ff"}}]
                           [:span {:style {:fontWeight 650}} "团队设置"]
                           (when (seq (:project_no project))
                             [antd/tag {:style {:marginRight 0 :fontFamily "monospace" :fontSize 11}}
                              (:project_no project)])])
                 :open true :centered true :width 1080 :footer nil
                 :onCancel on-close :destroyOnHidden true
                 :styles {:body {:padding "12px 0 0"}}}
     [:div {:style {:display "grid" :gridTemplateColumns "228px minmax(0, 1fr)"
                    :minHeight 460 :border "1px solid #e2e8f0" :borderRadius 8 :overflow "hidden"}}
      ;; 左栏: 全部成员 + 角色分组列表 + 生命周期摘要
      [:div {:style {:background "#fafbfd" :borderRight "1px solid #e2e8f0"
                     :padding 12 :display "flex" :flexDirection "column" :gap 10}}
       [role-nav-item {:active? (= "all" selected-role)
                       :label "全部成员"
                       :count (count rows)
                       :on-click #(set-selected-role! "all")}]
       [:div {:style {:fontSize 11.5 :fontWeight 600 :color "#64748b" :padding "4px 4px 0"
                      :borderTop "1px solid #eef2f6"}}
        "角色列表"]
       [antd/input {:size "small" :allowClear true :placeholder "搜索角色"
                    :prefix (r/as-element [:> SearchOutlined {:style {:color "#94a3b8"}}])
                    :value role-query
                    :onChange #(set-role-query! (.. % -target -value))}]
       [:div {:style {:display "flex" :flexDirection "column" :gap 2 :flex 1 :overflowY "auto"}}
        (if (empty? visible-roles)
          [:div {:style {:fontSize 12 :color "#94a3b8" :padding "12px 8px" :textAlign "center"}} "无匹配角色"]
          (for [[rk label color] visible-roles]
            ^{:key rk}
            [role-nav-item {:active? (= rk selected-role)
                            :label label
                            :color color
                            :count (get counts-by-role rk 0)
                            :on-click #(set-selected-role! rk)}]))]
       [:div {:style {:borderTop "1px solid #eef2f6" :paddingTop 10
                      :display "flex" :flexWrap "wrap" :gap 5}}
        (when lc-counts
          [:<>
           [antd/tag {:color "green" :style {:marginRight 0 :fontSize 11}} (str "有效 " (or (:active lc-counts) 0))]
           [antd/tag {:color "default" :style {:marginRight 0 :fontSize 11}} (str "长期 " (or (:open-ended lc-counts) 0))]
           (when (pos? (or (:expiring-soon lc-counts) 0))
             [antd/tag {:color "gold" :style {:marginRight 0 :fontSize 11}} (str "即将到期 " (:expiring-soon lc-counts))])
           (when (pos? (or (:expired lc-counts) 0))
             [antd/tag {:color "red" :style {:marginRight 0 :fontSize 11}} (str "已过期 " (:expired lc-counts))])])
        (when (pos? (count revoked))
          [antd/tag {:color "red" :style {:marginRight 0 :fontSize 11}} (str "已撤销 " (count revoked))])]]
      ;; 右栏: 添加人员 + 关键字检索 + 成员表
      [:div {:style {:padding 14 :minWidth 0 :background "#fff"
                     :display "flex" :flexDirection "column" :gap 12}}
       [:div {:style {:display "flex" :alignItems "center" :gap 8 :flexWrap "wrap"}}
        (when can-edit?
          [antd/button {:type "primary" :size "small"
                        :icon (r/as-element [:> PlusOutlined])
                        :on-click #(set-adding! true)}
           "添加人员"])
        [antd/input {:size "small" :allowClear true :placeholder "搜索姓名 / 账号 / 邮箱"
                     :prefix (r/as-element [:> SearchOutlined {:style {:color "#94a3b8"}}])
                     :value member-query
                     :onChange #(set-member-query! (.. % -target -value))
                     :style {:width 230}}]
        [:div {:style {:flex 1}}]
        [antd/tag {:color "blue" :style {:marginRight 0 :fontSize 11.5}}
         (str "当前显示 " (count table-data) " / " (count rows) " 人")]]
       [:div {:style {:flex 1 :minWidth 0}}
        (if (empty? table-data)
          [shared/empty-state (if (empty? rows) "暂无项目成员" "当前筛选条件下无成员") nil]
          [antd/table {:rowKey "user_id" :size "small"
                       :pagination {:pageSize 8 :hideOnSinglePage true}
                       :scroll {:x 685}
                       :dataSource (clj->js table-data)
                       :columns (clj->js columns)}])]
       (when-not can-edit?
         [:div {:style {:fontSize 12 :color "#94a3b8"}}
          "当前为只读视图（需具备 pms:member:edit 权限且项目未结束/暂停方可调整成员）。"])]]
     (when adding?
       [add-member-modal project options #(set-adding! false)
        (fn [_] (set-adding! false) (on-change))])
     (when removing
       [w/mutation-dialog
        {:title "移除项目成员"
         :description "移除后该成员立即失去此项目的访问资格。"
         :path (str "/projects/" (:project_id project) "/members/" (:user_id removing))
         :method :delete
         :fields []
         :project {:version (:version project)}
         :on-close #(set-removing! nil)
         :on-saved (fn [_] (set-removing! nil) (on-change))}])]))
