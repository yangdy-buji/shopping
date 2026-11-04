-- 归属：notification。改价待审批运营邮件（管理后台 #21，变更 iteration-5 #250）。id 段 4705。
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (4705, 'PRICE_APPROVAL_REQUESTED', 'EMAIL', 'en-US', 'OPS', 'Price change waiting for approval: offer {{offerId}}',
   'A price change for offer {{offerId}} hit a price guardrail and needs approval.\n\nGuardrails: {{hits}}\n\nReview it in the admin console: {{adminUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (4705, 'PriceApprovalRequested', 'OPS', 'PRICE_APPROVAL_REQUESTED', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3));
