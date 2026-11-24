-- 归属：config（feature_flag、sys_config）。B2B 贸易站步 2–4（设计 22-B2B 贸易站 §5–§7、§10）：五个开关默认全关；询盘、附件、留存、聊天路由与 AI 预算参数。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('b2b.inquiry',    0, NULL, 'B2B 站点询盘表单：关闭时站点隐藏入口，提交接口拒绝，买家改走邮件', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('b2b.account',    0, NULL, 'B2B 采购商账户（邮件链接登录、我的询盘与报价）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('chat.enabled',   0, NULL, '在线聊天总开关', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('chat.ai',        0, NULL, '在线聊天的 AI 接待：关闭时只有人工与留言', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('chat.translate', 0, NULL, '在线聊天的消息翻译：关闭时只显示原文', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('b2b.consent-version', '2026-11', 'STRING', 'B2B 询盘与聊天的同意文案版本（随隐私条款改动更新，记在询盘与联系人上）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('b2b.first-follow-hours', '4', 'INT', 'B2B 新商机首次跟进的内部时限（小时，只用于内部待办，不对买家承诺）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('b2b.retention-months', '24', 'INT', 'B2B 联系方式与询盘内容的留存月数（从最后一次往来起算），到期匿名化', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('b2b.upload.max-bytes', '10485760', 'INT', 'B2B 询盘附件单个大小上限（字节）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('b2b.upload.max-files', '5', 'INT', 'B2B 一次询盘的附件个数上限', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('chat.retention-days-anonymous', '90', 'INT', '匿名聊天会话的留存天数', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('chat.route.wait-seconds', '60', 'INT', '转人工后等待坐席接入的秒数，超过转留言', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('chat.route.agent-idle-seconds', '300', 'INT', '坐席接入后多久没有回复视为离开（秒），会话重新排队', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('chat.agent.capacity', '5', 'INT', '每个坐席同时接待的会话数上限', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('chat.ai.session-turns', '40', 'INT', '单个会话 AI 回答轮数上限，超过转留言', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('chat.ai.visitor-daily', '100', 'INT', '每个访客每天的 AI 回答轮数上限，超过转留言', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('agent.ai.role-budget.b2b-chat', '50', 'DECIMAL', 'AI 角色子预算：B2B 聊天接待 b2b-chat（美元 / 月，计入平台总预算）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
