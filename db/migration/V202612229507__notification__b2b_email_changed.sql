-- 归属：notification。模板 id 8946–8949。B2B 采购商更正邮箱（设计 22-B2B 贸易站 §5.1，b2b-#39）：由代码直接发（不走事件映射），业务身份 self.voyageseek.2b，
-- 收件人类型 B2B_CONTACT，回信到 partners@。
--   B2B_EMAIL_CHANGED  无变量：发给旧地址（只有验证过的才发），不含新地址
--   B2B_EMAIL_VERIFY   verifyUrl：发给新地址，写明是工作人员登记的
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (8946, 'B2B_EMAIL_CHANGED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'The email address on your VoyageSeek account was changed',
   'Hello,\n\nOur team updated the email address registered for your VoyageSeek account. This address can no longer be used to sign in, and links sent to it earlier no longer work.\n\nIf you did not ask for this change, please reply to this email as soon as possible so that we can check it and restore your address.\n\nVoyageSeek',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (8947, 'B2B_EMAIL_CHANGED', 'EMAIL', 'zh-CN', 'TRANSACTIONAL', '您的 VoyageSeek 登记邮箱已更正',
   '您好：\n\n我们的工作人员更正了您在 VoyageSeek 登记的邮箱。这个地址不能再用来登录，之前发到这里的链接也已失效。\n\n如果不是您本人要求的，请尽快直接回复本邮件联系我们，我们会核实并恢复。\n\nVoyageSeek',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (8948, 'B2B_EMAIL_VERIFY', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Please verify your email address for VoyageSeek',
   'Hello,\n\nA member of the VoyageSeek team registered this email address for a business contact. If that is you, open this link to verify it and sign in:\n{{verifyUrl}}\n\nThe link works once and only for a limited time. If it no longer works, request a sign-in link on our website.\n\nIf you do not know VoyageSeek or did not expect this, please ignore this email. The address stays unverified.\n\nVoyageSeek',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (8949, 'B2B_EMAIL_VERIFY', 'EMAIL', 'zh-CN', 'TRANSACTIONAL', '请验证您在 VoyageSeek 登记的邮箱',
   '您好：\n\nVoyageSeek 的工作人员把这个邮箱登记为采购联系人的邮箱。如果是您本人，请打开下面的链接完成验证并登录：\n{{verifyUrl}}\n\n链接只能使用一次，且有时间限制；失效后可在网站上获取登录链接。\n\n如果您不了解 VoyageSeek，或这不是您，请忽略本邮件，这个邮箱会保持未验证。\n\nVoyageSeek',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
