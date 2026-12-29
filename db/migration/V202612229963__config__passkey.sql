-- 归属：config。通行密钥登录的上限（中国站变更 cn-#152）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('user.passkey.max-per-account', '10', 'INT', '每个账号最多开通几台设备的指纹 / 面容登录', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('user.passkey.ip-limit', '60', 'INT', '同一 IP 每 15 分钟最多尝试几次指纹 / 面容登录', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
