-- 归属：notification（切片 U4，变更 iteration-5 #274、#276）。发品审核超时告警（运营邮箱）与 API Key 未使用提醒（Key 的创建人）。
-- 只带单号、Key 名称与前缀、时间与后台链接，不含个人信息。id 段 4800–4809。
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (4800, 'ListingReviewOverdue', 'OPS', 'LISTING_REVIEW_OVERDUE', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (4800, 'LISTING_REVIEW_OVERDUE', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Listing review overdue: {{count}} submission(s)',
   '{{count}} listing submission(s) passed the review deadline.\n\nOldest deadline (UTC): {{oldestDeadline}}\nSubmissions: {{submissionNos}}\n\nOpen the overdue queue in the admin console: {{adminUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (4801, 'OPEN_API_KEY_UNUSED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'API key {{keyName}} has not been used for {{idleDays}} days',
   'Your listing API key {{keyName}} ({{keyPrefix}}) has not been used for {{idleDays}} days.\n\nLast used (UTC): {{lastUsed}}\n\nIt keeps working until it is revoked or expires. If nobody needs it, revoke it to reduce risk: {{adminUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
