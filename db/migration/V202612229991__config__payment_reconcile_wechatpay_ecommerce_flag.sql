-- 归属：config（ops_admin 种子）。微信支付平台收付通日对账开关，缺省关闭（iteration-5 #1071）。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('payment.reconcile.wechatpay-ecommerce', 0, NULL, '微信支付平台收付通日对账（交易账单，每天 UTC 03:00 对前两 UTC 日）；关闭时任务跳过，后台手动对账不受影响', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
