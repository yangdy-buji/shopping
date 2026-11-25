-- 归属：config（sys_config）。B2B 贸易站步 3（设计 22-B2B 贸易站 §6）：聊天路由、闲置与邮件去重的时间参数。等待秒数、坐席离线秒数、
-- 接待上限、匿名留存天数在 V202612229460；有商机或已登录的会话按 b2b 的留存月数匿名化。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('chat.agent.heartbeat-seconds', '90', 'INT', '坐席多久没有心跳按离线（秒）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('chat.session.idle-minutes', '30', 'INT', '聊天会话闲置多久自动关闭（分钟）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('chat.session.reopen-days', '7', 'INT', '会话关闭后买家多少天内可以继续', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('chat.route.auto-hold-minutes', '10', 'INT', '转人工超时后多久不再自动转人工（分钟；买家主动要求除外）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('chat.contact-card.rounds', '5', 'INT', '联系方式卡片未提交时，隔多少条买家消息才再弹', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('chat.mail.pending-minutes', '10', 'INT', '同一会话“留言待处理”员工邮件的最小间隔（分钟）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('chat.mail.offline-minutes', '5', 'INT', '买家多久没有连接，坐席回复才发离线邮件（分钟）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('chat.mail.offline-dedup-minutes', '30', 'INT', '同一会话离线邮件的最小间隔（分钟）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
