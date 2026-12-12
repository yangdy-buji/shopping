-- 归属：config。营业执照公示（《电子商务法》第 15 条，中国站变更 cn-#62）：统一社会信用代码与执照照面信息的公示链接，经买家站点设置接口给前端；
-- 缺省为空（美国站与未配置时不显示），中国站由 site-init 按 shop.site-init.sys-config 从部署环境 SITE_BUSINESS_LICENSE_* 写入。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('site.business-license.credit-code', '', 'STRING', '营业执照统一社会信用代码（18 位；中国站页脚显示；空 = 不显示）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('site.business-license.url', '', 'STRING', '营业执照照面信息公示链接（https，执照图片或电子营业执照页面；空 = 不显示链接）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
