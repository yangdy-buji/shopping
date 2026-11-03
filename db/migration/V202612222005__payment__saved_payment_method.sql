-- 切片 P A28（变更 iteration-4 #366）：一次性购买的已保存支付方式（支付“交互校验补充：一次性购买的已保存支付方式（G5）”）。
-- 平台只存渠道 Customer 与 PaymentMethod 的 ID、卡品牌、尾号、有效期与支付方式身份哈希，不存卡号（仍在 PCI SAQ A 范围）。
-- 只新建表与追加可空列（前向兼容）。

CREATE TABLE pay_customer (
  id                   BIGINT       NOT NULL PRIMARY KEY,
  payer_type           VARCHAR(8)   NOT NULL DEFAULT 'BUYER' COMMENT 'BUYER / SELLER',
  user_id              BIGINT       NOT NULL,
  provider             VARCHAR(32)  NOT NULL,
  channel_customer_id  VARCHAR(128) NOT NULL COMMENT 'Stripe Customer id（建 Customer 时不传邮箱、姓名）',
  created_at           DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_payer_provider (payer_type, user_id, provider),
  UNIQUE KEY uk_channel_customer (provider, channel_customer_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '付款方在渠道的客户';

CREATE TABLE saved_payment_method (
  id                  BIGINT       NOT NULL PRIMARY KEY,
  payer_type          VARCHAR(8)   NOT NULL DEFAULT 'BUYER',
  user_id             BIGINT       NOT NULL,
  provider            VARCHAR(32)  NOT NULL,
  channel_customer_id VARCHAR(128) NOT NULL,
  channel_pm_id       VARCHAR(128) NOT NULL COMMENT 'Stripe PaymentMethod id，不存卡号',
  method              VARCHAR(32)  NOT NULL COMMENT 'CARD / APPLE_PAY / GOOGLE_PAY',
  brand               VARCHAR(16)  NULL,
  last4               CHAR(4)      NULL,
  exp_month           TINYINT      NULL,
  exp_year            SMALLINT     NULL,
  fingerprint         VARCHAR(64)  NULL COMMENT '支付方式身份哈希（HMAC，同 pay_transaction.card_fingerprint），同一买家同一张卡去重',
  usage_scope         VARCHAR(16)  NOT NULL COMMENT 'ON_SESSION / OFF_SESSION',
  is_default          TINYINT      NOT NULL DEFAULT 0,
  subscription_in_use INT          NOT NULL DEFAULT 0 COMMENT '被有效订阅占用的数量（二期订阅维护）',
  status              VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / DETACHED / EXPIRED',
  source_txn_no       VARCHAR(32)  NULL COMMENT '保存自哪笔支付尝试',
  created_at          DATETIME(3)  NOT NULL,
  updated_at          DATETIME(3)  NOT NULL,
  version             INT          NOT NULL DEFAULT 0,
  UNIQUE KEY uk_channel_pm (provider, channel_pm_id),
  KEY idx_payer_status (payer_type, user_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '已保存的支付方式';

ALTER TABLE pay_transaction
  ADD COLUMN saved_method_id     BIGINT       NULL COMMENT '使用已保存的支付方式时填 saved_payment_method.id',
  ADD COLUMN setup_future_usage  VARCHAR(16)  NULL COMMENT 'ON_SESSION（保存本次的卡）/ OFF_SESSION（订阅，二期）',
  ADD COLUMN channel_customer_id VARCHAR(128) NULL COMMENT '保存卡或使用已保存的卡时的渠道 Customer';
