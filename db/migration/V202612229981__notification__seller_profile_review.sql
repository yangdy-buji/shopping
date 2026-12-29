-- 归属：notification。商家资料定期复核的邮件（iteration-5 #1069），模板 id 9676–9679。
--   SELLER_PROFILE_REVIEW  sellerName、dueOn、suspendOn、loginUrl
--   SELLER_SUSPENDED       sellerName、loginUrl
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (9676, 'SELLER_PROFILE_REVIEW', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Please confirm the business information of {{sellerName}}',
   'Hello,\n\nWe have to check seller information regularly. Please confirm by {{dueOn}} that the information of {{sellerName}} is still correct, or submit the changes.\n\nIf we do not hear from you by {{suspendOn}}, your listings will be taken down until you confirm.\n\nOpen the seller portal, go to Store profile, and confirm:\n{{loginUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (9677, 'SELLER_PROFILE_REVIEW', 'EMAIL', 'zh-CN', 'TRANSACTIONAL', '请确认商家“{{sellerName}}”的资料',
   '您好：\n\n平台需要定期核对商家资料。请在 {{dueOn}} 前确认“{{sellerName}}”的资料没有变化，有变化请提交新资料。\n\n到 {{suspendOn}} 仍没有确认的，商品会先下架，确认后可以重新上架。\n\n打开商家后台的“店铺资料”确认：\n{{loginUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (9678, 'SELLER_SUSPENDED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'The listings of {{sellerName}} have been taken down',
   'Hello,\n\nThe business information of {{sellerName}} was not confirmed in time, so its listings have been taken down. Existing orders still have to be shipped.\n\nConfirm the information in the seller portal, then put your listings back on sale:\n{{loginUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (9679, 'SELLER_SUSPENDED', 'EMAIL', 'zh-CN', 'TRANSACTIONAL', '商家“{{sellerName}}”的商品已下架',
   '您好：\n\n“{{sellerName}}”的资料没有按时确认，商品已下架。已有订单仍需照常发货。\n\n在商家后台确认资料后，可以重新上架商品：\n{{loginUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
