-- 供应链 S1 供应商虚拟仓（变更 platform-spi #300–#319）：功能开关默认关闭；安全水位默认值可热调。
-- 开关关闭时不能建 SUPPLIER 仓、不能同步可售数（INV_SUPPLIER_WAREHOUSE_DISABLED）；已建的虚拟仓与库存照常参与下单。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('inventory.supplier-warehouse', 0, NULL, '供应商虚拟仓（仓类型 SUPPLIER）：允许建仓与同步供应商可售数；关闭时两者都拒绝，已有虚拟仓的库存照常可售', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
('inventory.supplier.safety-default', '5', 'INT',
 '供应商虚拟仓默认安全水位下限（件）：库存行 safety_stock 为 0 时同步取 max(本值, 报告可用数 × inventory.supplier.safety-ratio 向上取整)', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('inventory.supplier.safety-ratio', '0.10', 'DECIMAL',
 '供应商虚拟仓默认安全水位比例（0–1），见 inventory.supplier.safety-default', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
