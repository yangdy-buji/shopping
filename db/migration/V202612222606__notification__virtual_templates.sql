-- 归属：notification（迭代 5 切片 5A：服务券与数字凭证邮件，变更 iteration-5 #22）。
-- 邮件只带“查看”链接（需登录），不放二维码、券码、备用码或凭证内容；交易类消息不夹带营销内容。id 段：映射与模板 2600–2609。
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (2600, 'FulfillmentSucceeded', 'BUYER', 'VOUCHER_ISSUED',      JSON_ARRAY('EMAIL'), 'type == VOUCHER',    1, UTC_TIMESTAMP(3)),
  (2601, 'FulfillmentSucceeded', 'BUYER', 'CREDENTIAL_ISSUED',   JSON_ARRAY('EMAIL'), 'type == CREDENTIAL', 1, UTC_TIMESTAMP(3)),
  (2602, 'VoucherRedeemed',      'BUYER', 'VOUCHER_REDEEMED',    JSON_ARRAY('EMAIL'), '',                1, UTC_TIMESTAMP(3)),
  (2603, 'VoucherExpiring',      'BUYER', 'VOUCHER_EXPIRY',      JSON_ARRAY('EMAIL'), '',                1, UTC_TIMESTAMP(3)),
  (2604, 'CredentialPoolLow',    'OPS',   'CREDENTIAL_POOL_LOW', JSON_ARRAY('EMAIL'), '',                1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (2600, 'VOUCHER_ISSUED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your vouchers for order {{orderNo}} are ready',
   'Thanks for your order {{orderNo}}. Your {{count}} voucher(s) are ready to use and are valid until {{validTo}}.\n\nTo use a voucher, sign in and open it in My vouchers, then show the QR code at the store. The code refreshes every minute, so please don''t share screenshots.\n\nMy vouchers: {{vouchersUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (2601, 'CREDENTIAL_ISSUED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your code for order {{orderNo}} is ready',
   'Thanks for your order {{orderNo}}. Your {{count}} code(s) are ready.\n\nFor your security we don''t send codes by email. Sign in and verify your identity to view them. Once a code has been viewed it can only be refunded if it doesn''t work.\n\nView your codes: {{codesUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (2602, 'VOUCHER_REDEEMED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your voucher was used',
   'Your voucher from order {{orderNo}} was just used {{uses}} time(s). Uses left: {{remainingUses}}.\n\nIf you didn''t use it, contact us right away.\n\nVoucher details: {{voucherUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (2603, 'VOUCHER_EXPIRY', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your voucher expires on {{validTo}}',
   'Your voucher from order {{orderNo}} has {{remainingUses}} use(s) left and expires on {{validTo}}.\n\nVouchers with an automatic refund policy are refunded for unused uses after they expire.\n\nVoucher details: {{voucherUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (2604, 'CREDENTIAL_POOL_LOW', 'EMAIL', 'en-US', 'OPS', '[Ops] Code pool low for offer {{offerId}}',
   'Only {{available}} code(s) are left for offer {{offerId}} (alert threshold {{threshold}}). Orders that can''t get a code wait in the retry queue.\n\nImport more codes: {{adminUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
