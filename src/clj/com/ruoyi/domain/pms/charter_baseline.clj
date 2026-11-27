(ns com.ruoyi.domain.pms.charter-baseline
  "H01 章程初始预算与批准后财务基线的只读对账.
   章程批准时冻结的 initial_budget/budget_currency 是业务承诺口径, 财务侧 budget 版本是执行口径;
   两者本是两条独立路径, 谁也没核过彼此的差异. 本命名空间只读取已批准章程与财务 budget 版本做差额派生,
   不写存储, 不构成门控 (差异存在不阻止任何财务登记或章程修订), 也不做汇率换算:
   章程币种与财务版本币种不一致时只报 currency_mismatch, 不给金额差额, 避免跨币种伪比较."
  (:require
    [com.ruoyi.domain.pms.finance-money :as money]))


(defn- approved-charter
  "取已批准的最新一版章程 (按 revision 降序)."
  [charters]
  (->> charters
       (filter #(= "approved" (:status %)))
       (sort-by :revision)
       last))


(defn- latest-budget-version
  "财务 budget 版本的执行口径: 取最新已批准版本, 无已批准则取最新版本并标注未批准."
  [versions]
  (let [budgets (filter #(= "budget" (:kind %)) versions)]
    (or (->> budgets (filter #(= "approved" (:status %))) (sort-by :version_no) last)
        (->> budgets (sort-by :version_no) last))))


(defn- budget-total-minor
  "版本总额 = 明细金额之和 (与 finance/cost-view 同一口径, 不使用数据库浮点 SUM)."
  [version]
  (reduce + 0 (map :amount_minor (:entries version))))


(defn- charter-side
  "章程一侧: 是否声明了初始预算, 以及归一后的最小单位金额."
  [charter]
  (let [minor (when-some [b (:initial_budget charter)] (money/amount! b "章程初始预算"))]
    {:charter charter :minor minor :declared? (some? minor)
     :currency (:budget_currency charter)}))


(defn- baseline-side
  "财务一侧: 是否存在 budget 版本及其总额(最小单位)."
  [budget-version]
  (let [minor (when budget-version (budget-total-minor budget-version))]
    {:version budget-version :minor minor :present? (some? budget-version)
     :currency (:currency budget-version)
     :status (:status budget-version)
     :approved? (= "approved" (:status budget-version))}))


(defn- variance-of
  "同币种且有基线时给出差额(基线-章程), 否则 nil(不做跨币种伪比较)."
  [{:keys [declared? minor currency]} {:keys [present?] b-minor :minor b-currency :currency}]
  (when (and declared? present? (= currency b-currency) (some? b-minor))
    (- b-minor minor)))


(defn- variance-pct
  "差额占章程预算的百分比(四舍五入到整数), 章程预算为 0 或没有差额时 nil."
  [variance charter-minor]
  (when (and variance (pos? charter-minor))
    (long (Math/round (* 100.0 (double (/ variance (double charter-minor))))))))


(defn- budget-state
  [declared? present? same-currency? variance]
  (cond
    (not declared?) "not_declared"
    (not present?) "no_baseline"
    (not same-currency?) "currency_mismatch"
    (zero? variance) "aligned"
    (pos? variance) "over"
    :else "under"))


(defn reconciliation
  "章程初始预算与财务 budget 基线的只读对账.
   charters 为已按 revision 排序的章程版本 (需 :status/:revision/:initial_budget/:budget_currency),
   budget-version 为 finance/cost-view dto (含 :entries 与 :currency), 无 budget 版本时为 nil."
  [charters budget-version]
  (let [cside (charter-side (approved-charter charters))
        bside (baseline-side budget-version)
        {c-minor :minor c-cur :currency declared? :declared?} cside
        {b-minor :minor b-cur :currency present? :present?} bside
        same-currency? (and declared? present? (= c-cur b-cur))
        variance (variance-of cside bside)]
    {:available (boolean (and declared? present?))
     :charter {:approved (some? (:charter cside)) :revision (:revision (:charter cside))
               :code (:code (:charter cside))
               :declared declared?
               :amount (when declared? (money/money c-minor))
               :amount_minor c-minor :currency c-cur}
     :baseline {:present present? :version_id (:id (:version bside))
                :version_no (:version_no (:version bside)) :status (:status bside)
                :approved (:approved? bside)
                :amount (when present? (money/money b-minor))
                :amount_minor b-minor :currency b-cur}
     :currency_match (boolean same-currency?)
     :variance (when variance (money/money variance))
     :variance_minor variance
     :variance_pct (variance-pct variance c-minor)
     :over_budget (boolean (and variance (pos? variance)))
     :within_budget (boolean (and variance (<= variance 0)))
     :state (budget-state declared? present? same-currency? variance)}))
