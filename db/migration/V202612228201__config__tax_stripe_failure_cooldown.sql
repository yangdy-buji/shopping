-- 归属：config。UAT E32（变更 iteration-5 #751）：Stripe Tax 计价不可用后的冷却时长，冷却期内结算直接按备用税率估算，不再每次等超时。0 = 不冷却。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('tax.stripe.failure-cooldown', 'PT60S', 'DURATION', 'Stripe Tax 计价不可用（超时 / 5xx / 熔断）后多久内不再调用、直接按备用税率估算（0 = 不冷却）；只影响结算出价，不影响提交与冲回', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
