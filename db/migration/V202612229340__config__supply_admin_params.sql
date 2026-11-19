-- 归属：config（sys_config）。平台 SPI 计划 S8（设计变更 platform-spi #393、#398）：选品自动校验的阈值与直发签收兜底的宽限天数，种子值等于代码默认值。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
('supply.curation.min-stock', '10', 'LONG', '选品自动校验：每个货源变体的最低库存，低于即提示不通过', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('supply.curation.max-sla-days', '5', 'INT', '选品自动校验：供应商承诺发货天数上限', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('fulfillment.dropship.delivery-confirm-days', '3', 'INT', '直发签收兜底（fulfillment.dropship-delivery-check）：过了承诺送达上限再等这么多天仍无签收才处理', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
