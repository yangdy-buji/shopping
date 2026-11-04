-- 归属：config（sys_config）。弃购邮件（迭代 6 切片 6B，通知与统计 §2.1，变更 iteration-5 #158）。默认关闭（检查表 D8）：运营在后台打开后才发。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('notification.abandoned-cart.enabled', 'false', 'BOOL', '弃购邮件总开关（默认关闭；打开前确认营销发信子域、SES 退信回调与实体地址已就绪）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('notification.abandoned-cart.min-age', 'PT4H', 'DURATION', '购物车最近更新至少过去多久才算放弃', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('notification.abandoned-cart.max-age', 'PT28H', 'DURATION', '购物车最近更新超过多久不再提醒', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('notification.abandoned-cart.frequency', 'P7D', 'DURATION', '同一买家两封弃购邮件的最短间隔', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('notification.abandoned-cart.max-per-run', '1000', 'INT', '每轮（每小时）最多发送封数', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
