-- 归属：config（sys_config）。评价参数（设计“评价（一期迭代 1）”建议值；迭代 5 切片 5B，变更 iteration-5 #38、#44）。只插入不存在的键。
INSERT IGNORE INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
('review.eligible-days', '90', 'INT', '评价：可评价期（可评价之日起天数）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('review.invite-delay', 'P3D', 'DURATION', '评价：可评价后多久发邀评邮件（每单一封）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('review.invite-enabled', 'true', 'BOOL', '评价：是否发送邀评邮件（总开关）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('review.blocked-words', '[]', 'JSON', '评价：自动审核追加的敏感词（JSON 字符串数组，小写；内置词表之外）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
