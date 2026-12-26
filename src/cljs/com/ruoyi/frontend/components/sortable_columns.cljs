(ns com.ruoyi.frontend.components.sortable-columns
  "表格列的通用增强: 点击列名排序.

   antd Table 的 sorter 传函数时是「前端排序」: 只排当前页, 不发请求.
   列表本身是服务端分页的, 跨页全量排序需要后端支持 sort 参数, 当前先满足
   「列头能点, 能按列排」这个可见诉求.")

(defn- numeric?
  [^js s]
  (boolean (and (seq s) (re-matches #"-?\d+(\.\d+)?" s))))

(defn- compare-values
  "数字列按数值比, 其余按字符串比, 空值排最后."
  [a b]
  (let [sa (str (or a ""))
        sb (str (or b ""))]
    (cond
      (and (empty? sa) (empty? sb)) 0
      (empty? sa) 1
      (empty? sb) -1
      (and (numeric? sa) (numeric? sb))
      (compare (js/parseFloat sa) (js/parseFloat sb))
      :else (compare sa sb))))

(defn- column-sorter
  "按 dataIndex 取记录里的值做比较; antd 调用时 a/b 是原始 record."
  [data-index]
  (fn [a b]
    (compare-values (aget a data-index) (aget b data-index))))

(defn add-sorters
  "给带 dataIndex 的列补客户端排序函数(sorter 取记录里的值做比较); 操作列与
   已带 sorter 的列不动. columns 可以是 cljs 向量(元素 map)或 JS 数组(元素 #js 对象),
   返回与输入同类型的列集合 -- antd/table 的包装层用它实现「点表头排序」开箱可用.

   注意: 这是当前页的客户端排序; 列表是服务端分页的, 跨页全量排序需要后端支持
   order 参数."
  [columns]
  (let [cols (array-seq (clj->js columns))]
    (mapv (fn [col]
            (let [di (if (map? col) (:dataIndex col) (aget col "dataIndex"))
                  existing (if (map? col) (:sorter col) (aget col "sorter"))]
              (cond
                ;; 没有数据列(操作列)跳过; 已有自定义/函数 sorter 的不覆盖
                (or (nil? di) (false? existing) (fn? existing)) col
                ;; :sorter true 是 antd 的服务端排序模式, 没有 onChange 配合就是死的, 换成客户端排序
                (map? col) (assoc col :sorter (column-sorter (name di)))
                :else (js/Object.assign #js {} col #js {:sorter (column-sorter di)}))))
          cols)))
