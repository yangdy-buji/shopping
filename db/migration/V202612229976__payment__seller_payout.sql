-- 归属：payment。多商家美国站（iteration-5 #1068）：商家在渠道的收款账户，以及平台转给商家、撤回的记录。新表（前向兼容）。
-- 商家的身份材料与银行账户由渠道的开户页收集，这里只存渠道账户号与状态。

CREATE TABLE pay_seller_account (
  seller_id          BIGINT        NOT NULL PRIMARY KEY,
  provider           VARCHAR(32)   NOT NULL COMMENT '支付提供方（stripe）',
  channel_account_id VARCHAR(64)   NOT NULL,
  status             VARCHAR(16)   NOT NULL COMMENT 'ONBOARDING 资料没交齐 / REVIEWING 渠道审核中 / ACTIVE 可收款 / DISABLED 停用',
  requirements       VARCHAR(1000) NOT NULL DEFAULT '' COMMENT '渠道还要补的资料名称，逗号分隔',
  checked_at         DATETIME(3)   NOT NULL COMMENT '最近一次向渠道核对的时间',
  created_at         DATETIME(3)   NOT NULL,
  updated_at         DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_channel_account (provider, channel_account_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '商家收款账户';

CREATE TABLE pay_seller_transfer (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  transfer_no        VARCHAR(32)   NOT NULL,
  kind               VARCHAR(16)   NOT NULL COMMENT 'TRANSFER 转给商家 / REVERSAL 撤回',
  request_no         VARCHAR(64)   NOT NULL COMMENT '幂等号：转账为结算单号，撤回为调用方给的请求号',
  biz_no             VARCHAR(32)   NOT NULL COMMENT '结算单号',
  seller_id          BIGINT        NOT NULL,
  provider           VARCHAR(32)   NOT NULL,
  channel_account_id VARCHAR(64)   NOT NULL,
  source_channel_id  VARCHAR(64)   NULL COMMENT '撤回时原转账的渠道单号',
  amount             DECIMAL(18,2) NOT NULL,
  currency           CHAR(3)       NOT NULL,
  status             VARCHAR(16)   NOT NULL COMMENT 'PENDING 处理中（含结果未知）/ DONE / FAILED 渠道明确拒绝，可再试',
  attempt            INT           NOT NULL DEFAULT 1 COMMENT '渠道明确拒绝后加一，进幂等键',
  sends              INT           NOT NULL DEFAULT 0 COMMENT '发送次数；大于 0 时再发前先向渠道查有没有已成功的',
  lease_until        DATETIME(3)   NULL COMMENT '发送租约，防止并发发送',
  channel_id         VARCHAR(64)   NULL COMMENT '成功后的渠道单号',
  fail_code          VARCHAR(64)   NULL,
  created_by         BIGINT        NOT NULL DEFAULT 0 COMMENT '0 为定时任务',
  finished_at        DATETIME(3)   NULL,
  created_at         DATETIME(3)   NOT NULL,
  updated_at         DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_transfer_no (transfer_no),
  UNIQUE KEY uk_request (kind, request_no),
  KEY idx_biz (biz_no),
  KEY idx_seller (seller_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '转给商家与撤回';
