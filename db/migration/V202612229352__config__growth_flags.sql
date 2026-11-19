-- 归属：config（feature_flag、sys_config）。平台 SPI 计划 G2（设计变更 platform-spi #710–#729）：引流帖子的开关（默认关闭）与参数。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('growth.enabled', 0, NULL, '引流总开关（社媒帖子、账号、活动）：关闭时后台只读、不能生成草稿', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('growth.ai-creative', 0, NULL, '帖子 AI 生成文案（营销员 marketer，Sonnet）：关闭时生成空白变体由人写；另需 agent.ai', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('growth.stock.min-for-post', '20', 'INT', '帖子引用商品的可售库存下限（件；低于即不能提交审核，爆款超卖护栏）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('growth.schedule.min-gap', 'PT2H', 'STRING', '同一商品在不同平台的发布时间最小间隔（ISO-8601 时长）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('growth.account.warmup-days', '21', 'INT', '新社媒账号预热天数：期内只允许人工发（引流页避坑：先人工运营 2–4 周）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
