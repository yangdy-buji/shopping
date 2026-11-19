-- 归属：config（feature_flag、sys_config）。平台 SPI 计划 K2（设计变更 platform-spi #429–#439）：PostHog 漏斗事件开关与参数，开关默认全部关闭。
-- PostHog 是第三方：事件只发给已同意分析的访客与用户（先同意制，总控决定 K1-1）；生产打开前须律师确认隐私政策披露（主计划「需要你处理的事项」）。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('analytics.posthog', 0, NULL, '服务端漏斗事件写发件箱并由 worker 转发 PostHog（只发已同意分析的访客与用户）；后台漏斗经 PostHog 查询。关闭时不记录、不转发', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('analytics.posthog.browser', 0, NULL, '买家站在已同意分析时向 PostHog 直接发送浏览事件（session_started、product_viewed、out_of_stock_viewed）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('analytics.posthog.replay', 0, NULL, 'PostHog 会话回放（预留，一期不实现；买家站不加载录制）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('analytics.posthog.batch-size', '500', 'INT', '漏斗事件每批转发条数（不超过契约上限 500）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('analytics.posthog.sent-retention', 'P7D', 'DURATION', '发件箱已发送与已放弃的行保留多久后清理', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('analytics.posthog.give-up-after', 'PT24H', 'DURATION', '连续失败多久后放弃（置 DROPPED 并告警）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('analytics.posthog.funnel-cache', 'PT1H', 'DURATION', '后台漏斗查询结果的缓存时长（Redis）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
