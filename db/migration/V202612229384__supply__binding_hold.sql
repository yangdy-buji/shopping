-- 归属：supply（supply_sku_binding）。平台 SPI 计划 S10（设计变更 platform-spi #317）：成本上涨超阈值时暂停该货源（绑定）。
-- 暂停的绑定不再把货源库存同步到虚拟仓（已同步的可售清零，同仓有备用绑定时改按备用绑定重算）；采购路由不变（已下的单仍按付款上限判定）。
-- 运营处理 COST_PAUSED 工单（重试 = 恢复货源）或重新绑定时清除。
ALTER TABLE supply_sku_binding
  ADD COLUMN hold_reason VARCHAR(32) NULL COMMENT '暂停原因：COST_PAUSED；空 = 未暂停' AFTER active,
  ADD COLUMN held_at DATETIME(3) NULL COMMENT '暂停时间（UTC）' AFTER hold_reason;
