-- 归属：notification。商家后台邮件（变更 iteration-5 #1065），模板 id 9671–9675。由接口模块直接发，收件人类型 SELLER_STAFF（只用 address）。
--   SELLER_INVITE              sellerName、loginUrl
--   SELLER_APPLICATION_RESULT  sellerName、resultText、note、loginUrl
-- AUTH_OTP 补中文邮件：中国站商家用邮箱验证码登录，之前邮件只有英文。
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (9671, 'SELLER_INVITE', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'You are invited to join {{sellerName}}',
   'Hello,\n\nYou have been invited to the seller account of {{sellerName}}.\n\nOpen this page and sign in with this email address. We will email you a verification code each time, so there is no password to set:\n{{loginUrl}}\n\nIf you did not expect this invitation, you can ignore this email.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (9672, 'SELLER_INVITE', 'EMAIL', 'zh-CN', 'TRANSACTIONAL', '邀请您加入商家“{{sellerName}}”',
   '您好：\n\n邀请您使用商家“{{sellerName}}”的商家后台。\n\n打开下面的页面，用本邮箱登录。每次登录我们会发送验证码，不需要设置密码：\n{{loginUrl}}\n\n如果您不了解这项邀请，请忽略本邮件。',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (9673, 'SELLER_APPLICATION_RESULT', 'EMAIL', 'en-US', 'TRANSACTIONAL', '{{sellerName}}: {{resultText}}',
   'Hello,\n\nWe have reviewed the information submitted for {{sellerName}}.\n\nResult: {{resultText}}\n{{note}}\n\nOpen the seller portal to continue:\n{{loginUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (9674, 'SELLER_APPLICATION_RESULT', 'EMAIL', 'zh-CN', 'TRANSACTIONAL', '{{sellerName}}：{{resultText}}',
   '您好：\n\n商家“{{sellerName}}”提交的资料已审核。\n\n结果：{{resultText}}\n{{note}}\n\n打开商家后台继续：\n{{loginUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (9675, 'AUTH_OTP', 'EMAIL', 'zh-CN', 'TRANSACTIONAL', '您的验证码：{{code}}',
   '您的验证码为 {{code}}。\n\n10 分钟内有效，请勿泄露给他人。如果不是您本人操作，请忽略本邮件。',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
