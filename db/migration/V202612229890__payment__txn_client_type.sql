-- 归属：payment。中国站手机微信内置浏览器的公众号 JSAPI 支付（变更 cn-#68）：支付尝试记下发起端 client_type
-- （web / h5 / miniprogram / app / wechat-h5 / wechat-web，web-buyer PaymentClient）。小程序内付款与公众号内付款的前端动作同为
-- WECHAT_JSAPI，但 AppID 不同：复用尝试只在同一发起端之间复用，小程序发货信息上传只登记小程序内付款。旧行为空，按之前的规则处理。
-- 加可空列（前向兼容）。

ALTER TABLE pay_transaction
  ADD COLUMN client_type VARCHAR(16) NULL COMMENT '发起端 web / h5 / miniprogram / app / wechat-h5 / wechat-web；为空为旧数据' AFTER front_action_type;
