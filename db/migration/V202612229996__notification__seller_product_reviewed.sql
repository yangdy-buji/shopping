-- 归属：notification。商品审核结果通知商家（变更 iteration-5 #1074），模板 id 9680–9681。收件人类型 SELLER_STAFF（只用 address）。
--   SELLER_PRODUCT_REVIEWED  resultText、nextStep、loginUrl
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (9680, 'SELLER_PRODUCT_REVIEWED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'Your product submission was {{resultText}}',
   'Hello,\n\nWe have reviewed a product you submitted. Result: {{resultText}}.\n{{nextStep}}\n\nOpen the seller portal:\n{{loginUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (9681, 'SELLER_PRODUCT_REVIEWED', 'EMAIL', 'zh-CN', 'TRANSACTIONAL', '您提交的商品{{resultText}}',
   '您好：\n\n您提交的商品{{resultText}}。\n{{nextStep}}\n\n打开商家后台查看：\n{{loginUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
