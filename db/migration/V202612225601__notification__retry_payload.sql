-- 归属：notification。同步发送的重发载荷（变更 iteration-5 #453）：地址与变量 AES-GCM 加密，到终态或到期即删。
-- 明文列只有发送日志的幂等键；验证码不进这张表。
CREATE TABLE notification_retry_payload (
  event_id         VARCHAR(64)  NOT NULL COMMENT '同步发送的请求号，与发送日志幂等键一致',
  template_code    VARCHAR(64)  NOT NULL,
  channel          VARCHAR(16)  NOT NULL,
  recipient_type   VARCHAR(16)  NOT NULL,
  recipient_id     BIGINT       NOT NULL,
  priority         TINYINT      NOT NULL DEFAULT 0 COMMENT '1：隐私回执，先重投、尝试更久',
  payload_cipher   MEDIUMBLOB   NOT NULL COMMENT '地址与模板变量的密文',
  next_attempt_at  DATETIME(3)  NOT NULL,
  expires_at       DATETIME(3)  NOT NULL,
  created_at       DATETIME(3)  NOT NULL,
  PRIMARY KEY (event_id, template_code, channel, recipient_type, recipient_id),
  KEY idx_due (next_attempt_at),
  KEY idx_expires (expires_at),
  KEY idx_recipient (recipient_type, recipient_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '同步发送重发载荷（密文），短期存在';
