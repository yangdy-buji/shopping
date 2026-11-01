-- 归属：channel-payment（契约 PaymentWebhookApi，设计变更 iteration-2 #19；设计写在 web-hook 的 webhook_inbox，事件只能由渠道模块构造，收件箱随之归渠道模块）。
-- 原文可能含账单地址、邮箱，以 AES-GCM 密文保存（shop.security.data-key），只用于排障。
CREATE TABLE payment_webhook_inbox (
  id               BIGINT        NOT NULL PRIMARY KEY,
  provider         VARCHAR(32)   NOT NULL,
  channel_event_id VARCHAR(128)  NOT NULL COMMENT '渠道事件 ID（Stripe evt_…）',
  raw_type         VARCHAR(128)  NOT NULL COMMENT '渠道原始事件名',
  standard_type    VARCHAR(64)   NULL     COMMENT '标准事件类型；不关心的事件为空',
  payload_enc      MEDIUMTEXT    NOT NULL COMMENT '原始请求体密文',
  status           VARCHAR(16)   NOT NULL COMMENT 'PUBLISHED / IGNORED',
  received_at      DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_provider_event (provider, channel_event_id),
  KEY idx_received (received_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '支付渠道 webhook 收件箱（验签后落库，按事件 ID 去重）';
