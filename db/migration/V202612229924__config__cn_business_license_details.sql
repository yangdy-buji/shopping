-- 归属：config。营业执照主体信息页（《网络交易监督管理办法》第十二条第一项，中国站变更 cn-#114）：企业类型、法定代表人、注册资本，
-- 经买家站点设置接口给前端；缺省为空（美国站与未配置时不显示），中国站由 site-init 从部署环境写入。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('site.business-license.company-type', '', 'STRING', '营业执照登载的企业类型（中国站营业执照页显示；空 = 不显示）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('site.business-license.legal-representative', '', 'STRING', '营业执照登载的法定代表人姓名（中国站营业执照页公开显示；空 = 不显示）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('site.business-license.registered-capital', '', 'STRING', '营业执照登载的注册资本，照原文填（中国站营业执照页显示；空 = 不显示）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
