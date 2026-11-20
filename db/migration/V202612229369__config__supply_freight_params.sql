-- 归属：config（sys_config）。平台 SPI 计划 S3c（设计变更 platform-spi #348）：采购单运费预询价的选方式与容差。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
('supply.po.freight-overrun', '0.10', 'DECIMAL', '采购单运费容差（比例）：运费上限 = 预询运费 + max(预询运费 × 本值, supply.po.freight-overrun-min)；应付运费超过即开工单 PRICE_ABOVE_MAX、不付款', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('supply.po.freight-overrun-min', '1.00', 'DECIMAL', '采购单运费容差的绝对下限（美元）：运费小时比例容差太敏感', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('supply.po.freight-max-days', '10', 'INT', '运费预询价选物流方式：最慢天数不超过本值的方式里取运费最低的，没有则取运费最低的', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
