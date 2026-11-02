-- 归属：notification（通知与统计 §2 客服行；迭代 3 切片 5，变更 iteration-3 #125）。
-- CaseCreated → CS_CASE_RECEIVED（在线对话渠道与非买家请求方不发）；CaseReplied → CS_CASE_REPLIED（客服对买家可见的回复；只说明有新回复并附链接，
-- 不带回复正文：正文可能含个人信息，事件与邮件都不放）；CaseResolved → CS_CASE_RESOLVED（附满意度评价入口）。
-- id 段：映射 120–129、模板 220–229（与并行切片错开：履约 40–49 / 140–149）。
INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (120, 'CaseCreated', 'BUYER', 'CS_CASE_RECEIVED', JSON_ARRAY('EMAIL'), 'channel != CHAT && requesterType == BUYER', 1, UTC_TIMESTAMP(3)),
  (121, 'CaseReplied', 'BUYER', 'CS_CASE_REPLIED', JSON_ARRAY('EMAIL'), 'requesterType == BUYER', 1, UTC_TIMESTAMP(3)),
  (122, 'CaseResolved', 'BUYER', 'CS_CASE_RESOLVED', JSON_ARRAY('EMAIL'), 'requesterType == BUYER', 1, UTC_TIMESTAMP(3));

INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (220, 'CS_CASE_RECEIVED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'We received your request ({{caseNo}})',
   'Thanks for contacting us. Your request has been received and our support team will get back to you soon.\n\nCase number: {{caseNo}}\n\nYou can follow the progress and add details here: {{caseUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (221, 'CS_CASE_REPLIED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'New reply on your request ({{caseNo}})',
   'Our support team has replied to your request {{caseNo}}.\n\nFor your privacy, the reply is only shown after you sign in. Read it and respond here: {{caseUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (222, 'CS_CASE_RESOLVED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your request {{caseNo}} has been resolved',
   'Your request {{caseNo}} has been marked as resolved.\n\nIf something is still not right, you can reopen it within 7 days. We would also appreciate it if you rated our support: {{caseUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
