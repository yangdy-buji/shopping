-- 归属：config。自提店员退差价的上限（变更 cn-#144）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('fulfillment.pickup.refund-max-amount', '50', 'STRING', '自提交货后店员退差价：同一订单累计上限（元）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
