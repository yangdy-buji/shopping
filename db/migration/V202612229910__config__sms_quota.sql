-- 归属：config（sys_config）。短信验证码条数上限（防盗刷，中国站变更 cn-#88）；后台改了即时生效。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('user.sms.phone-hourly-limit', '5', 'INT', '同一手机号每小时最多发送的短信验证码条数', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('user.sms.phone-daily-limit', '10', 'INT', '同一手机号每天最多发送的短信验证码条数', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('user.sms.site-daily-limit', '2000', 'INT', '全站每天最多发送的短信验证码条数；到限后只停短信并告警，密码与微信登录不受影响', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
