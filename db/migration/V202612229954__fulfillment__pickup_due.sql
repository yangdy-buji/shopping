-- 归属：fulfillment（pickup_order）。实际偏重时买家到店补的差价：扫店内收款码支付，不经过平台（用户 2026-12-28 决定，变更 cn-#144）。
ALTER TABLE pickup_order
  ADD COLUMN due_amount DECIMAL(18,2) NULL COMMENT '到店须补的差价，币种同 currency；店员交货时确认已收';
