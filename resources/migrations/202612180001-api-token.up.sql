CREATE TABLE IF NOT EXISTS sys_api_token (
  token_id VARCHAR(36) NOT NULL PRIMARY KEY,
  user_id BIGINT NOT NULL,
  name VARCHAR(100) NOT NULL,
  token_prefix VARCHAR(24) NOT NULL,
  token_hash VARCHAR(64) NOT NULL UNIQUE,
  scope_mode VARCHAR(20) NOT NULL DEFAULT 'read_only',
  expires_at VARCHAR(32) DEFAULT NULL,
  last_used_at VARCHAR(32) DEFAULT NULL,
  revoked_at VARCHAR(32) DEFAULT NULL,
  created_at VARCHAR(32) NOT NULL,
  KEY idx_sys_api_token_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
