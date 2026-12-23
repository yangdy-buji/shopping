-- 归属：notification。新设备登录提醒的站内信模板（中国站变更 cn-#88）：只有手机号的买家没有邮箱，此前收不到提醒。
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (9660, 'AUTH_NEW_DEVICE', 'INBOX', 'zh-CN', 'TRANSACTIONAL', '你的账号在新设备上登录',
   '登录设备：{{device}}。如果不是你本人操作，请在“我的账号”的已登录设备中退出该设备，并尽快修改密码。', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (9661, 'AUTH_NEW_DEVICE', 'INBOX', 'en-US', 'TRANSACTIONAL', 'New sign-in to your account',
   'Device: {{device}}. If this was not you, sign that device out from your account page and change your password.', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
