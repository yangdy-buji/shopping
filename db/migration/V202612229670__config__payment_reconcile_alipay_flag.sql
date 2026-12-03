-- 中国站 C3-2（变更 cn-#32）：支付宝渠道日对账开关，默认关闭（与 payment.reconcile.wechatpay 同口径，按渠道分开）。
-- 对一个 UTC 日要取北京日当天与次日两份交易账单（zip，GBK 的业务明细；次日账单北京时间 10 点后才可下载，未生成时本次对账失败、次日重跑）；
-- 中国站拿到支付宝应用与密钥、在沙箱 / staging 验证过账单下载后在后台打开。美国站没有支付宝连接，保持关闭。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('payment.reconcile.alipay', 0, NULL, '支付宝渠道日对账（交易账单，每天 UTC 03:00 对前两 UTC 日，跨北京日两份账单）；关闭时任务跳过支付宝，后台手动对账不受影响', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
