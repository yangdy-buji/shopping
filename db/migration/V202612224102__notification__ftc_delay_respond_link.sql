-- 归属：notification（迭代 6 切片 6C，变更 iteration-5 #172、#174）。FTC 延迟通知邮件的回复入口改为免登录链接 {{respondUrl}}（打开只看，点按钮才生效）；
-- 须明确同意模板写明未同意即取消退款，以及同意后发货前仍可取消。
UPDATE notification_template
SET body = 'We are sorry, but we will not be able to ship your order {{orderNo}} by {{originalShipBy}} as promised.\n\nThe new expected ship date is {{newShipBy}}.\n\nYou may either:\n- Agree to wait for the new ship date, or\n- Cancel the order and receive a full refund.\n\nIf we do not hear from you by {{consentDeadline}}, we will treat it as your consent to the delay. You can cancel any time before the order ships.\n\nRespond here (no sign-in needed): {{respondUrl}}\n\nView your order: {{orderUrl}}',
    updated_at = UTC_TIMESTAMP(3)
WHERE id = 141 AND template_code = 'SHIPMENT_DELAYED';

UPDATE notification_template
SET body = 'We are sorry, but we will not be able to ship your order {{orderNo}} by {{originalShipBy}}.\n\n{{newShipByLine}}\n\nPlease tell us whether you agree to wait or would like to cancel for a full refund. If we do not receive your consent by {{consentDeadline}}, your order will be canceled automatically and refunded in full. If you agree to wait, you can still cancel any time before the order ships.\n\nRespond here (no sign-in needed): {{respondUrl}}\n\nView your order: {{orderUrl}}',
    updated_at = UTC_TIMESTAMP(3)
WHERE id = 142 AND template_code = 'SHIPMENT_DELAY_CONSENT_REQUIRED';
