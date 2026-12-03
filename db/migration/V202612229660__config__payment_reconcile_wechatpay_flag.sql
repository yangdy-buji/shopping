-- 中国站 C3-1b（变更 cn-#30）：微信支付渠道日对账开关，默认关闭（与 payment.reconcile.paypal 同口径，按渠道分开）。
-- 对一个 UTC 日要取北京日当天与次日两份交易账单（次日账单北京时间 10 点后才生成，未生成时本次对账失败、次日重跑）；
-- 中国站拿到微信支付商户号与密钥、在 staging 验证过账单下载后在后台打开。美国站没有微信支付连接，保持关闭。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('payment.reconcile.wechatpay', 0, NULL, '微信支付渠道日对账（交易账单，每天 UTC 03:00 对前一 UTC 日，跨北京日两份账单）；关闭时任务跳过微信支付，后台手动对账不受影响', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
