-- 归属：config（feature_flag）。平台 SPI 计划 S6（设计变更 platform-spi #370–#389）：直发发货单交接开关。
-- 关闭时 fulfillment.supplier-handoff 跳过，直发发货单停在待交接（不会被自动打单，LabelService 只扫 ship_mode = 'CARRIER'）。
-- 上线前按 handoff「上线前配置」与 supply.enabled、supply.po.submit 一起打开。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('supply.handoff', 0, NULL, '直发发货单冷静期后交给供应链建采购单（fulfillment.supplier-handoff）；关闭时直发单停在待交接', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
