-- 归属：fulfillment（履约“订阅 DisputeOpened：拦截未出库发货单”；变更 iteration-4 #45）。
-- 非空 = 被该拒付暂停打单与发货（与 aftersale_hold / risk_hold 并列，所有打单与出库入口都校验）；胜诉（DisputeClosed WON）解除，败诉或接受保持并转人工。
ALTER TABLE delivery_order
  ADD COLUMN dispute_hold VARCHAR(32) NULL COMMENT '非空 = 被该拒付号暂停打单与发货' AFTER risk_hold;
