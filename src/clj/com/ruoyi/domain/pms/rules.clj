(ns com.ruoyi.domain.pms.rules
  "项目领域的输入校验,身份权限和生命周期规则."
  (:require
    [clojure.string :as str]
    [com.ruoyi.domain.pms.charter-pm :as charter-pm]
    [com.ruoyi.domain.pms.read-model :as rm])
  (:import
    (java.time
      LocalDate)
    (java.time.format
      DateTimeParseException)))


(def project-fields
  "项目允许由客户端维护的字段."
  [:project_no :name :customer :contract_no :project_type :manager_id
   :dept_id :start_date :end_date
   :sales_order_no :customer_delivery_date :procurement_cycle_days :delivery_terms
   :parent_project_id :project_level])


(def statuses
  "可识别的项目状态."
  #{"draft" "initiated" "planning" "execution" "paused" "closing" "closed" "cancelled"})


(def lesson-stages
  "H15a 经验教训适用场景/阶段受控枚举: 让复盘经验能标注其适用的项目过程阶段, 便于后续按场景检索复用. 历史经验留空表示未标注."
  ["启动" "规划" "执行" "监控" "收尾" "质量" "交付" "成本" "风险" "采购" "干系人" "沟通"])


(defn fail!
  "抛出带 HTTP 状态的可预期业务异常."
  [status message]
  (throw (ex-info message {:status status :pms-error true})))


(defn actor
  "从数据库读取当前有效用户及权限,避免依赖过期的 JWT 角色快照."
  [query-fn identity]
  (when-not (:user-id identity) (fail! 401 "请先登录"))
  (let [params {:user_id (:user-id identity)}
        user (query-fn :pms/user params)]
    (when-not user (fail! 401 "用户不存在或已停用"))
    (assoc user
           :admin? (boolean (some #(= "admin" (:role_key %))
                                  (query-fn :pms/user-roles params)))
           :permissions (set (map :perms (query-fn :pms/user-perms params))))))


(defn permit!
  "检查当前用户的功能权限."
  [actor permission]
  (when-not (or (:admin? actor)
                (contains? (:permissions actor) "*:*:*")
                (some (:permissions actor)
                      (if (sequential? permission) permission [permission])))
    (fail! 403 "没有操作权限")))


(defn access-params
  "构造列表和统计共用的数据隔离条件."
  [actor]
  {:admin (if (:admin? actor) 1 0) :user_id (:user_id actor)})


(defn active-member
  "识别当前仍在有效期内的项目成员, 撤销或委派到期后不再授予任何读取或编辑范围.
   契约行缺少 ends_on 时视为长期有效; ends_on 缺失/空串/null 同为长期有效."
  ([query-fn actor project]
   (active-member query-fn actor project (LocalDate/now)))
  ([query-fn actor project today]
   (let [member (query-fn :pms/member {:project_id (:project_id project) :user_id (:user_id actor)})]
     (when (and member (let [ends-on (:ends_on member)]
                         (or (nil? ends-on) (not (neg? (rm/days-until ends-on today))))))
       member))))


(defn access!
  "检查当前项目成员和管理者的读取或编辑范围,撤销成员或委派到期立即失效.
   审批链的参与人 (已轮到或已处理过的审批人) 即使不是项目成员也可只读查看, 以便依据项目资料作出审批."
  [query-fn actor project write?]
  (when-not project (fail! 404 "项目不存在"))
  (let [uid (:user_id actor)
        member (active-member query-fn actor project)
        manager? (= uid (:manager_id project))
        ;; 已批准章程的授权项目经理与 manager_id 同级获得编辑范围; 章程未批准前该字段不授权 (不越权).
        delegated-manager? (boolean (and (not manager?) (charter-pm/authorized-pm? query-fn project uid)))
        reader? (or manager? delegated-manager? member)
        writer? (or manager? delegated-manager? (contains? #{"manager" "editor"} (:role member)))
        approver? (fn [] (map? (query-fn :approval/participant {:project_id (:project_id project) :user_id uid})))]
    (when-not (or (:admin? actor) (if write? writer? (or reader? (approver?))))
      (fail! 403 "没有该项目的数据访问权限")))
  project)


(defn editable!
  "暂停及终态项目不允许普通业务修改."
  [project]
  (when (contains? #{"paused" "closed" "cancelled"} (:status project))
    (fail! 409 "项目已暂停,结束或取消,不允许修改")))


(defn object!
  "要求请求体为对象且不包含不可写字段."
  [body allowed]
  (when-not (map? body) (fail! 400 "请求体必须是 JSON 对象"))
  (when (seq (remove (set allowed) (keys body)))
    (fail! 400 "请求包含不支持或不可修改的字段"))
  body)


(def decisions
  "审批/审核类决定的受控取值: approved 批准与 rejected 驳回."
  #{"approved" "rejected"})


(defn decision!
  "校验审批类决定请求体: 必须是仅含 version/decision/reason 的对象且 decision 为受控取值, 否则 400, 通过时原样返回 body. label 为各域既有审批称谓(审批/审核/重开审批), 拼接成 无效<label>决定 文案, 与原各站内联 object!+contains? 校验的输出逐字节一致."
  [body label]
  (object! body [:version :decision :reason])
  (when-not (contains? decisions (:decision body))
    (fail! 400 (str "无效" label "决定")))
  body)


(defn positive-id!
  "校验用户或部门标识."
  [value field]
  (let [id (cond (integer? value) value
                 (and (string? value) (re-matches #"[0-9]+" value)) (parse-long value)
                 :else nil)]
    (when-not (and id (pos? id) (<= id Long/MAX_VALUE))
      (fail! 400 (str field "必须是正整数")))
    id))


(defn text!
  "校验必填或可选文本的类型和长度."
  [value field limit required?]
  (let [value (if (nil? value) "" value)]
    (when-not (string? value) (fail! 400 (str field "必须是文本")))
    (let [value (str/trim value)]
      (when (or (> (count value) limit) (and required? (str/blank? value)))
        (fail! 400 (str field "不能为空或超出长度限制")))
      value)))


(defn date!
  "校验真实的 ISO 日历日期并规范空值."
  [value field]
  (if (or (nil? value) (= "" value)) nil
      (do
        (when-not (and (string? value) (re-matches #"[0-9]{4}-[0-9]{2}-[0-9]{2}" value))
          (fail! 400 (str field "格式必须为 YYYY-MM-DD")))
        (try (LocalDate/parse value)
             (catch DateTimeParseException _ (fail! 400 (str field "不是有效日期"))))
        value)))


(defn project-input!
  "归一化项目字段并校验日期区间与关联主数据."
  [query-fn body]
  (let [m (-> body
              (assoc :project_no (text! (:project_no body) "项目编号" 64 true)
                     :name (text! (:name body) "项目名称" 200 true)
                     :customer (text! (:customer body) "客户" 200 false)
                     :contract_no (text! (:contract_no body) "合同号" 100 false)
                     :manager_id (positive-id! (:manager_id body) "项目经理")
                     :dept_id (positive-id! (:dept_id body) "部门")
                     :start_date (date! (:start_date body) "开始日期")
                     :end_date (date! (:end_date body) "结束日期")
                     :sales_order_no (text! (:sales_order_no body) "关联销售订单号" 100 false)
                     :customer_delivery_date (date! (:customer_delivery_date body) "客户认可交期")
                     :procurement_cycle_days (let [v (:procurement_cycle_days body)]
                                               (cond (or (nil? v) (= "" v)) nil
                                                     (and (integer? v) (<= 0 v 3650)) v
                                                     (and (string? v) (re-matches #"[0-9]+" (str/trim v)))
                                                     (let [n (parse-long (str/trim v))]
                                                       (if (<= 0 n 3650) n (fail! 400 "采购周期须为 0-3650 的整数天")))
                                                     :else (fail! 400 "采购周期须为 0-3650 的整数天")))
                     :delivery_terms (text! (:delivery_terms body) "交付条件" 200 false)
                     :parent_project_id (let [v (:parent_project_id body)]
                                          (when (and (some? v) (not (str/blank? (str v))))
                                            (text! v "所属大项目群" 64 true)))
                     :project_level (or (not-empty (:project_level body)) "order")
                     :project_type (or (:project_type body) "equipment")))]
    (when-not (contains? #{"equipment" "line" "service" "new_product" "new_technology" "special_rd" "dept_affairs"} (:project_type m))
      (fail! 400 "项目类型必须为 equipment,line,service,new_product,new_technology,special_rd 或 dept_affairs"))
    (when-not (contains? #{"program" "order"} (:project_level m))
      (fail! 400 "项目层级必须为 program 或 order"))
    (when-let [pid (:parent_project_id m)]
      (let [parent (query-fn :pms/project {:project_id pid})]
        (when-not parent (fail! 400 "所属大项目群不存在"))
        (when (and (= "program" (:project_level m)) (not= "program" (:project_level parent)))
          (fail! 400 "大项目群只能挂接在另一大项目群下"))
        (when-not (= "program" (:project_level parent))
          (fail! 400 "所属父项目必须是 program (大项目群) 层级"))))
    (when (and (:start_date m) (:end_date m)
               (pos? (compare (:start_date m) (:end_date m))))
      (fail! 400 "结束日期不能早于开始日期"))
    (when-not (query-fn :pms/user {:user_id (:manager_id m)})
      (fail! 400 "项目经理不存在或已停用"))
    (when-not (query-fn :pms/dept {:dept_id (:dept_id m)})
      (fail! 400 "部门不存在或已停用"))
    (select-keys m project-fields)))


(defn version!
  "要求客户端携带当前版本,拒绝陈旧写入."
  [project version]
  (let [version (positive-id! version "版本号")]
    (when-not (= version (:version project))
      (fail! 409 "项目已被其他操作更新,请刷新后重试"))
    version))


(defn changed!
  "检查乐观锁写入结果."
  [count]
  (when-not (= 1 count) (fail! 409 "项目已被其他操作更新,请刷新后重试")))


(defn page-params!
  "校验并转换分页与筛选参数."
  [params]
  (let [page (positive-id! (or (:page params) 1) "页码")
        size (positive-id! (or (:size params) 10) "每页数量")
        status (not-empty (text! (:status params) "状态" 20 false))]
    (when (> size 100) (fail! 400 "每页数量不能超过 100"))
    (when (> page 1000000) (fail! 400 "页码超出允许范围"))
    (when (and status (not (statuses status))) (fail! 400 "无效项目状态"))
    {:page_size size :offset (* (dec page) size) :status status
     :q (not-empty (text! (:q params) "搜索内容" 200 false))}))
