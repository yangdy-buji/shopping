-- 归属：config（feature_flag、sys_config）。平台 SPI 计划 N3（设计变更 platform-spi #550–#569）：经营日报开关，均默认关闭。
--   agent.daily-digest：关闭时日报任务什么都不做。
--   agent.daily-digest.ai：打开且 agent.ai 可用时附 AI 解读；关闭时邮件只含数字并注明未生成解读。
--   sys_config agent.daily-digest.recipients：员工 id（逗号分隔）；为空时发给持有 agent:inbox（或 *）的 ACTIVE 员工（应急账号除外）。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('agent.daily-digest', 0, NULL, '每日经营摘要邮件（洛杉矶 07:00，前一业务日）：关闭时不发', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.daily-digest.ai', 0, NULL, '经营日报附 AI 解读（另需 agent.ai）：关闭时只含数字', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
('agent.daily-digest.recipients', '', 'STRING', '经营日报收件人：员工 id，逗号分隔；为空发给持有 agent:inbox 的员工（PASSPORT 模式下请配置此项）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
