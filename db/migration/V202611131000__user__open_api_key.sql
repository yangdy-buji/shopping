-- 归属：user（open-auth：开放接口与 MCP 的商家 API Key，一期；设计“用户、商家与权限”开放平台应用与授权）。
CREATE TABLE open_api_key (
  id           BIGINT       NOT NULL PRIMARY KEY,
  seller_id    BIGINT       NOT NULL,
  name         VARCHAR(128) NOT NULL,
  key_prefix   VARCHAR(16)  NOT NULL COMMENT '明文前缀，如 yy_live_ab12cd34，用于定位与展示',
  key_hash     CHAR(64)     NOT NULL COMMENT 'HMAC-SHA256（服务端密钥），不存明文',
  scopes       JSON         NOT NULL COMMENT 'listing:read / listing:write / listing:publish',
  status       VARCHAR(16)  NOT NULL COMMENT 'ACTIVE / REVOKED / EXPIRED',
  expires_at   DATETIME(3)  NULL,
  last_used_at DATETIME(3)  NULL,
  created_by   BIGINT       NOT NULL,
  revoked_by   BIGINT       NULL,
  rotated_from BIGINT       NULL     COMMENT '轮换产生的新 Key 指向旧 Key',
  version      INT          NOT NULL DEFAULT 0,
  created_at   DATETIME(3)  NOT NULL,
  updated_at   DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_prefix (key_prefix),
  KEY idx_seller (seller_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '开放接口 API Key（一期）';
