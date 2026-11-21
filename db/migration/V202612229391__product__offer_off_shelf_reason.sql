-- 归属：product（offer）。平台 SPI 计划 S10（设计变更 platform-spi #318）：系统下架的原因码。
-- SUPPLIER_DELISTED（供应商下架货源）/ SUPPLIER_COST_PAUSED（货源成本上涨超阈值）；人工下架与其他路径为空；重新上架时清空。
ALTER TABLE offer
  ADD COLUMN off_shelf_reason VARCHAR(32) NULL COMMENT '系统下架原因码：SUPPLIER_DELISTED / SUPPLIER_COST_PAUSED；上架时清空' AFTER ban_reason;
