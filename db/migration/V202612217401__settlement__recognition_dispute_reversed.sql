-- 归属：settlement（资金与结算 §5“拒付败诉”；变更 iteration-4 #130）。
-- 拒付败诉 / 接受后交易取消未出库子单（OrderClosed reason = DISPUTE_LOST）：结算把该子单剩余合同负债冲到 DISPUTE_LOSS
-- （借 DEFERRED_REVENUE 贷 DISPUTE_LOSS，与拒付损失凭证不重复），台账记冲销额，之后合同负债余额 = 入账 − 已转收入 − 确认前退款 − 拒付冲销 = 0，
-- 迟到的发货 / 签收事件也不会再转收入。
ALTER TABLE ledger_revenue_recognition
  ADD COLUMN dispute_reversed DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '拒付败诉取消子单时冲到 DISPUTE_LOSS 的合同负债' AFTER refunded_after;
