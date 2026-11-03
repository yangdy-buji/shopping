-- 归属：notification（客服 §3.1 联系表单；隐私与合规“联系我们”“无障碍声明”）。一期收尾 A5，设计变更 iteration-4 #304。
-- 游客联系表单建 GUEST 工单后，客服模块经 sendNow 给填写的邮箱发受理回执：只有工单号与回复时效，不含正文、不含账号链接。
-- 模板 id 段 3000–3099 归切片 U（与既有段错开）。
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (3000, 'CS_GUEST_CASE_RECEIVED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'We received your message ({{caseNo}})',
   'Thanks for contacting us. Your reference number is {{caseNo}}.\n\nOur support team usually replies within {{replyWithin}} (Monday to Friday, 9 a.m. – 6 p.m. Pacific Time). We will reply to this email address. Please do not reply with full card numbers or passwords.\n\nIf you did not send this message, you can ignore this email.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
