-- 归属：trade（交易“消费 DisputeOpened / DisputeClosed”：拒付暂停与按子单实付比例回写；变更 iteration-4 #46）。
-- 设计用 auto_complete_hold(reason = DISPUTE) 暂停自动完成；但已完成的子单也会被拒付，且订单可执行操作需要“拒付中”事实，故另记子单拒付台账：
-- OPEN 期间 disputeHold = true（OrderActionPolicy、售后订单视图），关闭后记结果与按子单拆分的拒付金额、其中税额（败诉 / 接受时）。
CREATE TABLE trade_order_dispute (
  order_no        VARCHAR(32)   NOT NULL,
  dispute_no      VARCHAR(32)   NOT NULL,
  parent_order_no VARCHAR(32)   NOT NULL,
  status          VARCHAR(16)   NOT NULL COMMENT 'OPEN / WON / LOST / ACCEPTED',
  amount          DECIMAL(18,2) NULL     COMMENT '败诉或接受时按子单实付比例拆到本子单的拒付金额',
  tax_amount      DECIMAL(18,2) NULL     COMMENT '其中税与州规定费用（与结算冲回的 SALES_TAX_PAYABLE 同口径）',
  currency        CHAR(3)       NOT NULL DEFAULT 'USD',
  created_at      DATETIME(3)   NOT NULL,
  updated_at      DATETIME(3)   NOT NULL,
  PRIMARY KEY (order_no, dispute_no),
  KEY idx_dispute (dispute_no),
  KEY idx_parent (parent_order_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '子单拒付台账';
