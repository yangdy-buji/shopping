-- 归属：config（sys_config）。当前物流提供方（变更 cn-#126）：空为部署缺省（shop.channel.logistics.providers 的第一个）。
-- 只经后台“物流与发货设置”切换，参数页不列出。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('logistics.current-provider', '', 'STRING', '当前物流提供方，空为部署缺省；只影响之后新打的单，只经后台「物流与发货设置」切换', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
