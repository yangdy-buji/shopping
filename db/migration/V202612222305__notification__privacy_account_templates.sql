-- 归属：notification（隐私与合规“权利请求编排”第 7 步回执、“各领域改动 · 用户”注销确认；用户“账号安全与找回”更换邮箱）。
-- 一期收尾 A1 / A2，设计变更 iteration-4 #307、#315、#316。用户模块经 sendNow 同步发送；变量不含正文以外的个人信息。
-- 模板 id 段 3030–3049（切片 U）。
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (3030, 'PRIVACY_REQUEST_COMPLETED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your privacy request is complete ({{requestNo}})',
   'We have finished processing your request to {{requestType}} your personal information.\n\n{{resultLine}}\n{{noteLine}}\n\nRequest number: {{requestNo}}\nYou can review your privacy requests at any time: {{requestsUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3031, 'PRIVACY_REQUEST_EXTENDED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'We need more time for your privacy request ({{requestNo}})',
   'We need more time to complete your request to {{requestType}} your personal information.\n\nReason: {{reason}}\nWe will respond by {{newDueDate}}.\n\nRequest number: {{requestNo}}\nYou can review your privacy requests at any time: {{requestsUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3032, 'PRIVACY_REQUEST_REJECTED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'We could not complete your privacy request ({{requestNo}})',
   'We were not able to complete your request to {{requestType}} your personal information.\n\nReason: {{reason}}\n\nIf you have questions, reply through our Contact Us page. You can review your privacy requests at any time: {{requestsUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3033, 'PRIVACY_REQUEST_DUE_SOON', 'EMAIL', 'en-US', 'OPS', 'Privacy request {{requestNo}} is due on {{dueDate}}',
   'Privacy request {{requestNo}} ({{requestType}}) must be answered by {{dueDate}}.\n\nOpen it in the admin console: {{adminUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3034, 'ACCOUNT_CLOSED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your account has been closed',
   'As you requested, we have closed your account and deleted or de-identified your personal information (request {{requestNo}}).\n\nWe keep order, payment and tax records as required by law, without linking them to your contact details. You will not receive further emails from us about this account.\n\nIf you did not request this, contact us right away: {{contactUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3035, 'EMAIL_CHANGED_OLD', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'The email address on your account was changed',
   'The email address used to sign in to your account was changed to {{newEmailMasked}} on {{changedAt}}.\n\nIf you made this change, no action is needed.\nIf you did not, undo the change within 7 days: {{undoUrl}}\nUndoing it signs out every device and restores this email address.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3036, 'EMAIL_CHANGED_NEW', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your new sign-in email is confirmed',
   'From now on, sign in with this email address. We signed out your other devices for your security.\n\nIf you did not make this change, contact us right away: {{contactUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (3037, 'EMAIL_CHANGE_REVERTED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your email change was undone',
   'We restored this email address as the sign-in email for your account and signed out every device. If you did not request this, contact us: {{contactUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
