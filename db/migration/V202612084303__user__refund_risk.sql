-- 退款风险分与滥用名单（用户“风控”：refund_risk；迭代 2 #74 推到迭代 3，随售后实现）。
-- 计数来自售后事件（AftersaleCreated 的未收到货申诉、AftersaleRefunded 的退款金额、AftersaleStatusChanged 的验收非原物）与 OrderPaid 的实付，
-- 风险分与名单状态读时按 sys_config 阈值计算（risk.refund.*）；客服解除记 manual_status 与审计。
CREATE TABLE refund_risk (
  user_id        BIGINT       NOT NULL PRIMARY KEY,
  manual_status  VARCHAR(16)  NOT NULL DEFAULT 'NONE' COMMENT 'NONE / CLEARED（客服解除）/ LISTED（客服手工列入）',
  manual_reason  VARCHAR(255) NULL,
  manual_by      BIGINT       NULL,
  manual_at      DATETIME(3)  NULL     COMMENT '解除只豁免此时刻之前的记录',
  created_at     DATETIME(3)  NOT NULL,
  updated_at     DATETIME(3)  NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '退款滥用名单的人工处置';

CREATE TABLE refund_risk_event (
  id           BIGINT        NOT NULL PRIMARY KEY,
  user_id      BIGINT        NOT NULL,
  kind         VARCHAR(16)   NOT NULL COMMENT 'PAID / REFUND / INR / MISMATCH',
  biz_no       VARCHAR(32)   NOT NULL COMMENT '子单号（PAID）或售后单号',
  amount       DECIMAL(18,2) NOT NULL DEFAULT 0,
  currency     CHAR(3)       NOT NULL DEFAULT 'USD',
  occurred_at  DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_kind_biz (kind, biz_no),
  KEY idx_user_time (user_id, occurred_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '退款风险计数流水（按合并身份的扩展留到上线加固，一期按账号）';
