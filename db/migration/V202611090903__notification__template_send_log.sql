-- 归属：notification（通知模板、发送日志、抑制名单）。事件到模板的映射（event_template_mapping）随事件驱动通知在后续迭代加入。
CREATE TABLE notification_template (
  id            BIGINT       NOT NULL PRIMARY KEY,
  template_code VARCHAR(64)  NOT NULL,
  channel       VARCHAR(16)  NOT NULL COMMENT 'EMAIL / SMS / INBOX',
  locale        VARCHAR(16)  NOT NULL DEFAULT 'en-US',
  category      VARCHAR(16)  NOT NULL COMMENT 'TRANSACTIONAL / MARKETING / OPS',
  subject       VARCHAR(255) NULL,
  body          TEXT         NOT NULL COMMENT '正文，变量用 {{name}}',
  version       INT          NOT NULL DEFAULT 1,
  status        VARCHAR(16)  NOT NULL COMMENT 'DRAFT / ACTIVE / RETIRED',
  updated_by    BIGINT       NULL,
  created_at    DATETIME(3)  NOT NULL,
  updated_at    DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_code_channel_locale_ver (template_code, channel, locale, version)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '通知模板';

CREATE TABLE notification_send_log (
  id               BIGINT       NOT NULL PRIMARY KEY,
  message_no       VARCHAR(32)  NOT NULL,
  event_id         VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '同步发送时为请求号',
  template_code    VARCHAR(64)  NOT NULL,
  template_version INT          NOT NULL,
  channel          VARCHAR(16)  NOT NULL,
  recipient_type   VARCHAR(16)  NOT NULL,
  recipient_id     BIGINT       NOT NULL,
  address_hash     CHAR(64)     NOT NULL COMMENT '邮箱或手机号的 SHA-256',
  status           VARCHAR(16)  NOT NULL COMMENT 'PENDING / SENT / DELIVERED / BOUNCED / FAILED / SUPPRESSED',
  provider         VARCHAR(32)  NOT NULL DEFAULT '',
  provider_msg_id  VARCHAR(128) NOT NULL DEFAULT '',
  error_code       VARCHAR(64)  NOT NULL DEFAULT '',
  retry_count      INT          NOT NULL DEFAULT 0,
  created_at       DATETIME(3)  NOT NULL,
  updated_at       DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_message_no (message_no),
  UNIQUE KEY uk_idem (event_id, template_code, channel, recipient_type, recipient_id),
  KEY idx_recipient (recipient_type, recipient_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '发送日志，不存正文';

CREATE TABLE suppression_list (
  channel      VARCHAR(16) NOT NULL,
  address_hash CHAR(64)    NOT NULL,
  reason       VARCHAR(16) NOT NULL COMMENT 'HARD_BOUNCE / COMPLAINT / STOP / MANUAL',
  scope        VARCHAR(16) NOT NULL DEFAULT 'MARKETING' COMMENT 'MARKETING / ALL',
  created_at   DATETIME(3) NOT NULL,
  PRIMARY KEY (channel, address_hash)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '抑制名单';

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (1, 'AUTH_OTP', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your Yuanyuan verification code: {{code}}',
   'Your verification code is {{code}}.\n\nIt expires in 10 minutes. If you did not request this code, you can ignore this email.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (2, 'AUTH_NEW_DEVICE', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'New sign-in to your Yuanyuan account',
   'Your account was just signed in on {{device}}.\n\nIf this was you, no action is needed. If it was not you, sign out that device now: {{revokeUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3, 'AUTH_SOCIAL_BOUND', 'EMAIL', 'en-US', 'TRANSACTIONAL', '{{provider}} sign-in added to your Yuanyuan account',
   'You can now sign in with {{provider}}. If you did not do this, contact support right away.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
