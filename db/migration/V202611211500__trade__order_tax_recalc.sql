-- 归属：trade。迭代 2 切片 5：税务补算（决定 #2、变更 #85 / #99 / #101）。
-- 下单时 Stripe Tax 不可用、按州基础税率降级估算（tax_estimated = 1）的子单：支付后登记一行，补算任务 trade.tax-recalc
-- 在 Stripe Tax 可用时按父单重算（与下单时同一分组口径，州规定费用按父单只算一次），记录与估算的差异供对账，并把引擎的计算提交为正式税务交易。
-- 不改订单已付金额与账本（差额由平台承担，设计“价格与金额一致性”TAX 行）。
CREATE TABLE order_tax_recalc (
  id               BIGINT        NOT NULL PRIMARY KEY,
  order_no         VARCHAR(32)   NOT NULL,
  parent_order_no  VARCHAR(32)   NOT NULL,
  ship_to_state    VARCHAR(8)    NULL     COMMENT '收货州（报表按州汇总）',
  currency         CHAR(3)       NOT NULL DEFAULT 'USD',
  estimated_tax    DECIMAL(18,2) NOT NULL COMMENT '下单时的估算税额（行税 + 运费税，即 trade_order.tax_amount）',
  estimated_fee    DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '下单时的州规定费用（trade_order.regulatory_fee_amount）',
  engine_tax       DECIMAL(18,2) NULL     COMMENT 'Stripe Tax 重算的税额（行税 + 运费税）',
  engine_fee       DECIMAL(18,2) NULL     COMMENT '重算的州规定费用',
  diff_amount      DECIMAL(18,2) NULL     COMMENT '(engine_tax + engine_fee) − (estimated_tax + estimated_fee)：正数为少收（平台承担），负数为多收',
  calculation_id   VARCHAR(128)  NULL     COMMENT 'Stripe Tax 计算 ID（提交为税务交易的幂等键）',
  status           VARCHAR(16)   NOT NULL COMMENT 'PENDING 等引擎可用 / QUOTED 已重算待提交 / COMMITTED 已提交',
  attempts         INT           NOT NULL DEFAULT 0,
  last_error       VARCHAR(255)  NULL,
  paid_at          DATETIME(3)   NULL,
  quoted_at        DATETIME(3)   NULL,
  committed_at     DATETIME(3)   NULL,
  created_at       DATETIME(3)   NOT NULL,
  updated_at       DATETIME(3)   NOT NULL,
  version          INT           NOT NULL DEFAULT 0,
  UNIQUE KEY uk_order (order_no),
  KEY idx_status_parent (status, parent_order_no),
  KEY idx_paid (paid_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '降级估算税的补算与差异（对账用）';

-- 本迁移之前已支付的降级估算子单补登记（id 沿用子单 id，同一雪花发号器不会与新行冲突）
INSERT IGNORE INTO order_tax_recalc
  (id, order_no, parent_order_no, ship_to_state, currency, estimated_tax, estimated_fee, status, attempts, paid_at,
   created_at, updated_at, version)
SELECT id, order_no, parent_order_no, JSON_UNQUOTE(JSON_EXTRACT(receiver_snapshot, '$.state')), currency, tax_amount,
       regulatory_fee_amount, 'PENDING', 0, paid_at, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), 0
  FROM trade_order
 WHERE tax_estimated = 1 AND paid_at IS NOT NULL;
