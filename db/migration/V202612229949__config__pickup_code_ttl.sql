-- 归属：config（sys_config）。自提取货码（动态二维码）的有效期（变更 cn-#144）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('fulfillment.pickup.code-ttl', 'PT90S', 'DURATION', '自提取货二维码的有效期；买家页面每 60 秒刷新，不要短于 60 秒', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
