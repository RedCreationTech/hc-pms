-- ══════════════════════════════════════════════════════════════════════
-- AI 工作台与统一工具调用审计 SQL (SQLite / MySQL 兼容)
-- ══════════════════════════════════════════════════════════════════════

-- ── LLM Provider 配置 ────────────────────────────────────────────────

-- :name list-ai-providers :? :*
-- :doc 查询全部模型提供方配置
SELECT provider_id, provider_name, provider_type, base_url, api_key, model,
       temperature, max_steps, confirm_write, system_prompt, is_active, status,
       create_by, create_time, update_by, update_time, remark
FROM biz_ai_provider
ORDER BY is_active DESC, provider_id ASC;

-- :name find-ai-provider-by-id :? :1
-- :doc 按 ID 查询模型提供方
SELECT provider_id, provider_name, provider_type, base_url, api_key, model,
       temperature, max_steps, confirm_write, system_prompt, is_active, status,
       create_by, create_time, update_by, update_time, remark
FROM biz_ai_provider
WHERE provider_id = :provider_id;

-- :name find-active-ai-provider :? :1
-- :doc 查询当前激活的模型提供方
SELECT provider_id, provider_name, provider_type, base_url, api_key, model,
       temperature, max_steps, confirm_write, system_prompt, is_active, status,
       remark
FROM biz_ai_provider
WHERE is_active = '1' AND status = '0'
ORDER BY provider_id ASC
LIMIT 1;

-- :name clear-active-ai-providers! :! :n
-- :doc 取消全部模型提供方的激活状态
UPDATE biz_ai_provider SET is_active = '0';

-- :name create-ai-provider! :! :n
-- :doc 新增模型提供方
INSERT INTO biz_ai_provider
  (provider_name, provider_type, base_url, api_key, model, temperature, max_steps,
   confirm_write, system_prompt, is_active, status, create_by, create_time, remark)
VALUES
  (:provider_name, :provider_type, :base_url, :api_key, :model, :temperature, :max_steps,
   :confirm_write, :system_prompt, :is_active, :status, :create_by, :now, :remark);

-- :name update-ai-provider! :! :n
-- :doc 更新模型提供方
UPDATE biz_ai_provider
SET provider_name = :provider_name,
    provider_type = :provider_type,
    base_url = :base_url,
    api_key = :api_key,
    model = :model,
    temperature = :temperature,
    max_steps = :max_steps,
    confirm_write = :confirm_write,
    system_prompt = :system_prompt,
    is_active = :is_active,
    status = :status,
    update_by = :update_by,
    update_time = :now,
    remark = :remark
WHERE provider_id = :provider_id;

-- :name delete-ai-provider! :! :n
-- :doc 删除模型提供方
DELETE FROM biz_ai_provider WHERE provider_id = :provider_id;

-- ── AI 工作台会话与消息 ──────────────────────────────────────────────

-- :name list-ai-sessions-by-user :? :*
-- :doc 查询当前用户的历史对话会话
SELECT session_id, user_id, title, provider_id, status, create_time, update_time
FROM biz_ai_session
WHERE user_id = :user_id AND status = '0'
ORDER BY update_time DESC, session_id DESC
LIMIT :limit;

-- :name find-ai-session-by-id :? :1
-- :doc 按 ID 查询对话会话
SELECT session_id, user_id, title, provider_id, status, create_time, update_time
FROM biz_ai_session
WHERE session_id = :session_id;

-- :name create-ai-session! :! :n
-- :doc 创建对话会话
INSERT INTO biz_ai_session (user_id, title, provider_id, status, create_time, update_time)
VALUES (:user_id, :title, :provider_id, '0', :now, :now);

-- :name update-ai-session-title! :! :n
-- :doc 更新对话标题与活跃时间
UPDATE biz_ai_session
SET title = :title, update_time = :now
WHERE session_id = :session_id;

-- :name touch-ai-session! :! :n
-- :doc 更新对话活跃时间
UPDATE biz_ai_session
SET update_time = :now
WHERE session_id = :session_id;

-- :name delete-ai-session! :! :n
-- :doc 删除对话会话
DELETE FROM biz_ai_session WHERE session_id = :session_id;

-- :name list-ai-messages-by-session :? :*
-- :doc 查询会话内全部消息
SELECT message_id, session_id, role, content, tool_calls_json, pending_action_json, create_time
FROM biz_ai_message
WHERE session_id = :session_id
ORDER BY message_id ASC;

-- :name find-ai-message-by-id :? :1
-- :doc 按 ID 查询单条消息
SELECT message_id, session_id, role, content, tool_calls_json, pending_action_json, create_time
FROM biz_ai_message
WHERE message_id = :message_id;

-- :name create-ai-message! :! :n
-- :doc 追加对话消息
INSERT INTO biz_ai_message (session_id, role, content, tool_calls_json, pending_action_json, create_time)
VALUES (:session_id, :role, :content, :tool_calls_json, :pending_action_json, :now);

-- :name update-ai-message-action! :! :n
-- :doc 更新消息中的待确认动作与执行记录
UPDATE biz_ai_message
SET content = :content,
    tool_calls_json = :tool_calls_json,
    pending_action_json = :pending_action_json
WHERE message_id = :message_id;

-- :name delete-ai-messages-by-session! :! :n
-- :doc 删除会话下全部消息
DELETE FROM biz_ai_message WHERE session_id = :session_id;

-- ── AI / MCP 工具调用审计日志 ────────────────────────────────────────

-- :name create-ai-tool-log! :! :n
-- :doc 写入工具调用审计日志
INSERT INTO biz_ai_tool_log
  (user_id, user_name, source, token_id, session_id, tool_name, risk_level,
   args_json, result_summary, status, error_msg, cost_ms, create_time)
VALUES
  (:user_id, :user_name, :source, :token_id, :session_id, :tool_name, :risk_level,
   :args_json, :result_summary, :status, :error_msg, :cost_ms, :now);

-- :name list-ai-tool-logs :? :*
-- :doc 分页查询 AI/MCP 工具调用审计日志
SELECT log_id, user_id, user_name, source, token_id, session_id, tool_name,
       risk_level, args_json, result_summary, status, error_msg, cost_ms, create_time
FROM biz_ai_tool_log
WHERE (CAST(:source AS CHAR) IS NULL OR source = :source)
  AND (CAST(:tool_name AS CHAR) IS NULL OR INSTR(tool_name, :tool_name) > 0)
  AND (CAST(:user_name AS CHAR) IS NULL OR INSTR(user_name, :user_name) > 0)
  AND (CAST(:status AS CHAR) IS NULL OR status = :status)
ORDER BY log_id DESC
LIMIT :page_size OFFSET :offset;

-- :name count-ai-tool-logs :? :1
-- :doc 统计 AI/MCP 工具调用审计日志总数
SELECT COUNT(*) AS total
FROM biz_ai_tool_log
WHERE (CAST(:source AS CHAR) IS NULL OR source = :source)
  AND (CAST(:tool_name AS CHAR) IS NULL OR INSTR(tool_name, :tool_name) > 0)
  AND (CAST(:user_name AS CHAR) IS NULL OR INSTR(user_name, :user_name) > 0)
  AND (CAST(:status AS CHAR) IS NULL OR status = :status);
