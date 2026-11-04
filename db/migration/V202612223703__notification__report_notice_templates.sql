-- 归属：notification（客服 §3.3 举报与侵权通知；迭代 5 切片 5D）。给站外请求方（权利人、访客举报人）的邮件由客服模块经 sendNow 直接发送
-- （收件地址来自 cs_contact 密文，事件里不带邮箱）；只含工单号、阶段与日期，不含通知正文与对方联系方式。买家请求方的投诉受理 / 结案沿用
-- CS_CASE_RECEIVED / CS_CASE_RESOLVED（CaseCreated / CaseResolved）。模板 id 段 2900–2949 归切片 5D。
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (2900, 'CS_NOTICE_RECEIVED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'We received your report ({{caseNo}})',
   'Thank you for your report. Your reference number is {{caseNo}}.\n\nOur team reviews reports within {{reviewWithin}}. We will email you at this address when we take action or if we need more information.\n\nIf you did not send this report, you can ignore this email.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (2901, 'CS_NOTICE_INCOMPLETE', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'We could not process your report ({{caseNo}})',
   'We reviewed your report {{caseNo}} but could not act on it.\n\nReason: {{reason}}\n\nIf you are submitting a copyright or trademark notice, please send a new notice that includes every required element listed in our Intellectual Property Policy: {{policyUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (2902, 'CS_NOTICE_TAKEN_DOWN', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Action taken on your report ({{caseNo}})',
   'We removed or disabled access to the listing(s) identified in your report {{caseNo}} on {{takenDownOn}}.\n\nIf the seller sends a counter-notice, we will forward it to you as the law requires.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (2903, 'CS_COUNTER_NOTICE_RECEIVED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Counter-notice received for your notice ({{caseNo}})',
   'We received a counter-notice about the material removed under your notice {{caseNo}}. Our legal team will send you a full copy of the counter-notice separately.\n\nUnless you tell us by {{restoreDueOn}} that you have filed a court action seeking to restrain the alleged infringement, we may restore the material after that date. Reply to legal notices with your reference number {{caseNo}}.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (2904, 'CS_NOTICE_CLOSED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your report has been closed ({{caseNo}})',
   'Your report {{caseNo}} has been closed.\n\nOutcome: {{outcome}}\n\nThank you for helping keep our store safe.',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
