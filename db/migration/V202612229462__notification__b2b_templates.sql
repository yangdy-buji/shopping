-- 归属：notification。模板 id 8930–8940。B2B 贸易站步 2–3 的邮件模板（设计 22-B2B 贸易站 §8，b2b-#20），都由代码直接发（不走事件映射），
-- 发送时带业务身份 self.voyageseek.2b。变量是与调用方的约定，缺的变量会渲染成空串；链接一律由调用方给完整地址，模板不写死域名。文案不承诺时效。
-- 采购商（收件人类型 B2B_CONTACT，en-US 与 zh-CN，回信到 partners@）：
--   B2B_INQUIRY_CONFIRM       inquiryNo、items（每行一个商品的多行文本，没有商品时由调用方给一句说明）、verifyUrl
--   B2B_LOGIN_LINK            loginUrl
--   B2B_QUOTE_SENT            quoteNo、accountUrl
--   B2B_CHAT_REPLY_OFFLINE    accountUrl
-- 员工（收件人类型 ADMIN，OPS；中文内容放 en-US 行；不含联系人姓名、邮箱、电话与留言，到后台看）：
--   B2B_STAFF_NEW_OPPORTUNITY opportunityNo、inquiryType、source、market、items、opportunityUrl
--   B2B_STAFF_FOLLOW_DUE      opportunityNo、reason（如「下次跟进到期」「新商机还没有首次跟进」）、dueAt、opportunityUrl
--   B2B_STAFF_MESSAGE_PENDING sessionNo、waitingSince、chatUrl
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (8930, 'B2B_INQUIRY_CONFIRM', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'We received your inquiry {{inquiryNo}}',
   'Hello,\n\nThank you for contacting VoyageSeek. We have received your inquiry {{inquiryNo}}.\n\nProducts in this inquiry:\n{{items}}\n\nOpen this link to confirm your email address and follow the inquiry in your account:\n{{verifyUrl}}\n\nThe link works once and only for a limited time. You can request a new sign-in link on our website at any time.\n\nTo add details or files, simply reply to this email and keep the inquiry number in the subject.\n\nIf you did not send this inquiry, you can ignore this email.\n\nVoyageSeek',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (8931, 'B2B_INQUIRY_CONFIRM', 'EMAIL', 'zh-CN', 'TRANSACTIONAL', '已收到您的询盘 {{inquiryNo}}',
   '您好：\n\n感谢联系 VoyageSeek，我们已收到您的询盘 {{inquiryNo}}。\n\n询盘商品：\n{{items}}\n\n打开下面的链接确认邮箱，即可在账户里查看询盘：\n{{verifyUrl}}\n\n链接只能使用一次，且有时间限制；失效后可在网站上重新获取登录链接。\n\n需要补充说明或文件时，直接回复本邮件并保留主题里的询盘号即可。\n\n如果这不是您提交的询盘，请忽略本邮件。\n\nVoyageSeek',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (8932, 'B2B_LOGIN_LINK', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your VoyageSeek sign-in link',
   'Hello,\n\nOpen this link to sign in to your VoyageSeek account:\n{{loginUrl}}\n\nThe link works once and only for a limited time. If it no longer works, request a new one on our website.\n\nDo not forward this email. If you did not request this link, you can ignore it.\n\nVoyageSeek',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (8933, 'B2B_LOGIN_LINK', 'EMAIL', 'zh-CN', 'TRANSACTIONAL', '您的 VoyageSeek 登录链接',
   '您好：\n\n打开下面的链接登录 VoyageSeek 账户：\n{{loginUrl}}\n\n链接只能使用一次，且有时间限制；失效后请在网站上重新获取。\n\n请勿转发本邮件。如果不是您本人操作，请忽略。\n\nVoyageSeek',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (8934, 'B2B_QUOTE_SENT', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your quotation {{quoteNo}} is ready',
   'Hello,\n\nQuotation {{quoteNo}} is available in your VoyageSeek account. Sign in to view the terms and download the PDF:\n{{accountUrl}}\n\nReply to this email if you have questions or would like changes.\n\nVoyageSeek',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (8935, 'B2B_QUOTE_SENT', 'EMAIL', 'zh-CN', 'TRANSACTIONAL', '报价单 {{quoteNo}} 已发送给您',
   '您好：\n\n报价单 {{quoteNo}} 已放入您的 VoyageSeek 账户，登录后可查看条款并下载 PDF：\n{{accountUrl}}\n\n如有疑问或需要调整，直接回复本邮件即可。\n\nVoyageSeek',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (8936, 'B2B_CHAT_REPLY_OFFLINE', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'You have a new reply from VoyageSeek',
   'Hello,\n\nOur team replied to your conversation after you left. Open your account to read the reply and continue:\n{{accountUrl}}\n\nVoyageSeek',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (8937, 'B2B_CHAT_REPLY_OFFLINE', 'EMAIL', 'zh-CN', 'TRANSACTIONAL', 'VoyageSeek 回复了您的咨询',
   '您好：\n\n您离开后，我们的同事回复了您的咨询。打开账户查看回复并继续沟通：\n{{accountUrl}}\n\nVoyageSeek',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (8938, 'B2B_STAFF_NEW_OPPORTUNITY', 'EMAIL', 'en-US', 'OPS', '[B2B] 新商机 {{opportunityNo}}',
   '有一条新商机 {{opportunityNo}}。\n\n类型：{{inquiryType}}\n来源：{{source}}\n市场：{{market}}\n商品：\n{{items}}\n\n打开后台查看并跟进：\n{{opportunityUrl}}\n\n联系方式与留言请在后台查看。',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (8939, 'B2B_STAFF_FOLLOW_DUE', 'EMAIL', 'en-US', 'OPS', '[B2B] 商机 {{opportunityNo}} 待跟进',
   '商机 {{opportunityNo}} 需要跟进：{{reason}}。\n\n时间：{{dueAt}}\n\n打开后台处理：\n{{opportunityUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (8940, 'B2B_STAFF_MESSAGE_PENDING', 'EMAIL', 'en-US', 'OPS', '[B2B] 有留言待处理 {{sessionNo}}',
   '会话 {{sessionNo}} 有买家留言等待处理。\n\n留言时间：{{waitingSince}}\n\n打开后台处理：\n{{chatUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
