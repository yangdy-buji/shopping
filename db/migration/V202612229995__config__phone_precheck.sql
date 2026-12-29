-- 归属：config（sys_config）。人机验证前先告知手机号能否使用的次数上限（中国站变更 cn-#155）；后台改了即时生效，填 0 即关闭提前告知。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('user.phone-precheck.ip-hourly-limit', '10', 'INT', '同一 IP 每小时最多几次在人机验证前就告知手机号是否已注册；超过后须先过人机验证，0 为关闭', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('user.phone-precheck.site-hourly-limit', '200', 'INT', '全站每小时最多几次在人机验证前就告知手机号是否已注册；超过后须先过人机验证，0 为关闭', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
