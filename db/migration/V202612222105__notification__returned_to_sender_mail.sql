-- 归属：notification（一期收尾切片 O，变更 iteration-4 #392）。包裹退回发件人、仓库收回后售后建系统单时通知买家
-- （AftersaleCreated，systemTrigger = RETURN_TO_SENDER → AFTERSALE_RETURNED_TO_SENDER），附售后详情链接：地址原因可在 7 天内改地址免费重发，
-- 否则退款。id 段：映射 380、模板 380（与并行切片错开）。
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (380, 'AftersaleCreated', 'BUYER', 'AFTERSALE_RETURNED_TO_SENDER', JSON_ARRAY('EMAIL'), 'systemTrigger == RETURN_TO_SENDER', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (380, 'AFTERSALE_RETURNED_TO_SENDER', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'A package from your order {{orderNo}} was returned to us',
   'The carrier could not deliver a package from your order {{orderNo}} and returned it to us.\n\nIf it was returned because of an address problem, you can choose a delivery address within 7 days and we will ship it again for free. Otherwise, or if you do not choose, we will refund the items to your original payment method.\n\nSee your options: {{returnUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
