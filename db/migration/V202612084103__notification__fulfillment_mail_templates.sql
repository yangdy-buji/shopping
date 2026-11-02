-- 归属：notification（通知与统计 §2；迭代 3 切片 1 履约邮件，设计变更 iteration-3 #55）。
-- 发货邮件按包裹（PackageShipped → ORDER_SHIPPED）；FTC 延迟通知（DelayNoticeSent → SHIPMENT_DELAYED 视为同意型 /
-- SHIPMENT_DELAY_CONSENT_REQUIRED 须明确同意型）；超期未同意自动取消（ShipmentCancelRequired → ORDER_AUTO_CANCELED）。
-- id 段：映射 40–49、模板 140–149（与并行切片错开）。
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (40, 'PackageShipped', 'BUYER', 'ORDER_SHIPPED', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3)),
  (41, 'DelayNoticeSent', 'BUYER', 'SHIPMENT_DELAYED', JSON_ARRAY('EMAIL'), 'consentRequired == false', 1, UTC_TIMESTAMP(3)),
  (42, 'DelayNoticeSent', 'BUYER', 'SHIPMENT_DELAY_CONSENT_REQUIRED', JSON_ARRAY('EMAIL'), 'consentRequired == true', 1, UTC_TIMESTAMP(3)),
  (43, 'ShipmentCancelRequired', 'BUYER', 'ORDER_AUTO_CANCELED', JSON_ARRAY('EMAIL'), 'reason in (DELAY_NOT_CONSENTED, SELLER_OVERDUE)', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (140, 'ORDER_SHIPPED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your order {{orderNo}} has shipped',
   'Good news! A package from your order {{orderNo}} is on its way.\n\n{{itemsText}}\n\nCarrier: {{carrierName}}\nTracking number: {{trackingNo}}\n{{estimatedDeliveryLine}}Track your package: {{trackingUrl}}\n\nView your order: {{orderUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (141, 'SHIPMENT_DELAYED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your order {{orderNo}} is delayed',
   'We are sorry, but we will not be able to ship your order {{orderNo}} by {{originalShipBy}} as promised.\n\nThe new expected ship date is {{newShipBy}}.\n\nYou may either:\n- Agree to wait for the new ship date, or\n- Cancel the order and receive a full refund.\n\nIf we do not hear from you by {{consentDeadline}}, we will treat it as your consent to the delay. You can cancel any time before the order ships.\n\nRespond here: {{orderUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (142, 'SHIPMENT_DELAY_CONSENT_REQUIRED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Action needed: your order {{orderNo}} is delayed',
   'We are sorry, but we will not be able to ship your order {{orderNo}} by {{originalShipBy}}.\n\n{{newShipByLine}}\n\nPlease tell us whether you agree to wait or would like to cancel for a full refund. If we do not receive your consent by {{consentDeadline}}, we will cancel the order and refund you in full.\n\nRespond here: {{orderUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (143, 'ORDER_AUTO_CANCELED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your order {{orderNo}} has been canceled',
   'We were unable to ship the items in your order {{orderNo}} in time, so we have canceled them. You will receive a full refund for the canceled items to your original payment method.\n\nView your order: {{orderUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
