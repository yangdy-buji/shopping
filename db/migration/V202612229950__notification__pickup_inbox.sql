-- 归属：notification。门店自提的站内信（变更 cn-#144，设计 24 页 §5.7）：已备好、到期前提醒、到期退款、无法备货退款。内容不带取货码，点开订单查看。
-- 只有中国站有自提，模板只有 zh-CN；模板 id 段 9662–9665，映射 id 段 5830–5833。
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (5830, 'PickupReady', 'BUYER', 'PICKUP_READY', JSON_ARRAY('INBOX'), '', 1, UTC_TIMESTAMP(3)),
  (5831, 'PickupExpiring', 'BUYER', 'PICKUP_EXPIRING', JSON_ARRAY('INBOX'), '', 1, UTC_TIMESTAMP(3)),
  (5832, 'PickupRefundRequired', 'BUYER', 'PICKUP_EXPIRED', JSON_ARRAY('INBOX'), 'reason == EXPIRED', 1, UTC_TIMESTAMP(3)),
  (5833, 'PickupRefundRequired', 'BUYER', 'PICKUP_UNAVAILABLE', JSON_ARRAY('INBOX'), 'reason == UNAVAILABLE', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (9662, 'PICKUP_READY', 'INBOX', 'zh-CN', 'TRANSACTIONAL', '订单 {{orderNo}} 可以取货了',
   '您的商品已在{{storeName}}备好，请在 {{holdUntil}} 前取货。打开订单查看取货码。', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (9663, 'PICKUP_EXPIRING', 'INBOX', 'zh-CN', 'TRANSACTIONAL', '订单 {{orderNo}} 快到最晚取货时间',
   '请在 {{holdUntil}} 前到{{storeName}}取货，过期未取将自动取消并全额退款。', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (9664, 'PICKUP_EXPIRED', 'INBOX', 'zh-CN', 'TRANSACTIONAL', '订单 {{orderNo}} 已过取货期',
   '您没有在取货期内取货，订单已取消，款项将全额原路退回。', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (9665, 'PICKUP_UNAVAILABLE', 'INBOX', 'zh-CN', 'TRANSACTIONAL', '订单 {{orderNo}} 无法备货',
   '很抱歉，门店无法备齐您的商品，订单已取消，款项将全额原路退回。', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

UPDATE notification_template SET body = '感谢您的购买，我们已收到付款，发货或备好取货后会通知您。', updated_at = UTC_TIMESTAMP(3)
 WHERE template_code = 'ORDER_CONFIRMED' AND channel = 'INBOX' AND locale = 'zh-CN'
   AND body = '感谢您的购买，我们已收到付款，发货后会通知您。';
