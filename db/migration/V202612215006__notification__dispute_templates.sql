-- 归属：notification（通知与统计 §2：DisputeOpened → 运营待办与邮件（含举证截止时间），模板 DISPUTE_OPENED；变更 iteration-4 #48）。
-- 收件人为运营邮箱（配置 shop.notification.ops-email，为空时不发、只记日志）；邮件只带拒付号、父单号、金额、原因与举证截止，不含买家个人信息。
-- id 段：映射 160–169、模板 260–269（与并行切片错开）。
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (160, 'DisputeOpened', 'OPS', 'DISPUTE_OPENED', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3)),
  (161, 'EarlyFraudWarningReceived', 'OPS', 'EARLY_FRAUD_WARNING', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (260, 'DISPUTE_OPENED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Chargeback opened: {{disputeNo}} (respond by {{evidenceDueBy}})',
   'A chargeback was opened on order {{parentOrderNo}}.\n\nDispute: {{disputeNo}}\nAmount: {{amount}}\nReason: {{reason}}\nEvidence due by (UTC): {{evidenceDueBy}}\n\nUnshipped packages are on hold and refunds for this payment are paused. Review and submit evidence in the admin console: {{adminUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (261, 'EARLY_FRAUD_WARNING', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Early fraud warning on order {{parentOrderNo}}',
   'The card issuer reported an early fraud warning ({{fraudType}}) on order {{parentOrderNo}}.\n\nUnshipped orders are being cancelled and refunded automatically; orders already shipped need manual review in the admin console: {{adminUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
