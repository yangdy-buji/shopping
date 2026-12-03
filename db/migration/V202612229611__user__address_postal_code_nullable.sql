-- 归属：user。中国站设计 §5.5（变更 cn-#24、cn-#25）：中国地址邮编可不填（C0-5 存 NULL），原列 NOT NULL 使中国地址保存失败（C1-1 整链测试发现）。
-- 只放宽为可空（前向兼容）；美国地址仍由应用校验 5 位 ZIP，必填不变。
-- migration-compat: allow 只把 NOT NULL 放宽为可空，旧代码照常写非空值、读到的值不变
ALTER TABLE user_address MODIFY postal_code VARCHAR(10) NULL;
