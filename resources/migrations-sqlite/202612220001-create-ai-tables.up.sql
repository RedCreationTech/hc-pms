-- AI 工作台与统一工具调用审计表 (SQLite)
-- 复用 sys_api_token 管理外部 MCP 个人访问令牌 (hcpms_pat_*)

CREATE TABLE IF NOT EXISTS biz_ai_provider (
  provider_id   INTEGER PRIMARY KEY AUTOINCREMENT,
  provider_name TEXT NOT NULL DEFAULT '',
  provider_type TEXT NOT NULL DEFAULT 'openai',
  base_url      TEXT NOT NULL DEFAULT '',
  api_key       TEXT NOT NULL DEFAULT '',
  model         TEXT NOT NULL DEFAULT '',
  temperature   TEXT NOT NULL DEFAULT '0.2',
  max_steps     INTEGER NOT NULL DEFAULT 6,
  confirm_write CHAR(1) NOT NULL DEFAULT '1',
  system_prompt TEXT,
  is_active     CHAR(1) NOT NULL DEFAULT '0',
  status        CHAR(1) NOT NULL DEFAULT '0',
  create_by     TEXT NOT NULL DEFAULT '',
  create_time   TEXT,
  update_by     TEXT NOT NULL DEFAULT '',
  update_time   TEXT,
  remark        TEXT NOT NULL DEFAULT ''
);
--;;
CREATE TABLE IF NOT EXISTS biz_ai_session (
  session_id  INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id     INTEGER NOT NULL,
  title       TEXT NOT NULL DEFAULT '新对话',
  provider_id INTEGER,
  status      CHAR(1) NOT NULL DEFAULT '0',
  create_time TEXT,
  update_time TEXT
);
--;;
CREATE INDEX IF NOT EXISTS idx_ai_session_user ON biz_ai_session(user_id);
--;;
CREATE TABLE IF NOT EXISTS biz_ai_message (
  message_id          INTEGER PRIMARY KEY AUTOINCREMENT,
  session_id          INTEGER NOT NULL,
  role                TEXT NOT NULL DEFAULT 'user',
  content             TEXT,
  tool_calls_json     TEXT,
  pending_action_json TEXT,
  create_time         TEXT
);
--;;
CREATE INDEX IF NOT EXISTS idx_ai_message_session ON biz_ai_message(session_id);
--;;
CREATE TABLE IF NOT EXISTS biz_ai_tool_log (
  log_id         INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id        INTEGER,
  user_name      TEXT NOT NULL DEFAULT '',
  source         TEXT NOT NULL DEFAULT 'workbench',
  token_id       TEXT,
  session_id     INTEGER,
  tool_name      TEXT NOT NULL DEFAULT '',
  risk_level     TEXT NOT NULL DEFAULT 'read',
  args_json      TEXT,
  result_summary TEXT,
  status         CHAR(1) NOT NULL DEFAULT '0',
  error_msg      TEXT,
  cost_ms        INTEGER NOT NULL DEFAULT 0,
  create_time    TEXT
);
--;;
CREATE INDEX IF NOT EXISTS idx_ai_tool_log_user ON biz_ai_tool_log(user_id);
--;;
CREATE INDEX IF NOT EXISTS idx_ai_tool_log_tool ON biz_ai_tool_log(tool_name);
--;;
CREATE INDEX IF NOT EXISTS idx_ai_tool_log_source ON biz_ai_tool_log(source);
--;;
INSERT OR IGNORE INTO biz_ai_provider
  (provider_id, provider_name, provider_type, base_url, api_key, model, temperature, max_steps, confirm_write, system_prompt, is_active, status, create_by, create_time, remark)
VALUES
  (1, '内置自然语言引擎（免密钥开箱即用）', 'builtin', '', '', 'builtin-intent-v1', '0.2', 6, '1', '', '1', '0', 'admin', '2026-12-22 00:00:00', '无需外部 API Key，直接支持常见 PMS 项目查询、风险/问题登记与工时辅助');
