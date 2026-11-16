-- 归属：notification。id 段 8900–8909。员工身份接入 Passport（变更 5-#785，规格 §7.8，计划 Task 8）：
-- 本地应急账号每次登录给 shop.auth.break-glass.notify 的邮箱发通知（用户模块 sendNow，收件人类型 ADMIN）。
-- 只带时间、账号掩码、账号 ID 与来源 IP，不含完整邮箱。安全提醒：临时故障照常重投（不进 SyncRetryPayloads.NOT_RETRIED）。
-- BREAK_GLASS_RESET（8901）：重置应急账号的凭证时同样通知（重置人拿到初始密码，可自己绑定 TOTP，凭证在 Passport 管控之外），另带操作人 ID。
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (8900, 'BREAK_GLASS_LOGIN', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Break-glass sign-in to the VS Mall admin console',
   'A break-glass (emergency local) account just signed in to the admin console.\n\nTime (UTC): {{timeUtc}}\nTime (Los Angeles): {{timeLosAngeles}}\nAccount: {{account}} (ID {{accountId}})\nIP address: {{ip}}\n\nThe session ends after 2 hours. If this sign-in was not part of an approved incident or drill, disable break-glass login (shop.auth.break-glass.enabled=false) and reset this account right away.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (8901, 'BREAK_GLASS_RESET', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Break-glass credentials reset in the VS Mall admin console',
   'The password and authenticator of a break-glass (emergency local) account were just reset in the admin console.\n\nTime (UTC): {{timeUtc}}\nTime (Los Angeles): {{timeLosAngeles}}\nAccount: {{account}} (ID {{accountId}})\nReset by: staff ID {{operatorId}}\nIP address: {{ip}}\n\nWhoever holds the new initial password can bind their own authenticator to this account. If this reset was not part of an approved incident, drill or custodian change, reset the account again and review the operator.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
