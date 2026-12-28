-- 归属：trade。门店自提（变更 cn-#144）：自提子单 ship_mode = PICKUP，另记门店编号与下单时的店名（门店改名不影响已下的单）。
ALTER TABLE trade_order
  ADD COLUMN pickup_store_id   BIGINT       NULL COMMENT '自提门店（merchant.store 编号，不建外键）；非自提为空',
  ADD COLUMN pickup_store_name VARCHAR(128) NULL COMMENT '下单时的门店名称';
