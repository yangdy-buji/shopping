-- 归属：notification（迭代 5 切片 5C，变更 iteration-5 #71）。召回触达：OrderRecallRefundRequired（带召回单号）→ 买家邮件 + 站内信
-- PRODUCT_RECALL（TRANSACTIONAL：营销退订不影响，硬退信 / 投诉仍抑制）。id 段：映射与模板 3280–3289（与并行切片错开）。
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (3280, 'OrderRecallRefundRequired', 'BUYER', 'PRODUCT_RECALL', JSON_ARRAY('EMAIL', 'INBOX'), 'recallNo != null', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (3280, 'PRODUCT_RECALL', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Important safety recall: {{recallTitle}}',
   'An item you bought in order {{orderNo}} is part of a product safety recall: {{recallTitle}}.\n\nPlease stop using the item now. You do not need to return it to us.\n\nWe are offering {{remedyText}} for this item. Items from this recall that had not shipped yet have been canceled and refunded automatically.\n\nRead the recall notice and request your remedy: {{recallUrl}}\n\nWe are sending this safety notice even if you have unsubscribed from marketing emails.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3281, 'PRODUCT_RECALL', 'INBOX', 'en-US', 'TRANSACTIONAL', 'Safety recall: {{recallTitle}}',
   'An item in order {{orderNo}} is being recalled. Stop using it and request {{remedyText}} (no return needed).',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
