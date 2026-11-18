-- 归属：config（feature_flag）。平台 SPI 计划 M5（设计变更 platform-spi #840–#859）：支付新旧实现切换开关。
-- 1 = 经支付接入包（payment-stripe、payment-paypal），0 = 旧实现（channel-payment-legacy）。总控决定 W5-7：默认走新实现；
-- 切回见 docs/runbook/incidents.md「支付切回旧实现」。staging 运行一周无异常后由 MC 删除开关与旧实现（12/18 冻结前）。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('spi.cutover.payment', 1, NULL, '支付走接入包（1）还是旧实现（0）；出现支付异常先切回 0 再排查（docs/runbook/incidents.md）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
