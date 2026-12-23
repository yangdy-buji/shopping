-- 归属：config（sys_config）。中国站没有配置“仓到省份时效”的省份，预计送达用的缺省在途天数（自然日，变更 cn-#99）；美国站不用。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('fulfillment.cn-transit.default-min-days', '2', 'INT', '中国站预计送达：未配置仓到省份时效时的最快在途天数', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.cn-transit.default-max-days', '5', 'INT', '中国站预计送达：未配置仓到省份时效时的最慢在途天数', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
