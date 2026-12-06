-- 归属：config。中国站 C5-2b（变更 cn-#51）：买家站页头与页脚的站点字标，经买家站点设置接口给前端；缺省为空（buyer-web 用内置 vsmall.cc，
-- 美国站不变），中国站由 site-init 按 shop.site-init.sys-config 写入（品牌名待用户定，先写站点域名）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('site.brand.wordmark', '', 'STRING', '买家站页头与页脚字标（空 = 用内置 vsmall.cc）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
