-- 归属：user（用户“账号安全与找回”：更换邮箱须先验证原邮箱再验证新邮箱，完成后通知原邮箱、7 天内可一键撤销）。
-- 一期收尾 A2，设计变更 iteration-4 #314、#315。新旧邮箱只存 AES-GCM 密文（SecretCipher），new_email_hash 供占用检查；
-- 撤销令牌只存 SHA-256。保留 30 天（撤销窗口 7 天之后），注销时删除。
CREATE TABLE email_change_request (
  id                 BIGINT          NOT NULL PRIMARY KEY,
  change_no          VARCHAR(32)     NOT NULL,
  user_id            BIGINT          NOT NULL,
  status             VARCHAR(16)     NOT NULL COMMENT 'PENDING_OLD / PENDING_NEW / COMPLETED / REVERTED',
  old_email_cipher   VARBINARY(1024) NOT NULL,
  new_email_cipher   VARBINARY(1024) NULL,
  new_email_hash     CHAR(64)        NULL,
  old_challenge_id   BIGINT          NULL,
  new_challenge_id   BIGINT          NULL,
  revert_token_hash  CHAR(64)        NULL,
  revert_expires_at  DATETIME(3)     NULL,
  expires_at         DATETIME(3)     NOT NULL COMMENT '流程截止（发起后 30 分钟）',
  completed_at       DATETIME(3)     NULL,
  reverted_at        DATETIME(3)     NULL,
  version            INT             NOT NULL DEFAULT 0,
  created_at         DATETIME(3)     NOT NULL,
  updated_at         DATETIME(3)     NOT NULL,
  UNIQUE KEY uk_change_no (change_no),
  UNIQUE KEY uk_revert_token (revert_token_hash),
  KEY idx_user_created (user_id, created_at),
  KEY idx_created (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '更换邮箱流程与撤销';
