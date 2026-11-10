-- 归属：notification。小功能收尾 F2（变更 iteration-5 #484–#487）：WELCOME、COUPON_NOTICE 到期邮件、REFUND_FAILED、SUBMISSION_REVIEWED。id 段 5700–5719。
-- 正文不含个人信息与促销内容（COUPON_NOTICE 是提醒买家已有的券，归 MARKETING，走同意闸门、页脚与一键退订）。
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (5700, 'UserRegistered', 'BUYER', 'WELCOME', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3)),
  (5702, 'RefundFailed', 'OPS', 'REFUND_FAILED', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3)),
  (5703, 'ProductSubmissionReviewed', 'OPS', 'SUBMISSION_REVIEWED', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3));

-- 到期提醒原来只有站内信（映射 3016）：追加邮件渠道
UPDATE event_template_mapping
SET channels = JSON_ARRAY('INBOX', 'EMAIL'), updated_at = UTC_TIMESTAMP(3)
WHERE id = 3016 AND template_code = 'COUPON_NOTICE';

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (5700, 'WELCOME', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your account is ready',
   'Thanks for creating an account.\n\nYou can now track orders, start returns and manage your addresses:\n{{accountUrl}}\n\nNeed help? {{helpUrl}}\n\nIf you did not create this account, contact us: {{helpUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5701, 'COUPON_NOTICE', 'EMAIL', 'en-US', 'MARKETING', 'Your coupon expires soon',
   '{{couponName}} expires on {{validTo}}.\n\nSee your coupons: {{couponsUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5702, 'REFUND_FAILED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Refund {{refundNo}} failed',
   'Refund {{refundNo}} for order {{parentOrderNo}} failed.\n\nAmount: {{amount}}\nReason code: {{failCode}}\nNext step: {{nextStep}}\n\nOpen the refund in the admin console: {{adminUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5703, 'SUBMISSION_REVIEWED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Product submission {{submissionId}} {{result}}',
   'Product submission {{submissionId}} from the listing protocol was {{result}}.\n\nListing task: {{listingTaskId}}\n\nOpen it in the admin console: {{adminUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
