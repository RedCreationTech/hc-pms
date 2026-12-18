CREATE TABLE IF NOT EXISTS sys_api_token (
  token_id VARCHAR(36) PRIMARY KEY,
  user_id BIGINT NOT NULL,
  name VARCHAR(100) NOT NULL,
  token_prefix VARCHAR(24) NOT NULL,
  token_hash VARCHAR(64) NOT NULL UNIQUE,
  scope_mode VARCHAR(20) NOT NULL DEFAULT 'read_only',
  expires_at VARCHAR(32),
  last_used_at VARCHAR(32),
  revoked_at VARCHAR(32),
  created_at VARCHAR(32) NOT NULL
);
--;;
CREATE INDEX IF NOT EXISTS idx_sys_api_token_user ON sys_api_token(user_id);
--;;
CREATE INDEX IF NOT EXISTS idx_sys_api_token_hash ON sys_api_token(token_hash);
