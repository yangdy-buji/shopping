-- 中国站 C3-1a（设计 23 页 §5.4 第 3 条、§5.6，变更 cn-#7、cn-#29）：
-- 1. CNY 支付路由：微信支付、支付宝各一条，缺省停用（美国站库里也有这两行，停用、不生效）；中国站由 site-init 启用本站币种的行、停用其他币种的行。
--    最低额 0.01 元（两家的单笔下限），按币种与方式写在规则里；上限先不设。
-- 2. pay_transaction：复用尝试时要返回原前端动作，记下动作类型 front_action_type（为空即 CLIENT_SECRET，与之前一致）；
--    client_secret_enc 加宽到 2048（微信 JSAPI 参数包含 RSA 签名，加密后超过 512）。只加宽、加可空列，前向兼容。
INSERT INTO provider_route (id, provider, conditions, priority, enabled, updated_by, created_at, updated_at) VALUES
(101, 'wechatpay', JSON_OBJECT('methods', JSON_ARRAY('WECHAT_PAY'), 'currencies', JSON_ARRAY('CNY'), 'minAmount', '0.01'), 10, 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
(102, 'alipay', JSON_OBJECT('methods', JSON_ARRAY('ALIPAY'), 'currencies', JSON_ARRAY('CNY'), 'minAmount', '0.01'), 10, 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

-- migration-compat: allow 只加宽 VARCHAR(512) → VARCHAR(2048)、可空不变，旧版本照常读写
ALTER TABLE pay_transaction
  MODIFY client_secret_enc VARCHAR(2048) NULL COMMENT '前端动作的值（AES-GCM 密文）：Stripe client_secret、微信 JSAPI 参数包等，复用尝试时返回原前端动作',
  ADD COLUMN front_action_type VARCHAR(16) NULL COMMENT '前端动作类型 CLIENT_SECRET / REDIRECT_URL / WECHAT_JSAPI / QR_CODE / APP_PARAMS；为空即 CLIENT_SECRET' AFTER client_secret_enc;
