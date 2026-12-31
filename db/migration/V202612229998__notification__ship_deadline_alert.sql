-- 归属：notification。中国站发货期限提醒（cn-#166），运营邮件，id 9690。收件人是员工，中文正文放 en-US 行（同 B2B_STAFF_* 的做法）；美国站不发这个事件。
--   SHIP_DEADLINE_ALERT  orderNo、deliveryNo、state、shipBy、adminUrl
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (9690, 'ShipDeadlineAlert', 'OPS', 'SHIP_DEADLINE_ALERT', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (9690, 'SHIP_DEADLINE_ALERT', 'EMAIL', 'en-US', 'TRANSACTIONAL', '订单 {{orderNo}} {{state}}，请发货或退款',
   '订单 {{orderNo}}（发货单 {{deliveryNo}}）{{state}}，还没有发货。\n\n发货期限：{{shipBy}}（北京时间）\n\n请尽快寄出并在发货中心扫码出库；不能发货的请给买家取消退款。需要延后的，在发货中心登记新的预计发货日，系统会通知买家。\n微信小程序订单超过 48 小时不发货，微信会发警告，连续三天不处理可能暂停小程序交易。\n\n打开发货中心：{{adminUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
