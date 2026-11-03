-- 切片 P A18（变更 iteration-4 #363–#365）：渠道日对账。归属 payment（设计 payment_db：settlement_batch / settlement_line / reconcile_diff）。
-- 每天 UTC 03:00 拉取前一 UTC 日的渠道余额交易（Stripe Balance Transactions），按 (provider, channel_ref, type) 与 pay_flow 逐笔比对；
-- 跨日时点差先置 PENDING_NEXT_DAY 次日复核，仍不一致转 OPEN 进待办；手工处置双人复核（复核人 ≠ 发起人）。

CREATE TABLE settlement_batch (
  id            BIGINT       NOT NULL PRIMARY KEY,
  provider      VARCHAR(32)  NOT NULL,
  settle_date   DATE         NOT NULL COMMENT '渠道报表按 UTC 日切',
  line_count    INT          NOT NULL DEFAULT 0,
  status        VARCHAR(16)  NOT NULL COMMENT 'FETCHING / FETCHED / RECONCILED / FAILED',
  diff_count    INT          NOT NULL DEFAULT 0 COMMENT '本批新产生的待人工差异（OPEN + PENDING_NEXT_DAY）',
  auto_count    INT          NOT NULL DEFAULT 0 COMMENT '本批自动补单数（漏处理的渠道事件、漏记的手续费）',
  fail_code     VARCHAR(64)  NULL,
  fetched_at    DATETIME(3)  NULL,
  reconciled_at DATETIME(3)  NULL,
  created_at    DATETIME(3)  NOT NULL,
  updated_at    DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_provider_date (provider, settle_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '渠道日结算批次';

CREATE TABLE settlement_line (
  id             BIGINT        NOT NULL PRIMARY KEY,
  batch_id       BIGINT        NOT NULL,
  provider       VARCHAR(32)   NOT NULL,
  channel_ref    VARCHAR(128)  NOT NULL COMMENT 'charge / refund / dispute / payout ID；无来源时为余额交易 ID',
  balance_txn_id VARCHAR(128)  NOT NULL,
  type           VARCHAR(16)   NOT NULL COMMENT 'CHARGE / REFUND / DISPUTE / PAYOUT / ADJUSTMENT',
  category       VARCHAR(32)   NULL     COMMENT '渠道原始分类（reporting_category）',
  gross_amount   DECIMAL(18,2) NOT NULL COMMENT '带符号：流入为正',
  fee_amount     DECIMAL(18,2) NOT NULL DEFAULT 0,
  net_amount     DECIMAL(18,2) NOT NULL,
  currency       CHAR(3)       NOT NULL,
  match_status   VARCHAR(16)   NOT NULL DEFAULT 'PENDING' COMMENT 'MATCHED / AUTO_FIXED / DIFF / PENDING',
  occurred_at    DATETIME(3)   NOT NULL,
  created_at     DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_batch_btxn (batch_id, balance_txn_id),
  KEY idx_channel_ref (provider, channel_ref)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '渠道结算明细（一笔余额交易一行）';

CREATE TABLE reconcile_diff (
  id              BIGINT        NOT NULL PRIMARY KEY,
  source          VARCHAR(16)   NOT NULL DEFAULT 'CHANNEL' COMMENT 'CHANNEL（渠道对账）；金额巡检在报表模块 amount_check_diff',
  provider        VARCHAR(32)   NOT NULL,
  batch_id        BIGINT        NULL,
  biz_date        DATE          NOT NULL COMMENT '对账日（UTC）',
  diff_type       VARCHAR(32)   NOT NULL COMMENT 'CHANNEL_ONLY / LOCAL_ONLY / AMOUNT_MISMATCH / FEE_MISMATCH',
  flow_type       VARCHAR(16)   NULL     COMMENT 'COLLECT / REFUND / FEE / DISPUTE / DISPUTE_REVERSAL / PAYOUT / ADJUSTMENT',
  channel_ref     VARCHAR(128)  NULL,
  balance_txn_id  VARCHAR(128)  NULL,
  flow_no         VARCHAR(32)   NULL,
  channel_amount  DECIMAL(18,2) NULL,
  local_amount    DECIMAL(18,2) NULL,
  currency        CHAR(3)       NOT NULL DEFAULT 'USD',
  status          VARCHAR(16)   NOT NULL COMMENT 'PENDING_NEXT_DAY / OPEN / AUTO_FIXED / RESOLVING（待复核）/ RESOLVED / IGNORED',
  recheck_on      DATE          NULL     COMMENT 'PENDING_NEXT_DAY 的复核对账日',
  owner_id        BIGINT        NULL,
  due_at          DATETIME(3)   NULL     COMMENT '处理时限（转 OPEN 起 2 天）',
  note            VARCHAR(255)  NULL     COMMENT '系统说明（自动补单动作、复核结果）',
  proposed_status VARCHAR(16)   NULL     COMMENT '手工处置提议：RESOLVED / IGNORED',
  resolution      VARCHAR(1000) NULL,
  resolved_by     BIGINT        NULL     COMMENT '处置发起人',
  approved_by     BIGINT        NULL     COMMENT '复核人，须与发起人不同',
  requested_at    DATETIME(3)   NULL,
  resolved_at     DATETIME(3)   NULL,
  created_at      DATETIME(3)   NOT NULL,
  updated_at      DATETIME(3)   NOT NULL,
  version         INT           NOT NULL DEFAULT 0,
  UNIQUE KEY uk_diff (provider, biz_date, diff_type, channel_ref, flow_type),
  KEY idx_batch (batch_id),
  KEY idx_status (status, created_at),
  KEY idx_recheck (status, recheck_on)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '渠道对账差异（待办）';

-- 日终比对按渠道与发生时间取未对平的本地流水
ALTER TABLE pay_flow ADD KEY idx_reconcile (provider, reconciled, occurred_at);
