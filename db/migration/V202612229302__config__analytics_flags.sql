-- 归属：config（feature_flag、sys_config）。平台 SPI 计划 K1（设计变更 platform-spi #400–#419）：流量分析开关与参数，开关默认全部关闭。
-- analytics.touchpoint 在律师确认「第一方触点按退出制」前不得在生产打开（用户决定 2026-11-17）；dev / staging 打开验证。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('analytics.touchpoint', 0, NULL, '第一方触点采集（落地 UTM / 来源域名，退出制：分析用途拒绝或撤回、GPC 不记）；律师确认前生产不得打开', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('analytics.attribution', 0, NULL, '订单归因（订阅 OrderPaid，按触点算最后非直接、首次、线性三种模型）；关闭时确认消费、不写表', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('analytics.shortlink', 0, NULL, '短链点击计数（按小时 × 设备大类）；关闭时跳转照常、只是不计点击', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('analytics.attribution.window', 'P30D', 'DURATION', '订单归因回看窗口：支付前多久内的触点参与归因', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('analytics.touchpoint.dedup', 'PT30M', 'DURATION', '同一访客同一来源在此时长内只记一次触点', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
