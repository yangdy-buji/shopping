-- 归属：notification。开通、删除指纹 / 面容登录的安全提醒站内信（中国站变更 cn-#152）。
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (9667, 'AUTH_PASSKEY_ADDED', 'INBOX', 'zh-CN', 'TRANSACTIONAL', '已开启指纹或面容登录',
   '设备：{{device}}。如果不是你本人操作，请在“我的账号”的“指纹/面容登录”中删除这台设备，并尽快修改密码。', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (9668, 'AUTH_PASSKEY_ADDED', 'INBOX', 'en-US', 'TRANSACTIONAL', 'Fingerprint or face sign-in turned on',
   'Device: {{device}}. If this was not you, remove that device from your account page and change your password.', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (9669, 'AUTH_PASSKEY_REMOVED', 'INBOX', 'zh-CN', 'TRANSACTIONAL', '已删除指纹或面容登录',
   '设备：{{device}}。这台设备不能再用指纹或面容登录。如果不是你本人操作，请尽快修改密码。', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (9670, 'AUTH_PASSKEY_REMOVED', 'INBOX', 'en-US', 'TRANSACTIONAL', 'Fingerprint or face sign-in removed',
   'Device: {{device}}. It can no longer sign in with a fingerprint or face. If this was not you, change your password.', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
