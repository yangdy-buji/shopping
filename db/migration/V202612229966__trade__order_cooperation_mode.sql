-- 归属：trade（trade_order）。下单时快照商家合作模式（多商家，变更 iteration-5 #1063）；存量订单都是自营。
ALTER TABLE trade_order
  ADD COLUMN cooperation_mode VARCHAR(16) NOT NULL DEFAULT 'SELF' COMMENT '下单快照：SELF / CONSIGNMENT / MARKETPLACE';
