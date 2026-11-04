-- 归属：notification（用户决定落地切片 D2，变更 iteration-4 #407）。赔付券部分退款补发（营销 CouponIssued，reason = REFUND_REISSUE）时
-- 通知买家：退款场景专用的交易类模板 COUPON_REFUND_REISSUED（邮件 + 站内信），说明金额、有效期与使用方式，不含营销内容。
-- 其他发券（领取、批量发放、客服赔付）不映射本模板，原有通知不变。id 段：映射 / 模板 3101–3102（与并行切片错开）。
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (3101, 'CouponIssued', 'BUYER', 'COUPON_REFUND_REISSUED', JSON_ARRAY('EMAIL', 'INBOX'), 'reason == REFUND_REISSUE', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (3101, 'COUPON_REFUND_REISSUED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your refund included a store credit — we''ve reissued it',
   'Your refund for request {{aftersaleNo}} included an amount you had paid with a store credit coupon. Store credit can''t be refunded to your card, so we''ve reissued that part to you as a new coupon.\n\nAmount: {{amount}}\nValid until: {{validTo}}\n\nHow to use it: the coupon is already in your account. At checkout it is applied automatically when it gives you the best price, or you can choose it under Coupons. It can''t be exchanged for cash.\n\nSee your coupons: {{couponsUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3102, 'COUPON_REFUND_REISSUED', 'INBOX', 'en-US', 'TRANSACTIONAL', 'Your refund included a store credit — we''ve reissued it',
   'Part of your refund for request {{aftersaleNo}} was store credit. We''ve reissued {{amount}} as a new coupon, valid until {{validTo}}. It''s applied at checkout automatically when it gives you the best price.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
