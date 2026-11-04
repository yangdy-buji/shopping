-- 归属：notification（波次 1 遗留修复 W1F，变更 iteration-5 #182；通知与统计 §2 CompensationApproved）。赔付通过通知买家（邮件 + 站内信，交易类，无营销内容）：
-- 赔付券在同一事务发放，文案说已到账；人工打款说已批准、财务安排打款。id 段：映射 / 模板 4201–4206（与并行切片错开）。
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (4201, 'CompensationApproved', 'BUYER', 'COMPENSATION_COUPON_ISSUED', JSON_ARRAY('EMAIL', 'INBOX'), 'payoutMethod == COUPON', 1, UTC_TIMESTAMP(3)),
  (4202, 'CompensationApproved', 'BUYER', 'COMPENSATION_APPROVED', JSON_ARRAY('EMAIL', 'INBOX'), 'payoutMethod == MANUAL_PAYOUT', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (4203, 'COMPENSATION_COUPON_ISSUED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'We''ve added a store credit coupon to your account',
   'We''ve added a {{amount}} store credit coupon to your account as compensation (reference {{compensationNo}}).\n\nHow to use it: at checkout it is applied automatically when it gives you the best price, or you can choose it under Coupons. It can''t be exchanged for cash.\n\nSee your coupons and the expiry date: {{couponsUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (4204, 'COMPENSATION_COUPON_ISSUED', 'INBOX', 'en-US', 'TRANSACTIONAL', 'We''ve added a store credit coupon to your account',
   'We''ve added a {{amount}} store credit coupon to your account as compensation (reference {{compensationNo}}). It''s applied at checkout automatically when it gives you the best price.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (4205, 'COMPENSATION_APPROVED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your compensation has been approved',
   'Your compensation of {{amount}} has been approved (reference {{compensationNo}}). Our finance team will arrange the payment and will contact you if we need any details.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (4206, 'COMPENSATION_APPROVED', 'INBOX', 'en-US', 'TRANSACTIONAL', 'Your compensation has been approved',
   'Your compensation of {{amount}} has been approved (reference {{compensationNo}}). Our finance team will arrange the payment.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
