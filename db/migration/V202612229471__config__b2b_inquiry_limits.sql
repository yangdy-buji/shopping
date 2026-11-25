-- 归属：config（sys_config）。B2B 贸易站步 2（设计 22-B2B 贸易站 §5.2）：同一邮箱每个 UTC 日的硬限频，站点接口（web-b2b）按邮箱的 HMAC 计数，超过 429。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('b2b.limit.inquiry-email-daily', '20', 'INT', 'B2B 同一邮箱（已登录按联系人）每个 UTC 日最多提交的询盘数，超过拒绝（不看是否通过人机验证）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('b2b.limit.login-link-email-daily', '20', 'INT', 'B2B 同一邮箱每个 UTC 日最多请求的登录链接数，超过拒绝（邮箱是否登记都一样计数）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
