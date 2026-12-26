(ns com.ruoyi.frontend.pages.pms.finance
  "项目四算 (概算/预算/核算/决算), 费用来源归集, 工时分摊与承诺预算控制工作台."
  (:require
    [clojure.string :as str]
    [com.ruoyi.frontend.antd :as antd]
    [com.ruoyi.frontend.pages.pms.approval :as approval]
    [com.ruoyi.frontend.pages.pms.finance-matrix :as fm]
    [com.ruoyi.frontend.pages.pms.governance-forms :as forms]
    [com.ruoyi.frontend.pages.pms.shared :as shared]
    [com.ruoyi.frontend.pages.pms.transition-import-modal :as transition-modal]
    [com.ruoyi.frontend.pages.pms.widgets :as w]
    [reagent.core :as r]
    [reagent.hooks :as hooks]))


(def kinds
  [{:value "estimate" :label "概算" :sub "售前/立项测算底线" :step "01"}
   {:value "budget" :label "预算" :sub "执行期成本红线" :step "02"}
   {:value "actual" :label "核算" :sub "ERP/工时/汇联易动态归集" :step "03"}
   {:value "settlement" :label "决算" :sub "结项复盘真实毛利" :step "04"}])


(def kind-label-map {"estimate" "概算" "budget" "预算" "actual" "核算" "settlement" "决算"})
(def kind-color-map {"estimate" "default" "budget" "blue" "actual" "cyan" "settlement" "purple"})


(def categories
  [{:value "material" :label "材料"} {:value "labor" :label "人工"}
   {:value "manufacturing" :label "制造"} {:value "travel" :label "差旅"}
   {:value "other" :label "其他"} {:value "change_loss" :label "变更损失"}])


(def category-labels
  {"material" "材料" "labor" "人工" "manufacturing" "制造"
   "travel" "差旅/现场" "other" "外协/其他" "change_loss" "变更损失"})


(def commitment-kinds
  [{:value "contract" :label "合同"} {:value "purchase" :label "采购"}
   {:value "labor" :label "人工"} {:value "other" :label "其他"}])


(def currencies ["CNY" "USD" "EUR" "GBP" "HKD"])
(def budget-baselines [{:value "estimate" :label "概算"} {:value "budget" :label "预算"}])


(def budget-action-options
  [{:value "warn" :label "提醒"} {:value "require_approval" :label "需上级审批"}
   {:value "block" :label "阻断"}])


(defn- parse-num
  [v]
  (let [n (js/parseFloat (str (or v "0")))]
    (if (js/Number.isFinite n) n 0)))


