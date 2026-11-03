-- 归属：user（风控：退款滥用按合并身份统计；用户“风控”退款风险“按合并身份（账号、地址、支付方式身份、设备）维护”；
-- 一期收尾 A7，设计变更 iteration-4 #323）。
-- 风控判定（RiskApi.assess）时把买家账号与本次请求的地址 / 设备 / 支付方式身份哈希（与同类黑名单 value_hash 相同的 HMAC）登记为关联；
-- 退款风险读时按关联取同一身份下的其他账号合并计数。只存 HMAC，不存原值；保留 365 天（按 last_seen_at 清理）。
CREATE TABLE risk_identity_link (
  identity_type  VARCHAR(16)  NOT NULL COMMENT 'ADDRESS / DEVICE / CARD',
  identity_hash  CHAR(64)     NOT NULL COMMENT 'HMAC，同 risk_blocklist.value_hash',
  user_id        BIGINT       NOT NULL,
  first_seen_at  DATETIME(3)  NOT NULL,
  last_seen_at   DATETIME(3)  NOT NULL,
  PRIMARY KEY (identity_type, identity_hash, user_id),
  KEY idx_user (user_id),
  KEY idx_last_seen (last_seen_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '风控合并身份关联（只存哈希）';
