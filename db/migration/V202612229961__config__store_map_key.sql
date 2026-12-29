-- 归属：config。自提门店小地图（变更 cn-#151）：腾讯位置服务的 key，会出现在买家浏览器的图片地址里，须在腾讯控制台限制域名；空 = 不显示小地图，只有导航按钮。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('site.map.tencent-key', '', 'STRING', '自提门店小地图的腾讯位置服务 key（须限制域名；空 = 不显示小地图）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
