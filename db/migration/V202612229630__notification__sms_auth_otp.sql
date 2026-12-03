-- 短信验证码模板（中国站 cn-#12、cn-#27）：手机号验证码登录经通知模块发 SMS（模板 AUTH_OTP / 渠道 SMS）。
-- 阿里云等模板短信供应商不发这里的正文，按连接参数 templates（AUTH_OTP:SMS_xxx）选阿里云上审核过的模板，只传变量 code；
-- 正文用于发送日志对照与自由正文供应商。账号语言固定 en-US 时选 en-US 版本（通知按收件人语言选模板，变更 iteration-5 #529）。
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (9630, 'AUTH_OTP', 'SMS', 'en-US', 'TRANSACTIONAL', NULL,
   'Your verification code is {{code}}. It expires in 10 minutes. Do not share it with anyone.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (9631, 'AUTH_OTP', 'SMS', 'zh-CN', 'TRANSACTIONAL', NULL,
   '您的验证码为 {{code}}，10 分钟内有效，请勿泄露给他人。',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
