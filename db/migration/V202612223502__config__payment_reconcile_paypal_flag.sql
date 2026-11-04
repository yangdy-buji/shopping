-- 迭代 5 切片 5E（变更 iteration-5 #108）：PayPal 渠道日对账开关，默认关闭（与 payment.reconcile 同口径，按渠道分开）。
-- paypal-mock 的交易明细只覆盖模拟服务里发生的交易，dev / staging 打开意义不大；拿到 PayPal 沙箱 / 生产凭证后在后台打开。
-- 定时任务 payment.reconcile 对每个渠道分别看开关：stripe 看 payment.reconcile，paypal 看 payment.reconcile.paypal；后台手动对账不受限。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('payment.reconcile.paypal', 0, NULL, 'PayPal 渠道日对账（Transaction Search，每天 UTC 03:00 对前一 UTC 日）；关闭时任务跳过 PayPal，后台手动对账不受影响', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
