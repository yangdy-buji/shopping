-- 归属：config（feature_flag）。平台 SPI 计划 S10（设计变更 platform-spi #317）：供应商下架 / 成本暂停联动 offer（默认关闭，dev 经后台打开）。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('supply.offer-sync', 0, NULL, '供应商下架货源或成本上涨超阈值时停掉该货源（虚拟仓可售清零）；没有其他可售来源的 offer 自动下架，成本暂停另开运营工单（恢复不自动上架）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
