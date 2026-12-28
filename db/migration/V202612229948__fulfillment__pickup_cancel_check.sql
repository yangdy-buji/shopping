-- 归属：fulfillment（pickup_order）。自助取件的门店，备好后的取消与未发货退款先等店员确认包裹还在（用户 2026-12-28 同意，变更 cn-#144，设计 24 页 §5.5）。
ALTER TABLE pickup_order
  ADD COLUMN cancel_aftersale_no  VARCHAR(32) NULL COMMENT '等店员确认包裹还在的售后单号；确认、补记交货或售后关闭后置空',
  ADD COLUMN cancel_requested_at  DATETIME(3) NULL COMMENT '收到该取消或退款申请的时间';
