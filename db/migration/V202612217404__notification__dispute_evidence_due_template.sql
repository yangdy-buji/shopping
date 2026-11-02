-- 归属：notification（拒付举证截止前 3 天提醒运营，模板 DISPUTE_EVIDENCE_DUE；变更 iteration-4 #132）。
-- 收件人为运营邮箱（shop.notification.ops-email，为空时不发）；只带拒付号、父单号、金额、原因、截止时间与后台链接，不含买家个人信息。
-- id 段：映射 162、模板 262（沿用切片 2 的 160–169 / 260–269 段）。
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (162, 'DisputeEvidenceDue', 'OPS', 'DISPUTE_EVIDENCE_DUE', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (262, 'DISPUTE_EVIDENCE_DUE', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Chargeback evidence due soon: {{disputeNo}} (by {{evidenceDueBy}})',
   'Evidence for chargeback {{disputeNo}} on order {{parentOrderNo}} has not been submitted yet.\n\nAmount: {{amount}}\nReason: {{reason}}\nEvidence due by (UTC): {{evidenceDueBy}}\nDraft prepared: {{draftReady}}\n\nOpen the dispute in the admin console, generate the evidence draft (order, shipping and tracking, delivery proof, support history, refund policy), review it and submit before the deadline: {{adminUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
