(ns com.ruoyi.frontend.components.time-format
  "ISO 时间串的统一展示.

   Flowable 与部分接口给的是 ISO 串 (2026-11-25T02:11:17.580Z), 而项目其它流程页
   统一展示 'YYYY-MM-DD HH:mm:ss'. 这里收敛成一个函数, 避免同一个产品里并存两套时间口径.")

(defn- pad
  [n]
  (str (when (< n 10) "0") n))


(defn- normalize-utc
  "数据库 CURRENT_TIMESTAMP (SQLite/MySQL) 均存储为无时区后缀的 UTC 串 'YYYY-MM-DD HH:mm:ss',
   统一补齐 T 与 Z 后交由 js/Date 换算为浏览器本地时区."
  [s]
  (if (re-matches #"^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}(\.\d+)?$" s)
    (str (.replace s " " "T") "Z")
    s))


(defn fmt-time
  "把 ISO 或数据库 UTC 时间串格式化为本地 'YYYY-MM-DD HH:mm:ss'. 非法或非字符串原样返回."
  [v]
  (if (string? v)
    (let [d (js/Date. (normalize-utc v))]
      (if (js/isNaN (.getTime d))
        v
        (str (.getFullYear d) "-" (pad (inc (.getMonth d))) "-" (pad (.getDate d)) " "
             (pad (.getHours d)) ":" (pad (.getMinutes d)) ":" (pad (.getSeconds d)))))
    v))