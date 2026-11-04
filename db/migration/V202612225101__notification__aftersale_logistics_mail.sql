-- 归属：notification（验收修复 B，变更 iteration-5 #320、#321、#323、#325、#333、#335–#337、#343）。
-- 售后批准与退款邮件、丢件 / 物流异常 / 未揽收通知、改地址确认、3DS 待验证、预算告警、API Key 未使用映射；服务模板 3906 / 3907 / 3909 改走版本行。
-- id 段：映射与模板 5100–5139。邮件只带单号、金额、州与邮编前 3 位、链接，不含姓名与完整地址。

-- 售后：批准、退款必发邮件（设计“关键节点”按主流电商口径，其余节点只有站内信）
UPDATE event_template_mapping
   SET channels = JSON_ARRAY('EMAIL', 'INBOX'), version = version + 1, updated_at = UTC_TIMESTAMP(3)
 WHERE event_type = 'AftersaleRefunded' AND recipient_role = 'BUYER' AND template_code = 'REFUND_ISSUED';

INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (5100, 'AftersaleStatusChanged', 'BUYER', 'RETURN_APPROVED', JSON_ARRAY('EMAIL'), 'to == WAIT_BUYER_RETURN', 1, UTC_TIMESTAMP(3)),
  (5101, 'AftersaleRefunded', 'BUYER', 'ORDER_CANCELED', JSON_ARRAY('EMAIL'), 'systemTrigger == BUYER_CANCEL_IN_COOLING', 1, UTC_TIMESTAMP(3)),
  (5102, 'AftersaleChoiceRequired', 'BUYER', 'PACKAGE_LOST_CHOICE', JSON_ARRAY('EMAIL', 'INBOX'), 'choiceNode == LOST_CHOICE', 1, UTC_TIMESTAMP(3)),
  (5103, 'LogisticsException', 'BUYER', 'LOGISTICS_ISSUE', JSON_ARRAY('EMAIL', 'INBOX'), '', 1, UTC_TIMESTAMP(3)),
  (5104, 'TrackingNotActivated', 'BUYER', 'TRACKING_NOT_ACTIVATED', JSON_ARRAY('EMAIL', 'INBOX'), 'stage == SUSPECTED_FAKE', 1, UTC_TIMESTAMP(3)),
  (5105, 'OrderAddressChanged', 'BUYER', 'ORDER_ADDRESS_CHANGED', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3)),
  (5106, 'PayFailed', 'BUYER', 'PAYMENT_ACTION_REQUIRED', JSON_ARRAY('EMAIL'), 'failReason == AUTH_REQUIRED', 1, UTC_TIMESTAMP(3)),
  (5110, 'PaymentActionRequired', 'BUYER', 'PAYMENT_ACTION_REQUIRED', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3)),
  (5107, 'BudgetAlert', 'OPS', 'PROMOTION_ALERT', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3)),
  (5108, 'VoucherRedemptionReversed', 'BUYER', 'VOUCHER_REDEMPTION_REVERSED', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3)),
  -- 用户模块的任务发信前查这一行（不是领域事件，event_type 只作运营页展示，同 UserClosed）
  (5109, 'OpenApiKeyIdle', 'OPS', 'OPEN_API_KEY_UNUSED', JSON_ARRAY('EMAIL'), '', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (5100, 'RETURN_APPROVED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your return for order {{orderNo}} is approved',
   'We approved your return {{aftersaleNo}} for order {{orderNo}}.\n\n{{returnInstructions}}{{returnByLine}}\n\nReturn details: {{returnUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5101, 'REFUND_ISSUED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'We refunded {{refundAmount}} for order {{orderNo}}',
   'We refunded {{refundAmount}} for order {{orderNo}} to your original payment method. {{refundNote}}\n\nYour bank usually posts it within 5-10 business days.\n\nDetails: {{returnUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5102, 'ORDER_CANCELED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your order {{orderNo}} was canceled',
   'We canceled order {{orderNo}} as you asked and refunded {{refundAmount}} to your original payment method.\n\nYour bank usually posts it within 5-10 business days.\n\nDetails: {{returnUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5103, 'PACKAGE_LOST_CHOICE', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'A package from order {{orderNo}} appears to be lost',
   'A package from order {{orderNo}} has stopped moving and appears to be lost. We are sorry.\n\nPlease choose a refund or a free replacement by {{choiceDeadline}}. If we do not hear from you by then, we will refund the items to your original payment method.\n\nChoose now: {{returnUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5104, 'PACKAGE_LOST_CHOICE', 'INBOX', 'en-US', 'TRANSACTIONAL', 'A package from order {{orderNo}} appears to be lost',
   'Please choose a refund or a free replacement by {{choiceDeadline}}. If you do not choose, we will refund the items.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5105, 'LOGISTICS_ISSUE', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'A delivery problem with order {{orderNo}}',
   'The carrier reported a problem delivering a package from order {{orderNo}}. We are looking into it and will send you an update. You do not need to do anything yet.\n\nTrack your order: {{orderUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5106, 'LOGISTICS_ISSUE', 'INBOX', 'en-US', 'TRANSACTIONAL', 'A delivery problem with order {{orderNo}}',
   'The carrier reported a problem delivering a package. We are looking into it and will send you an update.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5107, 'TRACKING_NOT_ACTIVATED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Order {{orderNo}} has no carrier updates',
   'Order {{orderNo}} was marked as shipped, but the carrier has not scanned it yet. If you would rather not wait, you can request a refund without returning anything.\n\nRequest a refund: {{refundUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5108, 'TRACKING_NOT_ACTIVATED', 'INBOX', 'en-US', 'TRANSACTIONAL', 'Order {{orderNo}} has no carrier updates',
   'The carrier has not scanned this order yet. You can request a refund without returning anything.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5109, 'ORDER_ADDRESS_CHANGED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'The shipping address on order {{parentOrderNo}} was changed',
   'The shipping address on order {{parentOrderNo}} was changed to an address in {{newState}} {{newZip3}}xx.\n\nIf you did not make this change, contact us right away and change your password.\n\nOrder details: {{orderUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5110, 'PAYMENT_ACTION_REQUIRED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Verify your payment for order {{parentOrderNo}}',
   'Your bank needs you to verify the payment for order {{parentOrderNo}}, and it has not been completed. Your order is on hold until then.\n\nComplete payment: {{payUrl}}\n\nIf you already paid, you can ignore this email.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5111, 'PROMOTION_ALERT', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Budget alert: {{refType}} {{refId}} is at {{percent}}%',
   '{{refType}} {{refId}} has used {{used}} of its {{budget}} budget ({{percent}}%).\n\n{{consequence}}\n\nOpen the admin console: {{adminUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5113, 'AUTH_SOCIAL_UNBOUND', 'EMAIL', 'en-US', 'TRANSACTIONAL', '{{provider}} sign-in removed from your Yuanyuan account',
   '{{provider}} sign-in was removed from your account. You can still sign in with a code sent to this email.\n\nIf you did not do this, contact us right away.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5112, 'VOUCHER_REDEMPTION_REVERSED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'A redemption on your voucher was reversed',
   'A redemption on your voucher from order {{orderNo}} was reversed, so please disregard our earlier message. You now have {{remainingUses}} use(s) left.\n\nView your voucher: {{voucherUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

-- 模板 3906、3907 曾被 V202612224903 原地改正文（变更 #288）：已发布版本不可改（发送日志按版本重发），这里恢复 v1 原文，新文案进新版本行。
-- 新版本同时把“退服务费”做成变量（INCLUDED 服务没有钱可退，变更 #336）；3909 同样升版本。
-- 版本号按现有最大版本 + 1（后台可能已存过草稿或发布过版本）；之后把同模板其他 ACTIVE 置 RETIRED。
UPDATE notification_template
   SET body = 'Your item from order {{orderNo}} has been delivered. Please pick a time for your service. If it is not booked within 60 days of delivery, we will cancel it and refund the service fee.\n\nBook now: {{serviceUrl}}',
       updated_at = UTC_TIMESTAMP(3)
 WHERE id = 3906 AND version = 1;
UPDATE notification_template
   SET body = 'The service on order {{orderNo}} was not booked within 60 days of delivery, so we canceled it. The service fee will be refunded to your original payment method.\n\nDetails: {{serviceUrl}}',
       updated_at = UTC_TIMESTAMP(3)
 WHERE id = 3907 AND version = 1;

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, version, status, created_at, updated_at)
SELECT 5120, 'SERVICE_BOOK_REMINDER', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Book your service appointment',
       'Please pick a time for the service on order {{orderNo}}. If it is not booked within 60 days, we will cancel it{{refundClause}}.\n\nBook now: {{serviceUrl}}',
       COALESCE(MAX(version), 0) + 1, 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
  FROM notification_template WHERE template_code = 'SERVICE_BOOK_REMINDER' AND channel = 'EMAIL' AND locale = 'en-US';
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, version, status, created_at, updated_at)
SELECT 5121, 'SERVICE_SCHEDULE_EXPIRED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your service was canceled',
       'The service on order {{orderNo}} was not booked within 60 days, so we canceled it.{{refundSentence}}\n\nDetails: {{serviceUrl}}',
       COALESCE(MAX(version), 0) + 1, 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
  FROM notification_template WHERE template_code = 'SERVICE_SCHEDULE_EXPIRED' AND channel = 'EMAIL' AND locale = 'en-US';
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, version, status, created_at, updated_at)
SELECT 5122, 'SERVICE_FAILED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'We could not complete your service',
       'The service on order {{orderNo}} could not be completed.{{refundSentence}} Your item is not affected.\n\nDetails: {{serviceUrl}}',
       COALESCE(MAX(version), 0) + 1, 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
  FROM notification_template WHERE template_code = 'SERVICE_FAILED' AND channel = 'EMAIL' AND locale = 'en-US';

UPDATE notification_template
   SET status = 'RETIRED', updated_at = UTC_TIMESTAMP(3)
 WHERE template_code IN ('SERVICE_BOOK_REMINDER', 'SERVICE_SCHEDULE_EXPIRED', 'SERVICE_FAILED')
   AND channel = 'EMAIL' AND locale = 'en-US' AND status = 'ACTIVE' AND id NOT IN (5120, 5121, 5122);
