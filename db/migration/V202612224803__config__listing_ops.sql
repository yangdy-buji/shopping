-- 归属：config（切片 U4，变更 iteration-5 #276）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('open.api-key.idle-reminder-days', '90', 'INT', 'API Key 连续多少天未使用时提醒创建人', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
