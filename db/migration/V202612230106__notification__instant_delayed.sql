-- 归属：notification。同城即时配送一直没人接单时给买家的站内信（变更 cn-#170，设计 24 页 §6.3）；只有中国站有即时配送，模板只有 zh-CN。
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (5890, 'InstantRiderDelayed', 'BUYER', 'INSTANT_RIDER_DELAYED', JSON_ARRAY('INBOX'), '', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (9700, 'INSTANT_RIDER_DELAYED', 'INBOX', 'zh-CN', 'TRANSACTIONAL', '订单 {{orderNo}} 还没有骑手接单',
   '附近骑手较少，{{storeName}}正在想办法。您可以继续等，也可以打开订单取消，款项全额原路退回；急用时可以重新下单选到店自提或快递。', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

-- 门店送不了即时配送单时也用这条，文字改为两种都适用
UPDATE notification_template SET subject = '订单 {{orderNo}} 已由门店取消', body = '很抱歉，门店无法备齐或送出您的商品，订单已取消，款项将全额原路退回。', updated_at = UTC_TIMESTAMP(3)
 WHERE template_code = 'PICKUP_UNAVAILABLE' AND channel = 'INBOX' AND locale = 'zh-CN'
   AND body = '很抱歉，门店无法备齐您的商品，订单已取消，款项将全额原路退回。';
