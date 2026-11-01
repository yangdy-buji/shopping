-- 归属：channel-tax。设计未给税务渠道的表（TaxProvider 由交易持有、实现在 trade-infra），按变更 #12 实现放在渠道模块后，
-- 提交与冲回需要记住 Stripe 交易与各行 original_line_item，并按计算 ID / 退款单号幂等（迭代 2 设计变更 #55）。
CREATE TABLE tax_transaction (
  id               BIGINT        NOT NULL PRIMARY KEY,
  calculation_id   VARCHAR(64)   NOT NULL COMMENT '税务计算 ID（幂等键）',
  order_no         VARCHAR(32)   NOT NULL COMMENT '子单号（Stripe 交易 reference）',
  provider         VARCHAR(16)   NOT NULL COMMENT 'STRIPE_TAX',
  provider_txn_id  VARCHAR(64)   NULL COMMENT 'Stripe tax.transaction id',
  status           VARCHAR(16)   NOT NULL COMMENT 'PENDING / COMMITTED',
  line_items       JSON          NULL COMMENT '[{reference, lineItemId, amount, amountTax}]：reference 为计价时的 lineRef，冲回按它找 original_line_item',
  shipping_amount  DECIMAL(18,2) NULL,
  shipping_tax     DECIMAL(18,2) NULL,
  currency         CHAR(3)       NOT NULL DEFAULT 'USD',
  version          INT           NOT NULL DEFAULT 0,
  created_at       DATETIME(3)   NOT NULL,
  updated_at       DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_calculation (calculation_id),
  KEY idx_order (order_no, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '税务交易（按子单提交）';

CREATE TABLE tax_reversal (
  id                    BIGINT        NOT NULL PRIMARY KEY,
  refund_no             VARCHAR(32)   NOT NULL COMMENT '退款单号（幂等键；拒付败诉为拒付号）',
  order_no              VARCHAR(32)   NOT NULL,
  tax_transaction_id    BIGINT        NOT NULL,
  provider_reversal_id  VARCHAR(64)   NULL,
  mode                  VARCHAR(8)    NOT NULL COMMENT 'FULL / PARTIAL',
  status                VARCHAR(16)   NOT NULL COMMENT 'PENDING / COMPLETED',
  taxable_amount        DECIMAL(18,2) NOT NULL,
  tax_amount            DECIMAL(18,2) NOT NULL,
  currency              CHAR(3)       NOT NULL DEFAULT 'USD',
  version               INT           NOT NULL DEFAULT 0,
  created_at            DATETIME(3)   NOT NULL,
  updated_at            DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_refund (refund_no),
  KEY idx_order (order_no, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '税务冲回';
