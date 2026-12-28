-- 归属：notification。自提逾期不退款，改为催领（用户 2026-12-28 决定，变更 cn-#144，设计 24 页 §5.5、§5.7）。
UPDATE event_template_mapping SET event_type = 'PickupOverdue', condition_expr = '', updated_at = UTC_TIMESTAMP(3) WHERE id = 5832;
UPDATE event_template_mapping SET condition_expr = '', updated_at = UTC_TIMESTAMP(3) WHERE id = 5833;
UPDATE notification_template SET body = '请在 {{holdUntil}} 前到{{storeName}}取货。逾期未取不退款，请尽快来取。', updated_at = UTC_TIMESTAMP(3)
 WHERE template_code = 'PICKUP_EXPIRING' AND channel = 'INBOX' AND locale = 'zh-CN';
UPDATE notification_template SET subject = '订单 {{orderNo}} 已过取货时间',
       body = '您的商品还在{{storeName}}，请尽快来取，由店员为您交货。逾期未取不退款。', updated_at = UTC_TIMESTAMP(3)
 WHERE template_code = 'PICKUP_EXPIRED' AND channel = 'INBOX' AND locale = 'zh-CN';
