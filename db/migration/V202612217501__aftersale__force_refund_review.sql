-- 归属：aftersale（迭代 4 上线前收尾 A，设计变更 iteration-4 #123；迭代 3 #96）。
-- 强制退款双人复核：同一订单已执行与待复核的强制退款累计（含本次）超过 sys_config aftersale.force-refund-review-threshold（默认 500.00）
-- 时只登记 PENDING，另一名有 aftersale:force_refund 的员工复核（复核人 ≠ 发起人）通过后才执行；未超过的直接执行并记 AUTO_APPROVED。
-- 只追加、按 version 条件更新；资金类操作记录保留 7 年（与审计同口径）。
CREATE TABLE aftersale_force_refund_review (
  id                  BIGINT        NOT NULL PRIMARY KEY,
  review_no           VARCHAR(32)   NOT NULL,
  request_key         VARCHAR(160)  NOT NULL COMMENT '幂等键：发起人 + requestId',
  order_no            VARCHAR(32)   NOT NULL,
  aftersale_type      VARCHAR(32)   NOT NULL,
  items               TEXT          NOT NULL COMMENT '申请行 JSON：itemId / quantity / amount',
  reason_code         VARCHAR(32)   NOT NULL,
  description         VARCHAR(1000) NULL,
  case_no             VARCHAR(32)   NULL,
  amount              DECIMAL(18,2) NOT NULL COMMENT '服务端估算的本次退款金额（按件上限口径）',
  order_forced_total  DECIMAL(18,2) NOT NULL COMMENT '发起时该订单已执行与待复核的强制退款累计（不含本次）',
  threshold           DECIMAL(18,2) NOT NULL COMMENT '发起时的复核阈值',
  currency            CHAR(3)       NOT NULL DEFAULT 'USD',
  status              VARCHAR(16)   NOT NULL COMMENT 'PENDING / APPROVED / REJECTED / AUTO_APPROVED',
  requested_by        BIGINT        NOT NULL,
  requested_at        DATETIME(3)   NOT NULL,
  reviewed_by         BIGINT        NULL,
  reviewed_at         DATETIME(3)   NULL,
  review_remark       VARCHAR(255)  NULL,
  aftersale_no        VARCHAR(32)   NULL     COMMENT '执行后生成的售后单号',
  version             INT           NOT NULL DEFAULT 0,
  created_at          DATETIME(3)   NOT NULL,
  updated_at          DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_review_no (review_no),
  UNIQUE KEY uk_request_key (request_key),
  KEY idx_order (order_no),
  KEY idx_status_time (status, requested_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '强制退款双人复核';
