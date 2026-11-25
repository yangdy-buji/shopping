-- 归属：notification。模板 id 8941。B2B 贸易站步 2 T7（设计 22-B2B 贸易站 §5.3）：商机转交给新负责人的内部邮件，由代码直接发（不走事件映射），业务身份 self.voyageseek.2b。
--   B2B_STAFF_ASSIGNED opportunityNo、status（中文状态）、opportunityUrl；收件人类型 ADMIN，中文内容放 en-US 行；不含联系人与转交说明，到后台看。
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (8941, 'B2B_STAFF_ASSIGNED', 'EMAIL', 'en-US', 'OPS', '[B2B] 商机 {{opportunityNo}} 已转交给你',
   '商机 {{opportunityNo}} 已转交给你跟进。\n\n当前状态：{{status}}\n\n打开后台查看并跟进：\n{{opportunityUrl}}\n\n联系方式与往来记录请在后台查看。',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
