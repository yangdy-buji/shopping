-- 归属：config（sys_config）。即时配送叫骑手的运行参数（变更 cn-#170）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('fulfillment.instant.no-rider-minutes', '20', 'INT', '叫骑手后多久没人接单就提醒门店处理（分钟）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.instant.max-rider-cost', '50', 'DECIMAL', '单次叫骑手的报价上限（元），超过不自动叫，由门店处理', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
