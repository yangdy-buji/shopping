-- 归属：notification。邀评邮件（通知与统计 §2：ReviewInvitationDue → REVIEW_INVITATION，TRANSACTIONAL，可单独关闭；迭代 5 切片 5B，变更 iteration-5 #44）。
-- 每单最多 1 封；同款已评价时用“更新评价”文案（REVIEW_INVITATION_UPDATE）；正文无促销内容，带单独的“不再邀请评价”链接与公司地址。
-- id 段 2700–2709 归切片 5B（与并行切片错开）。
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (2700, 'REVIEW_INVITATION', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'How was your order {{orderNo}}?',
   'Your order {{orderNo}} is complete. If you have a moment, tell other shoppers what you think of:\n\n{{items}}\n\nWrite a review: {{reviewUrl}}\n\nAll honest reviews are welcome, positive or negative. We never offer anything in exchange for a review.\n\nDon''t want review requests? Stop review emails: {{optOutUrl}}\n\n{{companyAddress}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (2701, 'REVIEW_INVITATION_UPDATE', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Update your review? (order {{orderNo}})',
   'Your order {{orderNo}} is complete. You have reviewed this product before. If your opinion has changed, you can update your review:\n\n{{items}}\n\nUpdate your review: {{reviewUrl}}\n\nAll honest reviews are welcome, positive or negative. We never offer anything in exchange for a review.\n\nDon''t want review requests? Stop review emails: {{optOutUrl}}\n\n{{companyAddress}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO event_template_mapping (id, event_type, recipient_role, template_code, channels, condition_expr, enabled, updated_at) VALUES
  (2700, 'ReviewInvitationDue', 'BUYER', 'REVIEW_INVITATION', JSON_ARRAY('EMAIL'), 'alreadyReviewed == false', 1, UTC_TIMESTAMP(3)),
  (2701, 'ReviewInvitationDue', 'BUYER', 'REVIEW_INVITATION_UPDATE', JSON_ARRAY('EMAIL'), 'alreadyReviewed == true', 1, UTC_TIMESTAMP(3));
