-- 归属：notification。模板 id 8941–8942。B2B 询盘确认信（B2B_INQUIRY_CONFIRM）第 2 版：信里有一次性登录链接，不再引导“直接回复本邮件”（回信会把链接引用出去），
-- 改为写信到 partners@ 并提醒不要转发链接。变量不变。版本号按现有最大版本 + 1（后台可能已改过）；其余 ACTIVE 置 RETIRED（在途重投按原版本号仍能取到）。
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, version, status, created_at, updated_at)
SELECT 8941, 'B2B_INQUIRY_CONFIRM', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'We received your inquiry {{inquiryNo}}',
       'Hello,\n\nThank you for contacting VoyageSeek. We have received your inquiry {{inquiryNo}}.\n\nProducts in this inquiry:\n{{items}}\n\nOpen this link to confirm your email address and follow the inquiry in your account:\n{{verifyUrl}}\n\nThe link signs you in, works once and only for a limited time. Please do not forward it or include it in a reply. You can request a new sign-in link on our website at any time.\n\nTo add details or files, write a new email to partners@voyageseekllc.com with the inquiry number in the subject.\n\nIf you did not send this inquiry, you can ignore this email.\n\nVoyageSeek',
       COALESCE(MAX(version), 0) + 1, 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
  FROM notification_template WHERE template_code = 'B2B_INQUIRY_CONFIRM' AND channel = 'EMAIL' AND locale = 'en-US';

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, version, status, created_at, updated_at)
SELECT 8942, 'B2B_INQUIRY_CONFIRM', 'EMAIL', 'zh-CN', 'TRANSACTIONAL', '已收到您的询盘 {{inquiryNo}}',
       '您好：\n\n感谢联系 VoyageSeek，我们已收到您的询盘 {{inquiryNo}}。\n\n询盘商品：\n{{items}}\n\n打开下面的链接确认邮箱，即可在账户里查看询盘：\n{{verifyUrl}}\n\n该链接用于登录您的账户，只能使用一次且有时间限制，请勿转发或在回信中引用；失效后可在网站上重新获取登录链接。\n\n需要补充说明或文件时，请另写邮件到 partners@voyageseekllc.com，并在主题里注明询盘号。\n\n如果这不是您提交的询盘，请忽略本邮件。\n\nVoyageSeek',
       COALESCE(MAX(version), 0) + 1, 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
  FROM notification_template WHERE template_code = 'B2B_INQUIRY_CONFIRM' AND channel = 'EMAIL' AND locale = 'zh-CN';

UPDATE notification_template SET status = 'RETIRED', updated_at = UTC_TIMESTAMP(3)
 WHERE template_code = 'B2B_INQUIRY_CONFIRM' AND channel = 'EMAIL' AND locale IN ('en-US', 'zh-CN') AND status = 'ACTIVE' AND id NOT IN (8941, 8942);
