-- AI 工作台与统一工具调用审计表 (MySQL)
-- 复用 sys_api_token 管理外部 MCP 个人访问令牌 (hcpms_pat_*)

CREATE TABLE IF NOT EXISTS biz_ai_provider (
  provider_id   BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  provider_name VARCHAR(128) NOT NULL DEFAULT '',
  provider_type VARCHAR(32) NOT NULL DEFAULT 'openai',
  base_url      VARCHAR(500) NOT NULL DEFAULT '',
  api_key       TEXT,
  model         VARCHAR(128) NOT NULL DEFAULT '',
  temperature   VARCHAR(16) NOT NULL DEFAULT '0.2',
  max_steps     INTEGER NOT NULL DEFAULT 6,
  confirm_write CHAR(1) NOT NULL DEFAULT '1',
  system_prompt TEXT,
  is_active     CHAR(1) NOT NULL DEFAULT '0',
  status        CHAR(1) NOT NULL DEFAULT '0',
  create_by     VARCHAR(64) NOT NULL DEFAULT '',
  create_time   VARCHAR(32),
  update_by     VARCHAR(64) NOT NULL DEFAULT '',
  update_time   VARCHAR(32),
  remark        VARCHAR(500) NOT NULL DEFAULT ''
);
--;;
CREATE TABLE IF NOT EXISTS biz_ai_session (
  session_id  BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  user_id     BIGINT NOT NULL,
  title       VARCHAR(255) NOT NULL DEFAULT '新对话',
  provider_id BIGINT,
  status      CHAR(1) NOT NULL DEFAULT '0',
  create_time VARCHAR(32),
  update_time VARCHAR(32)
);
--;;
CREATE INDEX idx_ai_session_user ON biz_ai_session(user_id);
--;;
CREATE TABLE IF NOT EXISTS biz_ai_message (
  message_id          BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  session_id          BIGINT NOT NULL,
  role                VARCHAR(32) NOT NULL DEFAULT 'user',
  content             LONGTEXT,
  tool_calls_json     LONGTEXT,
  pending_action_json LONGTEXT,
  create_time         VARCHAR(32)
);
--;;
CREATE INDEX idx_ai_message_session ON biz_ai_message(session_id);
--;;
CREATE TABLE IF NOT EXISTS biz_ai_tool_log (
  log_id         BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  user_id        BIGINT,
  user_name      VARCHAR(64) NOT NULL DEFAULT '',
  source         VARCHAR(32) NOT NULL DEFAULT 'workbench',
  token_id       VARCHAR(64),
  session_id     BIGINT,
  tool_name      VARCHAR(128) NOT NULL DEFAULT '',
  risk_level     VARCHAR(16) NOT NULL DEFAULT 'read',
  args_json      LONGTEXT,
  result_summary TEXT,
  status         CHAR(1) NOT NULL DEFAULT '0',
  error_msg      TEXT,
  cost_ms        INTEGER NOT NULL DEFAULT 0,
  create_time    VARCHAR(32)
);
--;;
CREATE INDEX idx_ai_tool_log_user ON biz_ai_tool_log(user_id);
--;;
CREATE INDEX idx_ai_tool_log_tool ON biz_ai_tool_log(tool_name);
--;;
CREATE INDEX idx_ai_tool_log_source ON biz_ai_tool_log(source);
--;;
INSERT IGNORE INTO biz_ai_provider
  (provider_id, provider_name, provider_type, base_url, api_key, model, temperature, max_steps, confirm_write, system_prompt, is_active, status, create_by, create_time, remark)
VALUES
  (1, '内置自然语言引擎（免密钥开箱即用）', 'builtin', '', '', 'builtin-intent-v1', '0.2', 6, '1', '', '1', '0', 'admin', '2026-12-22 00:00:00', '无需外部 API Key，直接支持常见 PMS 项目查询、风险/问题登记与工时辅助');
