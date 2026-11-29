(ns com.ruoyi.domain.system.config
  "参数配置领域服务."
  (:require
    [com.ruoyi.domain.system.crud :as crud]))


(defn list-configs
  "查询参数配置列表."
  [svc params]
  (crud/list! svc :list-configs
              {:config_name nil :config_key nil :config_type nil}
              params))


(defn find-config-by-id
  "根据ID查询配置."
  [svc config-id]
  (crud/find! svc :find-config-by-id :config_id config-id))


(defn find-config-by-key
  "根据键名查询配置值."
  [svc config-key]
  (crud/find! svc :find-config-by-key :config_key config-key))


(defn create-config!
  "创建参数配置."
  [svc params]
  (crud/create! svc :create-config!
                {:config_name nil :config_key nil :config_value nil
                 :config_type nil :remark nil :create_by nil}
                params))


(defn update-config!
  "更新参数配置."
  [svc params]
  (crud/update! svc :update-config!
                {:config_id nil :config_name nil :config_key nil :config_value nil
                 :config_type nil :remark nil :update_by nil}
                params))


(defn delete-config!
  "删除参数配置."
  [svc config-id]
  (crud/delete! svc :delete-config! :config_id config-id))