(ns com.ruoyi.frontend.components.form-dependencies
  "把表单字段值交给自定义控件.

  Ant Design 的 Form.Item 只接受单个元素子节点, 由它注入 value/onChange;
  自定义控件若在渲染时直接读 form.getFieldValue, 字段变化不会触发重渲染.
  这里把 Form.Item 注入的 value/onChange 原样转交自定义控件, 通用包装保证 Form.Item 拿到的是元素而非函数."
  (:require
    [com.ruoyi.frontend.antd :as antd]))


(defn- select-control
  "自定义控件包装: 把 Form.Item 注入的 value/onChange 转交给 child.

  child 可以是函数 (直接调用) 或元素 (以 props 覆盖), Form.Item 要求子节点是单个元素,
  因此这里始终返回元素形式."
  [child]
  (fn [props]
    (let [values (js->clj props :keywordize-keys true)]
      (if (fn? child)
        (child (dissoc values :value))
        (into (with-meta child nil) [(dissoc values :value)])))))


(defn form-field
  "渲染带 name 的 Form.Item, 内部使用 (:child props) 作为控件.

  child 为控件元素 (如 [antd/input ...]) 时保持元素方式, 交给 Form.Item 注入 value/onChange;
  child 为函数时用 select-control 包装 (函数本身会被 React 当作渲染函数, 不能直接作子节点).
  其余 props 全部透传给 Form.Item (:label :name :rules :style 等)."
  [{:keys [child] :as props}]
  (into [antd/form-item (dissoc props :child)]
        [(if (fn? child) (select-control child) child)]))
