-- 归属：settlement（资金与结算 §5“一期自营收入确认”；用户决定 #2；变更 iteration-3 #31、#102）。
-- 每张自营子单一行：付款时合同负债入账、确认时点（首个发货或签收事件到达时按 sys_config 锁定）、已转收入、确认前后的退款冲减。
-- 凭证仍以 ledger_journal / ledger_posting 为准，本表是“是否已记转收入凭证”的判定依据与 revenueRecognition 查询的汇总，与凭证同事务维护。
CREATE TABLE ledger_revenue_recognition (
  order_no                VARCHAR(32)   NOT NULL PRIMARY KEY,
  seller_id               BIGINT        NOT NULL,
  currency                CHAR(3)       NOT NULL DEFAULT 'USD',
  deferred_booked         DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '付款时贷记 DEFERRED_REVENUE 的净额',
  recognized              DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '已转 SELF_REVENUE',
  refunded_before         DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '确认前退款 / 改地址差额冲减的合同负债',
  refunded_after          DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '确认后退款冲减的收入',
  point                   VARCHAR(16)   NULL     COMMENT '本子单锁定的确认时点 SHIPPED / DELIVERED',
  shipped_at              DATETIME(3)   NULL,
  delivered_at            DATETIME(3)   NULL,
  recognized_at           DATETIME(3)   NULL,
  recognition_journal_no  VARCHAR(32)   NULL,
  version                 INT           NOT NULL DEFAULT 0,
  created_at              DATETIME(3)   NOT NULL,
  updated_at              DATETIME(3)   NOT NULL,
  KEY idx_recognized (recognized_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '自营子单收入确认台账';

-- 回填迭代 2 已入账的子单（付款凭证 PAY / 子单号的合同负债贷方净额）；一期只有自营卖家（seller_id = 1）。
INSERT IGNORE INTO ledger_revenue_recognition (order_no, seller_id, currency, deferred_booked, version, created_at, updated_at)
SELECT j.biz_no, 1, MAX(p.currency),
       SUM(CASE WHEN p.direction = 'C' THEN p.amount ELSE -p.amount END), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
  FROM ledger_journal j JOIN ledger_posting p ON p.journal_no = j.journal_no
 WHERE j.biz_type = 'PAY' AND p.account_code = 'DEFERRED_REVENUE'
 GROUP BY j.biz_no;