(defn- fmt-cny
  "千分位货币格式化 (如 ¥4,620,000.00)."
  ([v] (fmt-cny v "CNY"))
  ([v cur]
   (if (or (nil? v) (= "" v))
     "—"
     (let [n (parse-num v)
           sym (case cur "USD" "$" "EUR" "€" "GBP" "£" "HKD" "HK$" "¥")]
       (str sym (.toLocaleString n "zh-CN" #js {:minimumFractionDigits 2 :maximumFractionDigits 2}))))))


(defn- fmt-pct
  [num denom]
  (let [d (parse-num denom)]
    (when (pos? d)
      (.toFixed (* 100.0 (/ (parse-num num) d)) 1))))


(defn- latest-version
  "取指定口径最新版本: 优先最新已批准版本, 若无则返回最新草稿/待审版本."
  [versions kind]
  (let [same (filter #(= kind (:kind %)) (or versions []))
        approved (->> same (filter #(= "approved" (:status %))) (sort-by :version_no >) first)
        active (->> same (remove #(= "cancelled" (:status %))) (sort-by :version_no >) first)]
    (or approved active)))


(defn- classify-entry-source
  "按单据引用或摘要识别费用业务来源."
  [entry]
  (let [ref (str/upper-case (str (or (:source_ref entry) "")))
        lbl (str (or (:label entry) ""))]
    (cond
      (or (str/starts-with? ref "HLY")
          (str/starts-with? ref "OA")
          (str/includes? lbl "[汇联易]")
          (str/includes? lbl "[OA]"))
      {:key "oa_hly" :label "OA / 汇联易报销" :short "汇联易/OA" :color "cyan"}

      (or (str/starts-with? ref "ERP-PO")
          (str/includes? lbl "[ERP采购]")
          (and (= "material" (:category entry)) (str/includes? ref "ERP")))
      {:key "erp_po" :label "ERP 采购/物料" :short "ERP采购" :color "blue"}

      (or (str/starts-with? ref "ERP-WO")
          (str/starts-with? ref "HR-TIME")
          (str/starts-with? ref "ALLOCATION:")
          (str/includes? lbl "[ERP工单]")
          (str/includes? lbl "[工时核算]"))
      {:key "erp_mfg" :label "ERP 制造/工时" :short "制造/工时" :color "purple"}

      :else
      {:key "manual" :label "手工/其他补录" :short "手工补录" :color "default"})))


(defn- cost-dialog
  "新建固定期间与币种的独立成本版本."
  [base options]
  {:title "新建成本版本" :path (str base "/cost-versions") :initial {:kind "budget" :currency "CNY" :revenue "0.00"}
   :fields [{:key :name :label "成本版本名称" :required? true}
            {:key :kind :label "成本阶段" :type :select :options kinds :required? true}
            {:key :period :label "核算期间" :required? true :hint "YYYY-MM,例如2026-09"}
            {:key :currency :label "币种" :type :select :options (mapv #(hash-map :value % :label %) currencies) :required? true}
            {:key :revenue :label "收入金额" :required? true :hint "精确到小数点后两位,同版本禁止混币."}
            (forms/reviewer-field options)]})


(defn- time-dialog
  "提交绑定真实WBS任务的实际工时单."
  [base planning options]
  {:title "提交实际工时" :path (str base "/time-entries") :initial {:hours "8.00"}
   :fields [{:key :task_id :label "WBS任务" :type :select :required? true :options (w/options (:tasks planning) :task_id :name)}
            {:key :work_date :label "工作日期" :type :date :required? true}
            {:key :hours :label "实际工时" :required? true :hint "以小时填写,最多两位小数."}
            {:key :note :label "工作内容" :type :textarea :required? true}
            (forms/reviewer-field options)]})


(defn- cost-entry-dialog
  "为草稿成本版本添加可追溯条目."
  [base cost]
  {:title "添加成本条目" :path (str base "/cost-versions/" (:id cost) "/entries") :initial {:category "material"}
   :description (str (:name cost) " / " (:currency cost))
   :fields [{:key :category :label "成本类别" :type :select :options categories :required? true}
            {:key :label :label "条目名称" :required? true}
            {:key :amount :label "金额" :required? true :hint "精确到小数点后两位."}
            {:key :source_ref :label "来源单据引用" :required? true}]})


(defn- allocation-dialog
  "按已批准实际工时进行可重放的精确分摊."
  [base cost]
  {:title "按批准工时分摊" :path (str base "/cost-versions/" (:id cost) "/allocate")
   :description "仅使用指定期间内已批准的工时.没有可分摊工时时服务端拒绝操作.同一业务批次标识不会重复记账."
   :fields [{:key :label :label "分摊事项" :required? true}
            {:key :amount :label "待分摊金额" :required? true}
            {:key :from_date :label "期间开始" :type :date :required? true}
            {:key :to_date :label "期间结束" :type :date :required? true}
            {:key :idempotency_key :label "业务批次编号" :required? true :hint "同一批次重试请保持编号不变."}]})


(defn- review-dialog
  "成本和工时审批均保留独立意见."
  [path decision title]
  {:title title :path path :transform #(assoc % :decision decision)
   :fields [{:key :reason :label "审批意见" :type :textarea :required? true}]})


(defn- commitment-dialog
  "H12 登记承诺草稿, 支持本位币种和汇率折算; H13c 可指定会计期间."
  [base options]
  {:title "登记承诺" :path (str base "/commitments") :initial {:kind "purchase" :currency "CNY" :base_currency "CNY" :exchange_rate "1"}
   :transform #(if (empty? (str/trim (or (:period %) ""))) (dissoc % :period) (update % :period str/trim))
   :description "承诺=已下达但尚未验收/结算的义务. 外币需填写折算汇率, 本位金额=总额×汇率, 保留两位小数. 会计期间留空默认当前月."
   :fields [{:key :code :label "承诺编号" :required? true :hint "同一项目内不可重复"}
            {:key :period :label "会计期间" :hint "YYYY-MM, 留空默认当前月; 已封账期间不可登记"}
            {:key :kind :label "承诺类别" :type :select :options commitment-kinds :required? true}
            {:key :supplier :label "供应商/承包方" :required? true}
            {:key :currency :label "结算币种" :type :select :options (mapv #(hash-map :value % :label %) currencies) :required? true}
            {:key :gross :label "结算总额" :required? true :hint "精确到小数点后两位."}
            {:key :base_currency :label "本位币种" :type :select :options (mapv #(hash-map :value % :label %) currencies) :required? true}
            {:key :exchange_rate :label "折算汇率" :required? true :hint "结算币种→本位币种, 例如 7.1234"}
            {:key :description :label "备注" :type :textarea}
            (forms/reviewer-field options)]})


(defn- commitment-edit-dialog
  "H12 草稿可修改, 提交后禁止; H13c 可调整会计期间."
  [base options commitment]
  {:title "修改承诺草稿" :method :put :path (str base "/commitments/" (:id commitment))
   :initial (select-keys commitment [:period :kind :supplier :currency :gross :base_currency :exchange_rate :description])
   :transform #(if (empty? (str/trim (or (:period %) ""))) (dissoc % :period) (update % :period str/trim))
   :fields [{:key :period :label "会计期间" :hint "YYYY-MM; 留空保持原期间, 原期间或新期间已封账均不可变更"}
            {:key :kind :label "承诺类别" :type :select :options commitment-kinds :required? true}
            {:key :supplier :label "供应商/承包方" :required? true}
            {:key :currency :label "结算币种" :type :select :options (mapv #(hash-map :value % :label %) currencies) :required? true}
            {:key :gross :label "结算总额" :required? true}
            {:key :base_currency :label "本位币种" :type :select :options (mapv #(hash-map :value % :label %) currencies) :required? true}
            {:key :exchange_rate :label "折算汇率" :required? true}
            {:key :description :label "备注" :type :textarea}
            (forms/reviewer-field options)]})


(defn- commitment-submit-dialog
  "H12 提交承诺触发预算占用评估; 常规提交不携带 override_block."
  [base commitment]
  {:title "提交承诺" :path (str base "/commitments/" (:id commitment) "/submit")
   :description (str "将按所选基线评估预算占用率. 上次评估: " (or (:control_note commitment) "首次提交"))
   :initial {:baseline "budget"}
   :fields [{:key :baseline :label "评估基线" :type :select :options budget-baselines :required? true}
            {:key :reason :label "备注" :type :textarea}]})


(defn- commitment-override-dialog
  "H12 阻断时携带 override_block=true 强制放行, 记录审批理由."
  [base commitment]
  {:title "强制放行提交" :path (str base "/commitments/" (:id commitment) "/submit")
   :description "预算占用已触发阻断规则. 强制放行会写入审计, 请说明理由并确认权限."
   :initial {:baseline "budget"}
   :transform #(assoc % :override_block true)
   :fields [{:key :baseline :label "评估基线" :type :select :options budget-baselines :required? true}
            {:key :reason :label "放行理由" :type :textarea :required? true}]})


(defn- commitment-release-dialog
  "H12 已批准承诺可按剩余转实付."
  [base commitment]
  {:title "转实付" :path (str base "/commitments/" (:id commitment) "/release")
   :description (str "剩余可释放: " (or (:remaining commitment) "0.00") ", 全额释放后自动进入已释放状态.")
   :fields [{:key :amount :label "本次释放金额" :required? true :hint "本位币种口径, 精确到小数点后两位."}]})


(defn- commitment-cancel-dialog
  "H12 只有草稿或被驳回可取消."
  [base commitment]
  {:title "取消承诺" :path (str base "/commitments/" (:id commitment) "/cancel")
   :description "已批准或已释放的承诺不允许直接取消."
   :fields [{:key :reason :label "取消原因" :type :textarea :required? true}]})


(defn- commitment-review-dialog
  "H12 独立审批承诺."
  [base commitment decision]
  {:title (if (= decision "approved") "批准承诺" "驳回承诺")
   :path (str base "/commitments/" (:id commitment) "/review")
   :transform #(assoc % :decision decision)
   :fields [{:key :reason :label (if (= decision "rejected") "驳回原因" "审批意见") :type :textarea :required? (= decision "rejected")}]})


(defn- budget-rule-dialog
  "H12 新增项目层预算控制规则."
  [base]
  {:title "新增项目预算控制规则" :path (str base "/budget-rules")
   :initial {:baseline "budget" :action "warn" :threshold_pct 90}
   :description "项目层规则只影响本项目; 阈值=预算占用率百分比, 达到即触发. 触发阻断时提交需要显式强制放行."
   :transform #(assoc % :enabled true :project_scoped true)
   :fields [{:key :baseline :label "评估基线" :type :select :options budget-baselines :required? true}
            {:key :threshold_pct :label "阈值(%)" :type :number :min 5 :max 500 :required? true}
            {:key :action :label "动作" :type :select :options budget-action-options :required? true}
            {:key :note :label "备注" :type :textarea :required? true}]})


(defn- budget-rule-disable-dialog
  "H12 停用预算控制规则, 保留历史."
  [base rule]
  {:title "停用规则" :path (str base "/budget-rules/" (:id rule) "/disable")
   :description (str "基线=" (:baseline rule) ", 阈值=" (:threshold_pct rule) "%, 动作=" (:action rule))
   :fields [{:key :reason :label "停用原因" :type :textarea :required? true}]})


(defn- reviewer?
  "限定指定审批人与提交人分离."
  [options record]
  (and (= (:currentUserId options) (:reviewer_id record))
       (not= (:currentUserId options) (or (:submitted_by record) (:user_id record)))))


(defn- lifecycle-flow-strip
  "顶部四算闭环引导条: 让非财务角色 3 秒看懂概算->预算->核算->决算流转."
  []
  [:div {:style {:display "flex" :alignItems "center" :gap 8 :flexWrap "wrap"
                 :padding "10px 14px" :marginBottom 14 :borderRadius 8
                 :background "linear-gradient(90deg, #f8fafc 0%, #eff6ff 100%)"
                 :border "1px solid #e2e8f0" :fontSize 12 :color "#334155"}}
   [:strong {:style {:color "#1e3a8a" :marginRight 4}} "四算闭环口径："]
   [:span "① 售前概算（中标底线）"]
   [:span {:style {:color "#94a3b8"}} "→"]
   [:span "② 目标预算（成本红线）"]
   [:span {:style {:color "#94a3b8"}} "→"]
   [:span "③ 动态核算（ERP采购/制造 + 审批工时 + OA/汇联易报销归集）"]
   [:span {:style {:color "#94a3b8"}} "→"]
   [:span "④ 结项决算（真实毛利复盘）"]])


(defn- summary-cards
  "升级版四算阶段卡: 分别取最新已批准或当前归集中草稿, 消除满屏 — 的困惑."
  [model]
  (let [versions (or (:cost_versions model) [])
        budget-v (latest-version versions "budget")
        budget-tot (when budget-v (parse-num (:total budget-v)))
        status-meta (fn [v]
                      (cond
                        (nil? v) {:text "待编制" :color "default"}
                        (= "approved" (:status v)) {:text (str "已批准 v" (:version_no v)) :color "green"}
                        (= "submitted" (:status v)) {:text "审批中" :color "blue"}
                        (= "actual" (:kind v)) {:text "当期归集中 (草稿)" :color "orange"}
                        :else {:text (str "草稿 v" (:version_no v)) :color "default"}))]
    [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(225px, 1fr))" :gap 12 :marginBottom 16}}
     (for [{:keys [value label sub step]} kinds
           :let [v (latest-version versions value)
                 sm (status-meta v)
                 cur (or (:currency v) "CNY")
                 rev (when v (parse-num (:revenue v)))
                 cost (when v (parse-num (:total v)))
                 margin (when v (- rev cost))
                 margin-pct (when (and v (pos? rev)) (fmt-pct margin rev))
                 exec-pct (when (and (= "actual" value) v budget-tot (pos? budget-tot))
                            (fmt-pct cost budget-tot))
                 accent (case value "estimate" "#64748b" "budget" "#1677ff" "actual" "#0891b2" "settlement" "#722ed1")]]
       ^{:key value}
       [:div {:style {:border "1px solid #e2e8f0" :borderTop (str "3px solid " accent)
                      :borderRadius 8 :padding "14px 16px" :background "#fff" :minWidth 0}}
        [:div {:style {:display "flex" :justifyContent "space-between" :alignItems "center" :gap 6}}
         [:span {:style {:fontSize 13 :fontWeight 650 :color "#0f172a"}}
          (str step " · " label)]
         [antd/tag {:color (:color sm) :style {:marginRight 0 :fontSize 10.5 :lineHeight "17px"}} (:text sm)]]
        [:div {:style {:fontSize 11 :color "#64748b" :marginTop 2}} sub]
        [:div {:style {:fontSize 22 :fontWeight 700 :margin "10px 0 6px" :color (if v "#0f172a" "#94a3b8")
                       :fontVariantNumeric "tabular-nums"}}
         (if v (fmt-cny (:total v) cur) "暂未编制")]
        (if v
          [:div {:style {:display "grid" :gap 3 :fontSize 11.5 :color "#475569"}}
           [:div (str "合同收入：" (fmt-cny (:revenue v) cur))]
           [:div {:style {:display "flex" :justifyContent "space-between" :gap 6 :flexWrap "wrap"}}
            [:span (str "毛利：" (fmt-cny margin cur)
                        (when margin-pct (str " (" margin-pct "%)")))]
            (when exec-pct
              [:span {:style {:color "#0891b2" :fontWeight 600}} (str "占预算 " exec-pct "%")])]]
          [:div {:style {:fontSize 11.5 :color "#94a3b8"}}
           (if (= value "settlement") "结项前根据最终核算定稿生成" "可在下方台账新建版本")])])]))


(defn- finance-executive-board
  "双卡总览看板: 左卡『目标预算 vs 动态核算（按科目）』, 右卡『动态核算费用来源拆解』."
  [{:keys [model can-import-expense? open-import!]}]
  (let [versions (or (:cost_versions model) [])
        budget-v (latest-version versions "budget")
        actual-v (latest-version versions "actual")
        cur (or (:currency actual-v) (:currency budget-v) "CNY")
        sum-cat (fn [v cat]
                  (reduce + 0 (map #(parse-num (:amount %))
                                   (filter #(= cat (:category %)) (:entries v)))))
        bud-total (when budget-v (parse-num (:total budget-v)))
        act-total (when actual-v (parse-num (:total actual-v)))
        overall-pct (when (and bud-total (pos? bud-total) act-total)
                      (min 100 (Math/round (* 100.0 (/ act-total bud-total)))))
        cat-rows (for [{:keys [value label]} categories
                       :let [b (if budget-v (sum-cat budget-v value) 0)
                             a (if actual-v (sum-cat actual-v value) 0)]
                       :when (or (pos? b) (pos? a))]
                   {:key value :label label :bud b :act a
                    :pct (if (pos? b) (Math/round (* 100.0 (/ a b))) (if (pos? a) 100 0))})
        src-groups (reduce (fn [acc e]
                             (let [s (classify-entry-source e)
                                   k (:key s)]
                               (-> acc
                                   (update-in [k :meta] #(or % s))
                                   (update-in [k :count] (fnil inc 0))
                                   (update-in [k :amount] (fnil + 0) (parse-num (:amount e))))))
                           {} (or (:entries actual-v) []))
        ordered-src (for [k ["erp_po" "erp_mfg" "oa_hly" "manual"]
                          :let [g (get src-groups k)]
                          :when g]
                      g)
        total-act (max 0 (or act-total 0))]
    [:div {:style {:display "grid" :gridTemplateColumns "repeat(auto-fit, minmax(420px, 1fr))" :gap 16 :minWidth 0}}
     ;; 左卡: 目标预算 vs 动态核算
     [shared/panel "目标预算 vs 动态核算（按科目）"
      (cond
        (and budget-v actual-v)
        (str "对比预算 v" (:version_no budget-v) " 与核算"
             (when (= "draft" (:status actual-v)) " (当期草稿)") " · 执行率 " (or overall-pct 0) "%")
        actual-v "当前已有动态核算数据，补充批准预算后自动对比"
        :else "建立目标预算与动态核算后自动生成执行对比")
      nil
      (if (empty? cat-rows)
        [:span {:style {:color "#94a3b8" :fontSize 13}} "暂无预算或核算明细。"]
        [:div {:style {:display "grid" :gap 10}}
         (for [{:keys [key label bud act pct]} cat-rows
               :let [bar-c (cond (> pct 100) "#ef4444" (> pct 85) "#f59e0b" :else "#1677ff")]]
           ^{:key key}
           [:div {:style {:display "grid" :gap 4}}
            [:div {:style {:display "flex" :justifyContent "space-between" :fontSize 12.5 :gap 8}}
             [:span {:style {:fontWeight 600 :color "#1e293b"}} label]
             [:span {:style {:color "#475569" :fontVariantNumeric "tabular-nums"}}
              (str (fmt-cny act cur) " / " (if (pos? bud) (fmt-cny bud cur) "未设预算"))
              (when (pos? bud)
                [:strong {:style {:marginLeft 6 :color bar-c}} (str pct "%")])]]
            [:div {:style {:height 7 :borderRadius 4 :background "#f1f5f9" :overflow "hidden"}}
             [:div {:style {:height "100%" :width (str (min 100 pct) "%")
                            :background bar-c :borderRadius 4 :transition "width 0.2s"}}]]])
         (when (and (some? bud-total) (some? act-total))
           [:div {:style {:marginTop 4 :paddingTop 8 :borderTop "1px dashed #e2e8f0"
                          :display "flex" :justifyContent "space-between" :fontSize 12.5 :color "#334155"}}
            [:span "剩余可用预算额度"]
            [:strong {:style {:color (if (< (- bud-total act-total) 0) "#cf1322" "#0f766e") :fontVariantNumeric "tabular-nums"}}
             (fmt-cny (- bud-total act-total) cur)]])])]

     ;; 右卡: 动态核算费用来源拆解
     [shared/panel "动态核算费用来源拆解"
      (if actual-v
        (str (:name actual-v) " · 共 " (count (:entries actual-v)) " 笔明细")
        "自动归集 ERP 采购/工单、审批工时与 OA/汇联易报销")
      (when can-import-expense?
        [antd/button {:size "small" :type "primary" :ghost true :on-click open-import!}
         "+ 导入 OA/汇联易报销"])
      (if (empty? ordered-src)
        [:span {:style {:color "#94a3b8" :fontSize 13}} "尚无动态核算费用明细，可点击右上角直接导入 OA/汇联易报销 CSV。"]
        [:div {:style {:display "grid" :gap 12}}
         (for [{:keys [meta count amount]} ordered-src
               :let [share (if (pos? total-act) (Math/round (* 100.0 (/ amount total-act))) 0)
                     bar-c (case (:color meta) "cyan" "#0891b2" "blue" "#1677ff" "purple" "#7c3aed" "#64748b")]]
           ^{:key (:key meta)}
           [:div {:style {:padding "10px 12px" :borderRadius 8 :border "1px solid #e2e8f0" :background "#f8fafc" :display "grid" :gap 6}}
            [:div {:style {:display "flex" :justifyContent "space-between" :alignItems "center" :gap 8}}
             [antd/space {:size 6}
              [antd/tag {:color (:color meta) :style {:marginRight 0 :fontSize 11.5}} (:label meta)]
              [:span {:style {:fontSize 12 :color "#64748b"}} (str count " 笔")]]
             [:span {:style {:fontSize 13.5 :fontWeight 650 :color "#0f172a" :fontVariantNumeric "tabular-nums"}}
              (fmt-cny amount cur)
              [:span {:style {:marginLeft 6 :fontSize 11.5 :fontWeight 500 :color "#64748b"}} (str share "%")]]]
            [:div {:style {:height 5 :borderRadius 3 :background "#e2e8f0" :overflow "hidden"}}
             [:div {:style {:height "100%" :width (str (min 100 share) "%") :background bar-c :borderRadius 3}}]]])])]]))


(defn- time-section
  "工时只有独立批准后才进入实际分摊口径."
  [{:keys [base model planning options time-editable? time-approve? open!]}]
  [shared/panel "实际工时单" "绑定任务,独立审批,保留原始填报记录"
   (when time-editable? [antd/button {:on-click #(open! (time-dialog base planning options))} "提交实际工时"])
   [w/record-table (:time_entries model)
    [{:title "任务" :dataIndex "task_id" :render #(w/related-label (:tasks planning) :task_id :name %)}
     (w/text-column :work_date "工作日期") (w/text-column :hours "小时")
     (w/text-column :note "工作内容")
     {:title "更正" :dataIndex "corrects_entry_id" :width 160
      :render (fn [v row]
                (r/as-element (cond (seq v) [antd/tag {:color "orange"} (str "更正单 · " (aget row "correction_reason"))]
                                    (= "corrected" (aget row "status")) [antd/tag "已被更正"]
                                    :else [:span "—"])))}
     {:title "状态" :dataIndex "status" :width 100
      :render #(r/as-element [antd/tag {:color (case % "approved" "green" "rejected" "red" "corrected" "default" "blue")}
                              (get {"submitted" "待审核" "approved" "已批准" "rejected" "已驳回" "corrected" "已更正"} % %)])}]
    (fn [entry]
      [antd/space
       (when (and time-approve? (= "submitted" (:status entry)) (reviewer? options entry))
         [:<>
          [w/edit-button "批准" #(open! (review-dialog (str base "/time-entries/" (:id entry) "/review") "approved" "批准工时单"))]
          [w/edit-button "驳回" #(open! (review-dialog (str base "/time-entries/" (:id entry) "/review") "rejected" "驳回工时单"))]])
       (when (and time-editable? (= "approved" (:status entry)) (= (:currentUserId options) (:user_id entry)))
         [w/edit-button "更正" #(open! {:title "更正已批准工时" :path (str base "/time-entries/" (:id entry) "/correct")
                                      :description "原工时单置为已更正并释放容量, 更正单重新独立审核; 封期内不可更正."
                                      :initial {:hours (:hours entry) :note (:note entry)}
                                      :fields [{:key :hours :label "更正后小时" :required? true}
                                               {:key :note :label "工作内容" :required? true}
                                               {:key :reason :label "更正原因" :type :textarea :required? true}
                                               (forms/reviewer-field options)]})])])]])


(defn- bind-change-dialog
  "F07 把一条变更损失明细关联到已独立批准的正式变更."
  [base cost entry]
  {:title "关联正式变更" :path (str base "/cost-versions/" (:id cost) "/entries/" (:id entry) "/change")
   :initial {:change_code ""}
   :description (str (:label entry) " / " (:amount entry) " - 仅核算口径草稿版本可关联, 金额须与变更已声明成本影响一致")
   :fields [{:key :change_code :label "变更编码" :required? true :hint "治理变更台账中的编码, 须已独立批准."}]})


(defn- four-count-section
  "F06 四算拉通: 概算/预算/核算/决算最新批准版本按分类对比与逐级差异 (只读派生)."
  [{:keys [model]}]
  (let [fc (:four_count model) v (:versions fc) cur (or (:currency fc) "CNY")]
    [shared/panel "四算拉通对比（已批准基线）" (if (:comparable fc) (str "各口径最新已批准版本 · " cur) "各口径币种不一致, 不可直接比较") nil
     (if (empty? (:rows fc))
       [:span {:style {:color "#98a2b3"}} "尚无已批准的成本版本, 批准后自动拉通比较."]
       [:div {:style {:display "grid" :gridTemplateColumns "minmax(0, 1fr)" :gap 12}}
        [antd/space {:wrap true}
         (for [[k label] [[:budget_vs_estimate "预算 − 概算"] [:actual_vs_budget "核算 − 预算"] [:settlement_vs_actual "决算 − 核算"] [:settlement_vs_budget "决算 − 预算"]]
               :let [val (get-in fc [:variances k])] :when val] ^{:key k}
              [antd/tag {:color (if (.startsWith val "-") "green" "volcano")} (str label "  " (fmt-cny val cur))])]
        [antd/table {:rowKey "category" :size "small" :bordered true :pagination false :scroll {:x "max-content"}
                     :dataSource (clj->js (conj (vec (:rows fc)) (assoc (:totals fc) :category "合计")))
                     :columns (clj->js [{:title "成本科目" :dataIndex "category" :width 130 :render (fn [c] (get category-labels c c))}
                                        {:title (str "概算" (when (:estimate v) (str " v" (:version_no (:estimate v))))) :dataIndex "estimate" :align "right" :width 150 :render (fn [x] (fmt-cny x cur))}
                                        {:title (str "预算" (when (:budget v) (str " v" (:version_no (:budget v))))) :dataIndex "budget" :align "right" :width 150 :render (fn [x] (fmt-cny x cur))}
                                        {:title (str "核算" (when (:actual v) (str " v" (:version_no (:actual v))))) :dataIndex "actual" :align "right" :width 150 :render (fn [x] (fmt-cny x cur))}
                                        {:title (str "决算" (when (:settlement v) (str " v" (:version_no (:settlement v))))) :dataIndex "settlement" :align "right" :width 150 :render (fn [x] (fmt-cny x cur))}])}]])]))


(defn- timesheet-review-section
  "F04 工时审核闭环健康度."
  [{:keys [model]}]
  (let [tr (:timesheet_review model)]
    [shared/panel "工时审核闭环汇总" "只读派生 · 反映工时单独立审批的推进情况" nil
     (if-not (:available tr)
       [:span {:style {:color "#98a2b3"}} "尚无人提交工时单, 提交后此处自动汇总审核闭环健康度."]
       [:div {:style {:display "grid" :gap 12}}
        [antd/space {:wrap true}
         [antd/tag {:color (if (pos? (:submitted tr)) "blue" "default")} (str "待审核 " (:submitted tr))]
         [antd/tag {:color (if (pos? (:approved tr)) "green" "default")} (str "已批准 " (:approved tr))]
         [antd/tag {:color (if (pos? (:rejected tr)) "red" "default")} (str "已驳回 " (:rejected tr))]
         [antd/tag {:color "default"} (str "已更正 " (:corrected tr))]
         (when (pos? (:correction-pending tr)) [antd/tag {:color "orange"} (str "更正待审 " (:correction-pending tr))])]
        [:div {:style {:fontSize 13 :color "#4b5563"}}
         (str "共 " (:total tr) " 张工时单, 已作决定 " (:processed tr) " 张, 审核完成率 " (:review-pct tr) "%")]
        [:div {:style {:fontSize 12 :color "#718096"}}
         (str "工时: 合计 " (:hours-total tr) "h / 已批准 " (:hours-approved tr) "h / 待审核 " (:hours-pending tr) "h")]])]))


(defn- cost-review-section
  "F06 四算版本审批闭环健康度."
  [{:keys [model]}]
  (let [cr (:cost_review model)]
    [shared/panel "四算版本审批闭环汇总" "只读派生 · 反映概算/预算/核算/决算版本独立审批推进情况" nil
     (if-not (:available cr)
       [:span {:style {:color "#98a2b3"}} "尚无四算费用版本, 建立后此处自动汇总审批闭环健康度."]
       [:div {:style {:display "grid" :gap 12}}
        [antd/space {:wrap true}
         [antd/tag {:color "geekblue"} (str "版本总数 " (:total cr))]
         [antd/tag {:color (if (pos? (:approved cr)) "green" "default")} (str "已批准 " (:approved cr))]
         [antd/tag {:color (if (pos? (:submitted cr)) "blue" "default")} (str "审批中 " (:submitted cr))]
         [antd/tag {:color "default"} (str "草稿 " (:draft cr))]
         [antd/tag {:color (if (pos? (:rejected cr)) "red" "default")} (str "已驳回 " (:rejected cr))]
         (when (pos? (:cancelled cr)) [antd/tag {:color "orange"} (str "已取消 " (:cancelled cr))])]
        [:div {:style {:fontSize 13 :color "#4b5563"}}
         (str "共 " (:total cr) " 个四算版本, 已作决定 " (:processed cr) " 个, 待处理 " (:pending cr) " 个, 审批完成率 " (:review-pct cr) "%")]
        [antd/space {:wrap true}
         (for [bk (:by-kind cr) :when (pos? (:total bk))] ^{:key (:kind bk)}
              [antd/tag {} (str (get kind-label-map (:kind bk) (:kind bk)) " · 总" (:total bk) " 批准" (:approved bk) " 待" (:pending bk))])]])]))


(defn- allocation-review-section
  "F05 研发费用分摊闭环健康度."
  [{:keys [model]}]
  (let [ar (:allocation_review model)]
    [shared/panel "研发费用分摊闭环汇总" "只读派生 · 反映费用池按批准工时分摊的固化情况与总额守恒" nil
     (if-not (:available ar)
       [:span {:style {:color "#98a2b3"}} "尚无费用分摊批次, 执行分摊后此处自动汇总闭环健康度."]
       [:div {:style {:display "grid" :gap 12}}
        [antd/space {:wrap true}
         [antd/tag {:color "geekblue"} (str "分摊批次 " (:total ar))]
         [antd/tag {:color "purple"} (str "覆盖任务 " (:task-count ar))]
         [antd/tag {:color "green"} (str "生成成本条目 " (:entry-count ar))]
         (when (pos? (:zero-task-count ar)) [antd/tag {:color "orange"} (str "舍入未摊任务 " (:zero-task-count ar))])
         [antd/tag {:color (if (:conserved ar) "green" "red")} (if (:conserved ar) "总额守恒" "总额异常")]]
        [:div {:style {:fontSize 13 :color "#4b5563"}}
         (str "冻结费用池合计 " (:pool-amount ar) " 元, 实际摊出 " (:allocated-amount ar) " 元, 生成 " (:entry-count ar) " 条人工成本, 覆盖 " (:task-count ar) " 个任务"
              (when (pos? (:zero-task-count ar)) (str ", 其中 " (:zero-task-count ar) " 个任务因工时占比过小舍入为 0 未生成条目")))]])]))


(defn- cost-margin-section
  "F08 成本毛利看板."
  [{:keys [model]}]
  (let [cm (:cost_margin model)
        row (fn [bk]
              (let [label (get kind-label-map (:kind bk) (:kind bk))]
                (if-not (:present bk)
                  ^{:key (:kind bk)}
                  [:div {:style {:fontSize 13 :color "#98a2b3"}} (str label " · 尚无已批准版本")]
                  ^{:key (:kind bk)}
                  [:div {:style {:fontSize 13 :color "#4b5563"}}
                   (str label " (v" (:version_no bk) ") 收入 " (fmt-cny (:revenue bk)) " 成本 " (fmt-cny (:cost bk)) " 毛利 " (fmt-cny (:margin bk)) " ")
                   (if (:computable bk)
                     [antd/tag {:color (if (neg? (or (:margin-pct bk) 0)) "red" "green")}
                      (str "毛利率 " (:margin-pct bk) "%")]
                     [antd/tag {:color "orange"} "不可算 (零或负收入)"])
                   (when (:taxable bk)
                     [antd/tag {:color (if (neg? (or (:net_margin_pct bk) 0)) "red" "blue")}
                      (str "税后净利 " (:net_margin bk) " 元 (" (:net_margin_pct bk) "%) 含税 " (:tax_amount bk) " 元")])])))]
    [shared/panel "成本毛利看板" "只读派生 · 各口径最新已批准版本的收入、成本、毛利与毛利率" nil
     (if-not (:available cm)
       [:span {:style {:color "#98a2b3"}} "尚无已批准的四算版本, 独立批准后此处自动汇总各口径毛利."]
       (into [:div {:style {:display "grid" :gap 12}}]
             (cons (when-not (:comparable cm)
                     [antd/tag {:color "red"} "各口径币种不一致, 毛利率不可横向比较"])
                   (cons
                     (if-let [tax (:tax cm)]
                       [antd/tag {:color "green"} (str "税率口径 " (:code tax) " · 增值税 " (:vat_rate tax) " · 净利率 " (:net_rate tax))]
                       [antd/tag {:color "orange"} "未发布税率表, 税后净利不可算"])
                     (map row (:by-kind cm))))))]))


(defn- change-loss-section
  "F07 变更损失按产品线与变更类型只读汇总."
  [{:keys [model]}]
  (let [cl (:change_loss model)
        bucket-table (fn [rows label]
                       [antd/table {:rowKey "key" :size "small" :bordered true :pagination false :scroll {:x "max-content"}
                                    :dataSource (clj->js (vec rows))
                                    :columns (clj->js [{:title label :dataIndex "key"}
                                                       {:title "笔数" :dataIndex "count"}
                                                       {:title "损失金额" :dataIndex "amount"}
                                                       {:title "量化工期 (天)" :dataIndex "schedule_days"}])}])]
    [shared/panel "变更损失汇总" "只读派生 · 已批准变更的逐项损失, 按产品线与变更类型汇总" nil
     (cond
       (not (:available cl)) [:span {:style {:color "#98a2b3"}} "尚无已批准的四算版本, 无法汇总变更损失."]
       (and (zero? (or (:total_count cl) 0)) (zero? (or (:unapproved_count cl) 0)) (zero? (or (:orphan_count cl) 0)))
       [:span {:style {:color "#98a2b3"}} "暂无已关联的变更损失; 在核算口径草稿版本的变更损失条目上点击“关联变更”."]
       :else
       [:div {:style {:display "grid" :gridTemplateColumns "minmax(0, 1fr)" :gap 12}}
        [antd/space {:wrap true}
         [antd/tag {:color "blue"} (str "已计入笔数 " (:total_count cl))]
         [antd/tag {:color "purple"} (str "累计损失 " (:total_amount cl) " " (or (:currency cl) ""))]
         [antd/tag {:color "geekblue"} (str "累计工期影响 " (:total_schedule_days cl) " 天")]
         [antd/tag {:color (if (:reconciled cl) "green" "red")}
          (if (:reconciled cl) "全部损失均可追溯已批准变更" "存在未计入的损失行")]
         (when (pos? (or (:unapproved_count cl) 0))
           [antd/tag {:color "orange"} (str "待批准变更损失 " (:unapproved_count cl) " 笔 / " (:unapproved_amount cl))])
         (when (pos? (or (:orphan_count cl) 0))
           [antd/tag {:color "volcano"} (str "无对应变更记录 " (:orphan_count cl) " 笔 / " (:orphan_amount cl))])]
        [bucket-table (:by_product_line cl) "产品线 (合同号)"]
        [bucket-table (:by_type cl) "变更类型"]])]))


(defn- forecast-section
  "H12/H13 预测完工成本 (EAC/ETC)."
  [{:keys [model]}]
  (let [fc (:forecast model)
        label {"budget" "预算基线" "estimate" "概算基线"}
        one (fn [[k v]]
              (let [title (get label (name k) (name k))]
                (cond
                  (nil? v)
                  ^{:key (name k)} [:div {:style {:fontSize 13 :color "#98a2b3"}} (str title " · 尚未派生")]

                  (not (:available v))
                  ^{:key (name k)}
                  [:div {:style {:fontSize 13 :color "#4b5563"}}
                   (str title " · ")
                   (if (:currency_mismatch v)
                     [antd/tag {:color "red"} (str "币种不一致 (" (:currency v) " / " (:actual_currency v) ") 不可算")]
                     [antd/tag {:color "orange"} "缺少可比的已批准预算, 不可算"])]

                  :else
                  ^{:key (name k)}
                  [:div {:style {:fontSize 13 :color "#4b5563" :lineHeight 1.8}}
                   [:strong (str title " · ")]
                   (str "BAC " (fmt-cny (:bac v)) "，AC " (fmt-cny (:ac v))
                        (when-let [fx (:fx v)]
                          (str " (折算 @" (:rate fx) ")"))
                        "，已承诺 " (fmt-cny (/ (double (:committed_minor v)) 100.0))
                        "，ETC " (fmt-cny (:etc v)) "，EAC " (fmt-cny (:eac v)) " ")
                   (when-let [fx (:fx v)]
                     [antd/tag {:color "blue"} (str "已折算 " (:from fx) "→" (:to fx) " @" (:rate fx))])
                   [antd/tag {:color (if (:over_budget v) "red" "green")}
                    (str "已用 " (:used_pct v) "%" (when (:over_budget v) " · 预计超支"))]])))]
    [shared/panel "预测完工成本 (EAC/ETC)" "只读派生 · 已批准预算 − 已核销实际 − 已承诺未发生 = 完工尚需" nil
     (if-not (:forecast model)
       [:span {:style {:color "#98a2b3"}} "本版本后端未提供预测完工成本派生."]
       (into [:div {:style {:display "grid" :gap 8}}]
             (map one (:forecast model))))]))


(defn- labor-section
  "H07 人工成本 (费率折算)."
  [{:keys [model]}]
  (let [lc (:labor_cost model)
        yuan (fn [minor] (str (quot minor 100) "." (let [m (mod minor 100)] (if (< m 10) (str "0" m) m))))
        rows (mapv (fn [r]
                     {:entry_id (:entry_id r) :work_date (:work_date r) :user_id (:user_id r)
                      :hours (:hours r)
                      :rate (if (:covered r)
                              (str (:rate_code r) " (" (if (= "person" (:rate_scope r)) "人员" "角色") ")")
                              "未覆盖")
                      :amount (if (:covered r) (str (:amount r) " " (:base_currency lc)) "—")})
                   (:rows lc))]
    [shared/panel "人工成本 (费率折算)" "只读派生 · 已批准工时按当前生效费率表折算" nil
     (if-not (:configured? lc)
       [:span {:style {:color "#98a2b3"}} "尚未发布费率表; 在 模板与规则 > 费率表 建立并发布后, 此处自动按生效费率折算人工成本."]
       [:div {:style {:display "grid" :gridTemplateColumns "minmax(0, 1fr)" :gap 12}}
        [antd/space {:wrap true}
         [antd/tag {:color "green"} (str "已覆盖 " (yuan (:covered_minor lc)) " " (:base_currency lc))]
         [antd/tag {:color "blue"} (str "已覆盖工时 " (:covered_minutes lc) " 分钟")]
         (when (pos? (:uncovered_minutes lc))
           [antd/tag {:color "orange"} (str "未覆盖 " (:uncovered_minutes lc) " 分钟 (缺生效费率, 不计成本)")])]
        (if (empty? rows)
          [:span {:style {:color "#98a2b3"}} "尚无已批准的工时单."]
          [antd/table {:size "small" :bordered true :pagination false :rowKey "entry_id" :scroll {:x "max-content"}
                       :dataSource (clj->js rows)
                       :columns (clj->js [{:title "日期" :dataIndex "work_date" :width 120}
                                          {:title "人员" :dataIndex "user_id" :width 100 :render (fn [v] (str "用户 " v))}
                                          {:title "工时" :dataIndex "hours" :width 90}
                                          {:title "适用费率" :dataIndex "rate" :width 220}
                                          {:title "金额" :dataIndex "amount" :width 150 :align "right"}])}])])]))


(defn- commitment-closure-section
  "H12 承诺成本闭环健康度."
  [{:keys [model]}]
  (let [cc (:commitment_closure model)]
    [shared/panel "承诺成本闭环汇总" "只读派生 · 反映承诺独立审批与转实付释放推进情况" nil
     (if-not (:available cc)
       [:span {:style {:color "#98a2b3"}} "尚无承诺登记, 登记后此处自动汇总承诺闭环健康度."]
       [:div {:style {:display "grid" :gap 12}}
        [antd/space {:wrap true}
         [antd/tag {:color "geekblue"} (str "承诺总数 " (:total cc))]
         [antd/tag {:color "default"} (str "草稿 " (:draft cc))]
         [antd/tag {:color "blue"} (str "审批中 " (:submitted cc))]
         [antd/tag {:color "cyan"} (str "已批准 " (:approved cc))]
         [antd/tag {:color "green"} (str "已释放 " (:released cc))]
         (when (pos? (:rejected cc)) [antd/tag {:color "red"} (str "已驳回 " (:rejected cc))])
         (when (pos? (:cancelled cc)) [antd/tag {:color "orange"} (str "已取消 " (:cancelled cc))])]
        [:div {:style {:fontSize 13 :color "#4b5563"}}
         (str "共 " (:total cc) " 条承诺, 已作决定 " (:processed cc) " 条, 待处理 " (:pending cc) " 条, 审批完成率 " (:review-pct cc) "%")]
        [:div {:style {:fontSize 12.5 :color "#334155"}}
         (str "本位承诺总额 " (fmt-cny (:base-amount cc)) " / 已转实付 " (fmt-cny (:released-amount cc)) " / 剩余未释放 " (fmt-cny (:remaining-amount cc)) " ")]
        [antd/space {:wrap true}
         [antd/tag {:color (if (>= (:release-pct cc) 100) "green" "purple")} (str "释放闭环率 " (:release-pct cc) "%")]]])]))


(defn- cost-actions
  "根据版本状态提供条目维护,提交或独立审批."
  [{:keys [base options editable? approve? open! select!]} cost]
  (let [path (str base "/cost-versions/" (:id cost))]
    [antd/space {:wrap false :size 4}
     [w/edit-button "查看明细" #(select! (:id cost))]
     (when (and editable? (= "draft" (:status cost)))
       [:<>
        [w/edit-button "添加条目" #(open! (cost-entry-dialog base cost))]
        [w/edit-button "工时分摊" #(open! (allocation-dialog base cost))]
        [w/edit-button "提交审批" #(open! {:title "提交成本版本审批" :path (str path "/submit") :fields []})]])
     (when (and editable? (contains? #{"approved" "rejected"} (:status cost)))
       [w/edit-button "新修订" #(open! {:title "修订成本版本" :path (str path "/revise")
                                     :fields [(forms/reviewer-field options)]})])
     (when (and editable? (contains? #{"draft" "rejected"} (:status cost)))
       [w/edit-button "放弃" #(open! {:title "放弃成本版本" :path (str path "/cancel")
                                     :fields [{:key :reason :label "放弃原因" :type :textarea :required? true}]})])
     (when (and approve? (= "submitted" (:status cost)) (not (:chain_pending cost)) (reviewer? options cost))
       [:<>
        [w/edit-button "批准" #(open! (review-dialog (str path "/review") "approved" "批准成本版本"))]
        [w/edit-button "驳回" #(open! (review-dialog (str path "/review") "rejected" "驳回成本版本"))]])]))


(defn- cost-section
  "四阶段成本版本相互独立, 选中版本在下方自动展开明细."
  [{:keys [base model options editable? open!] :as context} selected]
  (let [locked (set (:locked_periods model))]
    [shared/panel "成本版本台账" "概算 / 预算 / 核算 / 决算独立版本管理，点击「查看明细」切换下方明细表"
     (when editable? [antd/button {:type "primary" :on-click #(open! (cost-dialog base options))} "新建成本版本"])
     (when (seq locked)
       [antd/alert {:type "warning" :show-icon true :style #js {:marginBottom 12}
                    :message (str "已封账会计期间: " (str/join " " (sort locked)) " - 该期间的费用版本不可新建或变更, 需先在平台配置解锁")
                    :description "封期后该期间的成本版本提交,增删明细,修订与取消均被拒绝; 已提交版本的独立审批不受影响"}])
     [w/record-table (:cost_versions model)
      [{:title "版本名称" :dataIndex "name" :width 260
        :render (fn [v row]
                  (let [active? (= selected (aget row "id"))]
                    (r/as-element [:span {:style {:fontWeight (if active? 700 500)
                                                  :color (if active? "#0958d9" "#1f2937")}}
                                   (when active? "▸ ") v])))}
       {:title "阶段" :dataIndex "kind" :width 82 :align "center"
        :render #(r/as-element [antd/tag {:color (get kind-color-map % "default") :style {:marginRight 0}}
                                (get kind-label-map % %)])}
       {:title "期间" :dataIndex "period" :width 110 :align "center"
        :render (fn [period]
                  (if (locked period)
                    (r/as-element [:span period " " [antd/tag {:color "red"} "已封账"]])
                    period))}
       {:title "币种" :dataIndex "currency" :width 72 :align "center"}
       {:title "成本总额" :dataIndex "total" :width 140 :align "right"
        :render (fn [v row] (r/as-element [:span {:style {:fontVariantNumeric "tabular-nums" :fontWeight 600}}
                                           (fmt-cny v (aget row "currency"))]))}
       {:title "合同收入" :dataIndex "revenue" :width 140 :align "right"
        :render (fn [v row] (r/as-element [:span {:style {:fontVariantNumeric "tabular-nums" :color "#475569"}}
                                           (fmt-cny v (aget row "currency"))]))}
       (w/state-column)]
      #(cost-actions context %)]]))


(defn- ledger-section
  "按选中的成本版本显示明细, 带业务来源标签、等宽单据号与千分位金额."
  [{:keys [base model editable? open!]} selected]
  (when-let [cost (some #(when (= selected (:id %)) %) (:cost_versions model))]
    (let [cur (or (:currency cost) "CNY")]
      [shared/panel (str "成本明细 · " (:name cost))
       (str (get kind-label-map (:kind cost) (:kind cost)) " · 期间 " (:period cost) " · 共 " (count (:entries cost)) " 笔 · 合计 " (fmt-cny (:total cost) cur))
       (when (and editable? (= "draft" (:status cost)))
         [antd/button {:size "small" :on-click #(open! (cost-entry-dialog base cost))} "+ 添加明细"])
       [approval/biz-flow base "cost-version" (:id cost)]
       [w/record-table (:entries cost)
        [{:title "业务来源" :key "source_badge" :width 112 :align "center"
          :render (fn [_ row]
                    (let [s (classify-entry-source (js->clj row :keywordize-keys true))]
                      (r/as-element [antd/tag {:color (:color s) :style {:marginRight 0 :fontSize 11.5}} (:short s)])))}
         {:title "费用说明 / 条目" :dataIndex "label" :width 310}
         {:title "科目" :dataIndex "category" :width 95 :align "center"
          :render #(r/as-element [antd/tag {:style {:marginRight 0 :fontSize 11.5}} (get category-labels % %)])}
         {:title "金额" :dataIndex "amount" :width 140 :align "right"
          :render (fn [v] (r/as-element [:span {:style {:fontVariantNumeric "tabular-nums" :fontWeight 600 :color "#0f172a"}}
                                         (fmt-cny v cur)]))}
         {:title "来源单据号" :dataIndex "source_ref" :width 175
          :render (fn [v] (r/as-element [:span {:style {:fontFamily "monospace" :fontSize 12 :color "#475569"}} (or (not-empty v) "—")]))}
         {:title "关联变更" :dataIndex "change_code" :width 110 :align "center"
          :render (fn [code] (or code (r/as-element [:span {:style {:color "#94a3b8" :fontSize 12}} "—"])))}]
        (fn [entry]
          (when-not (.startsWith (or (:source_ref entry) "") "allocation:")
            [antd/space {:wrap false :size 4}
             (when (and editable? (= "draft" (:status cost)) (= "actual" (:kind cost))
                        (= "change_loss" (:category entry)) (nil? (:change_code entry)))
               [w/edit-button "关联变更" #(open! (bind-change-dialog base cost entry))])
             (when (and editable? (= "draft" (:status cost)))
               [w/edit-button "删除"
                #(open! {:title "删除成本条目" :method :delete :fields []
                         :description (str "删除条目: " (:label entry))
                         :path (str base "/cost-versions/" (:id cost) "/entries/" (:id entry))})])]))]])))


(defn- allocation-history
  "显示已固化的费用分摊批次及总额."
  [model]
  [shared/panel "费用分摊记录" "每次分摊保留期间,幂等批次和输入摘要" nil
   [w/record-table (:allocations model)
    [(w/text-column :label "分摊事项") (w/text-column :amount "分摊总额")
     (w/text-column :from_date "开始日期") (w/text-column :to_date "结束日期")
     (w/text-column :idempotency_key "业务批次") (w/text-column :input_hash "输入摘要")] nil]])


(defn- commitment-status-tag
  [status]
  (r/as-element [antd/tag {:color (case status
                                    "draft" "default"
                                    "submitted" "blue"
                                    "approved" "green"
                                    "rejected" "red"
                                    "released" "purple"
                                    "cancelled" "default"
                                    "blue")}
                 (get {"draft" "草稿" "submitted" "待审批" "approved" "已批准"
                       "rejected" "已驳回" "released" "已释放" "cancelled" "已取消"} status status)]))


(defn- commitment-actions
  "按承诺状态提供草稿修改/提交/审批/释放/取消入口."
  [{:keys [base options editable? approve? open!]} commitment]
  (let [status (:status commitment)]
    [antd/space {:wrap false :size 4}
     (when (and editable? (= "draft" status))
       [:<>
        [w/edit-button "修改" #(open! (commitment-edit-dialog base options commitment))]
        [w/edit-button "提交" #(open! (commitment-submit-dialog base commitment))]
        [w/edit-button "强制放行" #(open! (commitment-override-dialog base commitment))]
        [w/edit-button "取消" #(open! (commitment-cancel-dialog base commitment))]])
     (when (and editable? (= "rejected" status))
       [w/edit-button "取消" #(open! (commitment-cancel-dialog base commitment))])
     (when (and approve? (= "submitted" status) (reviewer? options commitment))
       [:<>
        [w/edit-button "批准" #(open! (commitment-review-dialog base commitment "approved"))]
        [w/edit-button "驳回" #(open! (commitment-review-dialog base commitment "rejected"))]])
     (when (and editable? (= "approved" status))
       [w/edit-button "转实付" #(open! (commitment-release-dialog base commitment))])]))


(defn- commitment-section
  "H12 承诺台账."
  [{:keys [base model options editable? open!] :as context}]
  (let [locked (set (:locked_periods model))]
    [shared/panel "承诺台账" "合同/采购/人工/其他承诺, 提交时按预算占用评估, 支持部分转实付"
     (when editable? [antd/button {:type "primary" :on-click #(open! (commitment-dialog base options))} "登记承诺"])
     (when (seq locked)
       [antd/alert {:type "warning" :show-icon true :style #js {:marginBottom 12}
                    :message (str "已封账会计期间: " (str/join " " (sort locked)) " - 该期间的承诺不可登记或变更, 需先在平台配置解锁")
                    :description "封期后该期间的承诺登记,草稿修改,提交,转实付与取消均被拒绝; 已提交承诺的独立审批不受影响"}])
     [w/record-table (:commitments model)
      [(w/text-column :code "承诺编号")
       {:title "期间" :dataIndex "period" :width 110 :render (fn [period] (if (locked period) (r/as-element [:span (or period "—") " " [antd/tag {:color "red"} "已封账"]]) (or period "—")))}
       {:title "类别" :dataIndex "kind" :render #(or (:label (some (fn [x] (when (= % (:value x)) x)) commitment-kinds)) %)}
       (w/text-column :supplier "供应商/承包方")
       {:title "结算总额" :dataIndex "gross" :align "right" :render (fn [v row] (fmt-cny v (aget row "currency")))}
       (w/text-column :currency "币种")
       {:title "本位金额" :dataIndex "base" :align "right" :render (fn [v] (fmt-cny v))}
       {:title "已释放" :dataIndex "released" :align "right" :render (fn [v] (fmt-cny v))}
       {:title "剩余" :dataIndex "remaining" :align "right" :render (fn [v] (fmt-cny v))}
       {:title "预算评估" :dataIndex "control_note" :width 220 :render (fn [v] (r/as-element [:span {:style {:fontSize 12 :color "#718096"}} (or v "—")]))}
       {:title "状态" :dataIndex "status" :width 100 :render commitment-status-tag}]
      (fn [row] (commitment-actions context row))]]))


(defn- format-minor
  [v]
  (if (nil? v) "—" (fmt-cny (/ (double v) 100.0))))


(defn- budget-control-panel
  "H12 预算占用评估."
  [{:keys [model]}]
  (let [control (get-in model [:budget_control :budget])]
    [shared/panel "预算占用评估" "预算基线口径下的已承诺占用率与最近一次提交的门控决定" nil
     (if-not (:comparable control)
       [:span {:style {:color "#98a2b3"}} "尚无已批准预算基线, 无法评估占用率."]
       [:div {:style {:display "grid" :gap 12}}
        [antd/space {:wrap true}
         [antd/tag {:color "blue"} (str "已批准预算 " (format-minor (get-in control [:budget :total_minor])))]
         [antd/tag (str "已承诺 " (format-minor (:consumed_minor control)))]
         [antd/tag {:color (if (and (:remaining_minor control) (neg? (:remaining_minor control))) "red" "default")}
          (str "剩余 " (format-minor (:remaining_minor control)))]
         [antd/tag {:color (case (:decision control) "block" "red" "require_approval" "orange" "warn" "gold" "green")}
          (str "占用率 " (or (:ratio_pct control) 0) "% · "
               (get {"ok" "未触发" "warn" "触发提醒" "require_approval" "需上级审批" "block" "触发阻断"} (:decision control) ""))]]
        (when (seq (:triggered control))
          [antd/space {:wrap true}
           (for [t (:triggered control)] ^{:key (:rule_id t)}
                [antd/tag {:color (get {"warn" "gold" "require_approval" "orange" "block" "red"} (:action t) "blue")}
                 (str (:action t) " @ " (:threshold_pct t) "%")])])])]))


(defn- budget-rules-section
  "H12 预算控制规则."
  [{:keys [base model editable? open!]}]
  [shared/panel "预算控制规则" "系统默认与项目层规则共同生效, 阈值命中即触发"
   (when editable? [antd/button {:on-click #(open! (budget-rule-dialog base))} "新增项目规则"])
   [w/record-table (:budget_rules model)
    [{:title "作用域" :dataIndex "project_id" :width 90
      :render (fn [v] (r/as-element [antd/tag {:color (if v "green" "blue")} (if v "项目层" "系统默认")]))}
     (w/text-column :baseline "基线")
     (w/text-column :threshold_pct "阈值(%)")
     {:title "动作" :dataIndex "action" :render (fn [v] (r/as-element [antd/tag {:color (get {"warn" "gold" "require_approval" "orange" "block" "red"} v "default")} v]))}
     {:title "启用" :dataIndex "enabled" :width 80
      :render (fn [v] (r/as-element [antd/tag {:color (if v "green" "default")} (if v "已启用" "已停用")]))}
     (w/text-column :note "备注")]
    (fn [rule]
      (when (and editable? (:enabled rule))
        [w/edit-button "停用" #(open! (budget-rule-disable-dialog base rule))]))]])


(defn- finance-content
  "重构后的四算财务工作台: 4 个清晰业务页签 + 默认自动展开明细."
  [context selected]
  [:div {:style {:minWidth 0}}
   [lifecycle-flow-strip]
   [summary-cards (:model context)]
   [antd/tabs {:items [{:key "overview" :label "四算总览与明细"
                        :children (r/as-element [:div {:style {:display "grid" :gridTemplateColumns "minmax(0, 1fr)" :gap 18}}
                                                 [finance-executive-board context]
                                                 [cost-section context selected]
                                                 [ledger-section context selected]
                                                 [four-count-section context]])}
                       {:key "margin" :label "毛利与完工预测"
                        :children (r/as-element [:div {:style {:display "grid" :gridTemplateColumns "minmax(0, 1fr)" :gap 18}}
                                                 [fm/cost-matrix-section (:model context) (:planning context)]
                                                 [cost-margin-section context]
                                                 [forecast-section context]
                                                 [change-loss-section context]])}
                       {:key "commitments" :label "承诺与预算控制"
                        :children (r/as-element [:div {:style {:display "grid" :gridTemplateColumns "minmax(0, 1fr)" :gap 18}}
                                                 [budget-control-panel context]
                                                 [commitment-closure-section context]
                                                 [commitment-section context]
                                                 [budget-rules-section context]])}
                       {:key "time" :label "工时与费用分摊"
                        :children (r/as-element [:div {:style {:display "grid" :gridTemplateColumns "minmax(0, 1fr)" :gap 18}}
                                                 [timesheet-review-section context]
                                                 [time-section context]
                                                 [labor-section context]
                                                 [allocation-review-section context]
                                                 [allocation-history (:model context)]
                                                 [cost-review-section context]])}]}]])


(defn- default-selected-id
  [versions]
  (or (:id (latest-version versions "actual"))
      (:id (first (sort-by :version_no > (or versions []))))))


(defn- finance-data
  "集中加载费用读模型, 默认自动展开动态核算版本明细."
  [project revision options changed!]
  (let [base (str "/projects/" (:project_id project))
        resource (shared/use-resource (str base "/finance") {} [revision])
        planning (shared/use-resource (str base "/planning") {} [revision])
        [dialog set-dialog!] (hooks/use-state nil)
        [selected set-selected!] (hooks/use-state nil)
        [import-open? set-import-open!] (hooks/use-state false)
        can-fin-edit? (shared/use-permission "pms:finance:edit")
        can-proj-edit? (shared/use-permission "pms:project:edit")
        open-status? (not (contains? #{"closed" "cancelled" "paused"} (:status project)))
        active-selected (or selected (default-selected-id (get-in resource [:data :cost_versions])))
        context {:base base :model (:data resource) :planning (:data planning) :options options
                 :editable? (and can-fin-edit? open-status?)
                 :can-import-expense? (and (or can-fin-edit? can-proj-edit?) open-status?)
                 :open-import! #(set-import-open! true)
                 :time-editable? (and can-proj-edit? (= "execution" (:status project)))
                 :approve? (and (shared/use-permission "pms:finance:approve") open-status?)
                 :time-approve? (and (shared/use-permission "pms:time:approve") open-status?)
                 :open! set-dialog! :select! set-selected!}]
    [:div {:style {:minWidth 0}}
     [w/resource-view (shared/first-load resource planning) (fn [_] [finance-content context active-selected])]
     (when dialog [w/mutation-dialog (merge dialog {:project project :on-close #(set-dialog! nil)
                                                    :on-saved (fn [_] (set-dialog! nil) (changed!))})])
     (when import-open?
       [transition-modal/transition-import-modal
        {:base base :project project :initial-tab "expenses"
         :allowed-tabs ["expenses"]
         :on-close #(set-import-open! false)
         :on-saved (fn [_] (changed!))}])]))


(defn time-workspace
  "普通项目成员通过工时专用读模型查看和提交工时,不读取费用."
  [project revision options changed!]
  (let [base (str "/projects/" (:project_id project))
        resource (shared/use-resource (str base "/time-entries") {} [revision])
        planning (shared/use-resource (str base "/planning") {} [revision])
        [dialog set-dialog!] (hooks/use-state nil)
        context {:base base :model {:time_entries (get-in resource [:data :rows])}
                 :planning (:data planning) :options options :open! set-dialog!
                 :time-editable? (and (shared/use-permission "pms:project:edit") (= "execution" (:status project)))
                 :time-approve? (and (shared/use-permission "pms:time:approve") (not (contains? #{"closed" "cancelled" "paused"} (:status project))))}]
    [:div [w/resource-view (shared/first-load resource planning) (fn [_] [time-section context])]
     (when dialog [w/mutation-dialog (merge dialog {:project project :on-close #(set-dialog! nil)
                                                    :on-saved (fn [_] (set-dialog! nil) (changed!))})])]))


(defn finance-workspace
  "按财务读取权限隔离敏感费用信息."
  [project revision options changed!]
  (if (shared/use-permission "pms:finance:query")
    [finance-data project revision options changed!]
    [shared/empty-state "当前账号没有项目费用读取权限" nil]))
