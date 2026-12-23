-- 归属：config。买家接口 Host 校验的额外主机名（中国站变更 cn-#83）：在环境设置 shop.site.hosts 之外再放行的主机名，逗号分隔，
-- 格式同 shop.site.hosts（不带端口 = 任意端口，带端口 = 主机与端口都要相同）。后台改了即时生效，新增对外域名不用重新部署。
-- 缺省为空 = 只按 shop.site.hosts；shop.site.hosts 为空（美国站）时不校验，本参数不起作用。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('site.extra-hosts', '', 'STRING', '买家接口额外接受的主机名（逗号分隔；在环境设置的站点主机名之外再放行，改了即时生效）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
