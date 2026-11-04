-- 归属：config（sys_config）。税务配置（管理后台 #9，变更 iteration-5 #253–#255）。
-- tax.registered-states：已登记征税的州与生效日期；空数组 = 尚未维护（备用税率行为不变），有值后备用税率只对已生效的州计税。
-- Stripe Tax 的登记须在 Stripe 后台同样维护（Stripe Tax 只在它的 registrations 内计税）。
-- tax.nexus.thresholds：经济关联阈值（待财务 / 税务顾问核实）：常见默认 100,000 美元或 200 笔；CA、TX 500,000 美元且无笔数；NY 500,000 美元且 100 笔（监控按任一达到提醒，偏保守）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
('tax.registered-states', '[]', 'JSON', '已登记征税的州与生效日期 [{"state":"NJ","effectiveDate":"2027-01-04"}]；空 = 未维护', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('tax.nexus.thresholds', '{"defaultSales":"100000","defaultOrders":200,"nearRatio":"0.8","states":{"CA":{"sales":"500000"},"TX":{"sales":"500000"},"NY":{"sales":"500000","orders":100}}}', 'JSON', '经济关联阈值（待财务核实）：默认销售额与笔数、提醒比例、按州覆盖', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
