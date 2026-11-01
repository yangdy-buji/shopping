-- 归属：user（风控 risk 模块，迭代 2 最小版：黑名单 + 频率规则；设计“用户、商家与权限 / 风控”与专题“防恶意占库存与限购”）。
-- 与设计的差异见 docs/design-changes/iteration-2.md #70：value_hash 为 HMAC-SHA256；risk_decision 不分区，由每日任务清理 90 天前记录。
CREATE TABLE risk_decision (
  id                BIGINT        NOT NULL PRIMARY KEY,
  scene             VARCHAR(32)   NOT NULL COMMENT 'SEND_OTP / SIGN_UP / SUBMIT_ORDER / CONFIRM_PAYMENT / ORDER_ADDRESS_CHANGE / CLAIM_COUPON / REDEEM_CODE',
  actor_type        VARCHAR(16)   NOT NULL COMMENT 'BUYER / VISITOR',
  actor_id          VARCHAR(64)   NOT NULL,
  decision          VARCHAR(16)   NOT NULL COMMENT 'ALLOW / CHALLENGE / BLOCK',
  reasons           JSON          NOT NULL COMMENT '原因码列表，如 ["VELOCITY_IP","BLOCKLIST_EMAIL_DOMAIN"]',
  score             INT           NOT NULL DEFAULT 0,
  ip                VARCHAR(45)   NULL,
  device_id         VARCHAR(64)   NULL,
  biz_no            VARCHAR(64)   NULL COMMENT '关联的父单号等',
  challenge_passed  TINYINT       NULL COMMENT 'CHALLENGE 后是否通过（迭代 2 未启用人机验证，恒为空）',
  request_id        VARCHAR(64)   NOT NULL,
  created_at        DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_request (request_id),
  KEY idx_actor (actor_id, created_at),
  KEY idx_scene (scene, decision, created_at),
  KEY idx_created (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '风控判定记录，保留 90 天（risk.purge-decisions 每日清理）';

CREATE TABLE risk_blocklist (
  id             BIGINT        NOT NULL PRIMARY KEY,
  type           VARCHAR(16)   NOT NULL COMMENT 'ACCOUNT / EMAIL_DOMAIN / ADDRESS / DEVICE / IP / CARD',
  value_hash     CHAR(64)      NOT NULL COMMENT 'HMAC-SHA256(type:规范化值)，不存明文',
  value_display  VARCHAR(128)  NOT NULL COMMENT '脱敏展示值，如 *** MAIN ST *** CA',
  reason         VARCHAR(255)  NOT NULL,
  source         VARCHAR(16)   NOT NULL COMMENT 'MANUAL / AUTO',
  expires_at     DATETIME(3)   NULL     COMMENT '到期读时判定失效',
  status         VARCHAR(16)   NOT NULL COMMENT 'ACTIVE / REMOVED',
  created_by     BIGINT        NULL,
  removed_by     BIGINT        NULL,
  version        INT           NOT NULL DEFAULT 0,
  created_at     DATETIME(3)   NOT NULL,
  updated_at     DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_type_value (type, value_hash),
  KEY idx_type_status (type, status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '六类黑名单';

CREATE TABLE risk_config (
  config_key   VARCHAR(64)   NOT NULL PRIMARY KEY COMMENT '如 velocity.SEND_OTP、assess.timeout-ms',
  config_value JSON          NOT NULL,
  updated_by   BIGINT        NOT NULL,
  updated_at   DATETIME(3)   NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '风控与限购阈值，运营后台维护；表中无记录时用代码默认值';
