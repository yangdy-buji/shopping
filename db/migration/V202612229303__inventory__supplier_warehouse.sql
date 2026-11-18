-- 供应链 S1 供应商虚拟仓（平台 SPI 计划，变更 platform-spi #300–#319）：仓类型增加 SUPPLIER（只改注释，取值仍为字符串）；
-- 虚拟仓的库存行记下供应商最近一次报告的可用数与观测时间（由供应链经 StockManageApi.syncSupplierAvailable 同步写入），
-- 用于丢弃乱序的旧报文。其他仓这两列恒为空。只做加列与注释，前向兼容。
-- migration-compat: allow 只改列注释，类型、长度、可空与原定义 VARCHAR(32) NOT NULL 完全相同
ALTER TABLE warehouse
  MODIFY COLUMN type VARCHAR(32) NOT NULL COMMENT 'SELF_OPERATED / THIRD_PARTY / SELLER_SITE / SUPPLIER（供应商虚拟仓：可售数由供应链同步写入，不记库存价值）';

ALTER TABLE stock
  ADD COLUMN ext_available DECIMAL(18,3) NULL COMMENT '供应商虚拟仓：供应商最近一次报告的可用数（同步原值，未扣安全水位与预占）' AFTER low_stock_threshold,
  ADD COLUMN ext_synced_at DATETIME(3) NULL COMMENT '供应商虚拟仓：最近一次被采纳的同步报文观测时间（UTC），更早的报文忽略' AFTER ext_available;
