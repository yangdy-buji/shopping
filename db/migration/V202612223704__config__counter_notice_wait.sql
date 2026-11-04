-- 归属：config（sys_config）。迭代 5 切片 5D：版权反通知后的等待期（17 U.S.C. §512(g)(2)(C)：不少于 10、不超过 14 个工作日），
-- 以工作日计（周六日不计；系统没有联邦假日表，默认取 12 个工作日留出假日余量，仍不超过 14，待律师确认），客服模块据此计算
-- report_notice.restore_due_at；到期提醒法务，不自动恢复。
-- 公开举报表单限频（web-buyer PublicRateLimiter.REPORT）阈值。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('cs.counter-notice.wait-business-days', '12', 'INT', '版权反通知等待期（工作日，夹在 10–14；默认 12 为联邦假日留余量）：届满后法务确认恢复或维持', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('web.rate.report.per-ip', '10', 'INT', '公开举报 / 侵权通知表单：每 IP 每小时次数', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('web.rate.report.per-subject', '5', 'INT', '公开举报 / 侵权通知表单：每邮箱每小时次数', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
