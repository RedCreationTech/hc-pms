(ns com.ruoyi.domain.system.crud
  "系统模块 (字典/参数/岗位/菜单/角色...) CRUD 共用的查询装配.
  这些服务的用途就是把 HTTP 参数送进具体 SQL 查询, 差别只在查询关键字.
  缺省字段补 nil 是为了让 SQL 的可选条件写成 'xxx IS NULL OR ...' 时
  不因缺键而报错, 调用方给的值始终覆盖默认值."
  (:require
    [com.ruoyi.infra.db :as db]))


(defn fill
  "用 defaults 补全 params 里缺失的键. params 为 nil 时视作空 map."
  [defaults params]
  (merge defaults params))


(defn list!
  "按 query 查询列表, 用 defaults 补全缺失的过滤字段."
  [{:keys [query-fn]} query defaults params]
  (query-fn query (fill defaults params)))


(defn create!
  "在同一事务中插入并返回自增 id, 用 defaults 补全缺失字段."
  [{:keys [query-fn db]} query defaults params]
  (db/insert-and-get-id! query-fn db query (fill defaults params)))


(defn update!
  "按 query 更新, 用 defaults 补全缺失字段."
  [{:keys [query-fn]} query defaults params]
  (query-fn query (fill defaults params)))


(defn find!
  "按 id 查询单条记录, 参数形状为 {id-key id}."
  [{:keys [query-fn]} query id-key id]
  (query-fn query {id-key id}))


(defn delete!
  "按 id 删除单条记录, 参数形状为 {id-key id}."
  [{:keys [query-fn]} query id-key id]
  (query-fn query {id-key id}))