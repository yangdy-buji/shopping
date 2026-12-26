-- 归属：config（sys_config）。中国站向当前物流提供方查预计送达的运行参数（变更 cn-#126）；当前提供方没有这项能力（快递鸟、EasyPost）时不用。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('fulfillment.carrier-delivery-time.pickup-time', '18:00', 'STRING', '向物流提供方查预计送达时用的揽收钟点（发货仓当地时间，HH:mm）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.carrier-delivery-time.cache-ttl', 'PT12H', 'DURATION', '物流提供方预计送达结果的缓存时间', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.carrier-delivery-time.failure-ttl', 'PT2M', 'DURATION', '查预计送达失败或没有结果后，多久内不再查同一线路', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('fulfillment.carrier-delivery-time.max-days', '30', 'INT', '物流提供方给的送达日期晚于发货日超过这么多天时当作无效', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
