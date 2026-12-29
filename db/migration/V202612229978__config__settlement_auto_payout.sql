-- 归属：config。经渠道给商家转账（iteration-5 #1068）：缺省由运营逐张确认，跑顺后再打开自动。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
('settlement.auto-payout', 'false', 'BOOL', '商家结算单出账后自动转账到商家的 Stripe 账户（关闭时由运营逐张点“转账”）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
