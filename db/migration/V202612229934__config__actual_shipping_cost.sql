-- 归属：config（sys_config、feature_flag）。实际运费入账（变更 cn-#126）：开关缺省关，用真实运单核对过清单运费后再开。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('fulfillment.actual-shipping-cost', 0, NULL, '揽收后向物流提供方查实际运费并按差额调整运费成本；只对支持查询的提供方（顺丰）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('fulfillment.actual-shipping-cost.first-delay', 'PT24H', 'DURATION', '揽收多久后开始查实际运费', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.actual-shipping-cost.retry-interval', 'PT24H', 'DURATION', '没查到实际运费时，隔多久再查', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.actual-shipping-cost.max-attempts', '10', 'INT', '每个包裹最多查几次实际运费，到上限记告警日志', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.actual-shipping-cost.batch-size', '50', 'INT', '每小时最多查多少个包裹（顺丰缺省每个接口每天 3000 次）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
