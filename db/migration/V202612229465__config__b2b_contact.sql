-- 归属：config（sys_config）。B2B 贸易站步 2（设计 22-B2B 贸易站 §8）：发给采购商的邮件的回信地址。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('b2b.reply-to', 'partners@voyageseekllc.com', 'STRING', 'B2B 发给采购商的邮件（询盘确认、登录链接、报价等）的回信地址，单个邮箱', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
