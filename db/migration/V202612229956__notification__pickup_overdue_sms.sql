-- 归属：notification。自提逾期未取的短信（变更 cn-#144，设计 24 页 §5.7）：只发这一种，其余走站内信。
-- 映射缺省停用：阿里云模板审核通过并配好 ALIYUN_SMS_TEMPLATES（PICKUP_OVERDUE:SMS_xxx）后，在后台通知模板页启用。
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (5834, 'PickupOverdue', 'BUYER', 'PICKUP_OVERDUE', JSON_ARRAY('SMS'), '', 0, UTC_TIMESTAMP(3));
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (9666, 'PICKUP_OVERDUE', 'SMS', 'zh-CN', 'TRANSACTIONAL', NULL,
   '您的自提订单{{orderNo}}已过取货时间，请尽快到{{storeName}}取货，逾期未取不退款。', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
