-- 归属：settlement（资金与结算 §6）。迭代 2 账本最小版只建凭证与分录（决定 #3：付款记合同负债）；清分、结算单、转账、调账为二期或后续迭代。
CREATE TABLE ledger_journal (
  id                     BIGINT       NOT NULL PRIMARY KEY,
  journal_no             VARCHAR(32)  NOT NULL,
  biz_type               VARCHAR(24)  NOT NULL COMMENT 'PAY / REFUND / FEE / ...',
  biz_no                 VARCHAR(32)  NOT NULL,
  source_event_id        VARCHAR(64)  NOT NULL COMMENT '来源事件 eventId，幂等键',
  reversal_of_journal_no VARCHAR(32)  NOT NULL DEFAULT '' COMMENT '冲正凭证指向被冲正的凭证',
  occurred_at            DATETIME(3)  NOT NULL,
  created_at             DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_journal_no (journal_no),
  UNIQUE KEY uk_source_event (source_event_id),
  KEY idx_biz (biz_type, biz_no),
  KEY idx_biz_no (biz_no),
  KEY idx_occurred (occurred_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '记账凭证（只追加不修改）';

CREATE TABLE ledger_posting (
  id           BIGINT        NOT NULL PRIMARY KEY,
  journal_no   VARCHAR(32)   NOT NULL,
  account_code VARCHAR(64)   NOT NULL COMMENT '如 DEFERRED_REVENUE、PLATFORM_CLEARING:STRIPE',
  direction    CHAR(1)       NOT NULL COMMENT 'D 借 / C 贷',
  amount       DECIMAL(18,2) NOT NULL COMMENT '正数',
  currency     CHAR(3)       NOT NULL DEFAULT 'USD',
  KEY idx_journal (journal_no),
  KEY idx_account (account_code, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '分录；同一凭证借贷合计相等';
