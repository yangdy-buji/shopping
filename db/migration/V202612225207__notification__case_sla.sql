-- 归属：notification。功能收尾 C（变更 iteration-5 #364）：工单超时升级邮件（运营邮箱）。只带工单号、级别与后台链接，不含个人信息。id 段 5200–5219。
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (5200, 'CaseSlaEscalated', 'OPS', 'CASE_SLA_ESCALATED', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (5200, 'CASE_SLA_ESCALATED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Case {{caseNo}} escalated to level {{level}}',
   'Case {{caseNo}} missed its {{breach}} deadline and was escalated to level {{level}} ({{role}}).\n\nQueue: {{queue}}\nPriority: {{priority}}\n\nOpen the case in the admin console: {{adminUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
