-- 归属：notification。id 段 5820–5829。变更 iteration-5 #552、#553：
-- ① 赔付与退款补发的券到期提醒按交易类发（不要营销同意）：COUPON_NOTICE_SERVICE；营销券仍是 COUPON_NOTICE（MARKETING，走同意闸门）
-- ② 退款永久失败、转线下退款时告诉买家：REFUND_OFFLINE_REQUIRED（交易类邮件 + 站内信）
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (5820, 'CouponExpiring', 'BUYER', 'COUPON_NOTICE_SERVICE', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3)),
  (5821, 'RefundFailed', 'BUYER', 'REFUND_OFFLINE_REQUIRED', JSON_ARRAY('EMAIL', 'INBOX'), '', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (5820, 'COUPON_NOTICE_SERVICE', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your store credit expires soon',
   'The store credit {{couponName}} we issued to you expires on {{validTo}}.\n\nIt is applied at checkout when you choose it. See it here: {{couponsUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5821, 'REFUND_OFFLINE_REQUIRED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'We need another way to send your refund for order {{orderNo}}',
   'We could not return {{amount}} for order {{orderNo}} to your original payment method (for example, the card was closed).\n\nOur team will contact you within 2 business days to send it by check or bank transfer. You do not need to do anything now.\n\nQuestions? {{contactUrl}}\nYour orders: {{ordersUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5822, 'REFUND_OFFLINE_REQUIRED', 'INBOX', 'en-US', 'TRANSACTIONAL', 'Your refund for order {{orderNo}} will be sent another way',
   'We could not return {{amount}} to your original payment method. Our team will contact you to send it by check or bank transfer.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
