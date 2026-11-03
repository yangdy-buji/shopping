-- 切片 P A18（变更 iteration-4 #368）：渠道日对账定时任务开关，默认关闭。
-- stripe-mock 返回固定样例，dev / staging 打开会每天产生无意义的差异；拿到 Stripe 测试 / 生产 key 后在后台打开。
-- 关闭时 payment.reconcile 只写心跳不对账；后台手动对账不受开关限制。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('payment.reconcile', 0, NULL, '渠道日对账定时任务（每天 UTC 03:00 对前一 UTC 日）；关闭时任务跳过，后台手动对账不受影响', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
