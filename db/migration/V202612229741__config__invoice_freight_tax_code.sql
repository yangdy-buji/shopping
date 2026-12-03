-- 归属：config。中国站 C3-4c（变更 cn-#39）：电子发票运费行的税收分类编码（19 位数字）。不设缺省值，由会计确认（设计 §7 第 9 项）；
-- 空时含运费的子单开票记 FAILED（FREIGHT_TAX_CODE_MISSING）待配置后重试。美国站不读。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('invoice.freight-tax-code', '', 'STRING', '电子发票运费行税收分类编码（中国站，19 位数字）；空 = 未配置，含运费的子单开票待配置后重试', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
