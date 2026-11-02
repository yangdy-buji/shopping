-- 归属：notification（隐私与合规（美国）“权利请求编排”：受理回执）。迭代 4 切片 4，设计变更 iteration-4 #84。
-- 用户模块 PrivacyRequestApi.submit 经 sendNow 同步发送（登录买家的账号邮箱）；游客退出请求不发邮件（不按未验证的输入地址发信）。
-- 模板 id 段 240–249（与既有段错开：认证 1–9、交易 100–109、履约 140–149、客服 220–229）。
INSERT INTO notification_template (id, template_code, channel, locale, category, subject, body, status, created_at, updated_at) VALUES
  (240, 'PRIVACY_REQUEST_RECEIVED', 'EMAIL', 'en-US', 'TRANSACTIONAL', 'We received your privacy request ({{requestNo}})',
   'We received your request to {{requestType}} your personal information.\n\nRequest number: {{requestNo}}\nWe will respond by {{dueDate}}. If we need more information to verify your identity, we will contact you at this email address.\n\nYou can review your privacy requests at any time: {{requestsUrl}}',
   'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
