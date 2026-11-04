-- 归属：notification。到货通知（通知与统计 §2：StockAlertTriggered → BACK_IN_STOCK，MARKETING；波次 3 切片 U1，变更 iteration-5 #200–#202）。
-- 邮件按营销邮件的形式发送（页脚、实体地址、List-Unsubscribe）；依据是买家对这件商品的明确订阅，所以页脚单独一份，如实写明原因。
-- 买家端 #23 消息中心也列了到货提醒，另发站内信（受 MARKETING_INBOX 约束）。id 段 4510–4519 归切片 U1。
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (4510, 'BACK_IN_STOCK', 'EMAIL', 'en-US', 'MARKETING', '{{productTitle}} is back in stock',
   'An item you asked us to watch is back in stock:\n\n{{productTitle}}\n{{productUrl}}\n\nQuantities may be limited, and prices and availability can change. This doesn''t reserve an item for you.\n\nThis is a one-time alert. To hear about this item again, sign up on its page.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (4511, 'BACK_IN_STOCK', 'INBOX', 'en-US', 'MARKETING', 'Back in stock',
   '{{productTitle}} is back in stock. Quantities may be limited.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (4512, 'BACK_IN_STOCK_EMAIL_FOOTER', 'EMAIL', 'en-US', 'MARKETING', NULL,
   '--\nThis is a promotional email. You receive it because you asked us to tell you when this item is back in stock.\nUnsubscribe from back-in-stock emails: {{unsubscribeUrl}}\nManage email preferences: {{preferencesUrl}}\n{{companyName}}, {{companyAddress}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (4510, 'StockAlertTriggered', 'BUYER', 'BACK_IN_STOCK', JSON_ARRAY('EMAIL', 'INBOX'), '', 1, UTC_TIMESTAMP(3));
