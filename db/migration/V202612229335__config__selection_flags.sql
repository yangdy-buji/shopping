-- 归属：config（feature_flag、sys_config）。平台 SPI 计划 X1（设计变更 platform-spi #609、#603）：智能选品开关与参数，开关默认全部关闭。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('selection.enabled', 0, NULL, '智能选品总开关：关闭时采集任务跳过、后台只读（不能改来源配置与导入）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('selection.source.websearch', 0, NULL, '网页搜索热度来源（经 AI 网关调 Claude 服务端网页搜索，按次计费）：关闭时该来源当天跳过', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('selection.websearch.queries', 'best gifts 2026 gift guide\ntrending products this month US\nviral TikTok products to buy\nbest selling home gadgets 2026', 'STRING', '网页搜索来源每天跑的检索式（每行一条，最多 10 条；礼品指南、榜单类，不得含个人信息）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.websearch.max-searches', '3', 'INT', '网页搜索来源每个检索式最多调用几次服务端网页搜索（1–20；每千次 10 美元）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.websearch.model-tier', 'LIGHT', 'STRING', '网页搜索来源用的模型档位 LIGHT / STANDARD（模型名在 agent.ai.model.*）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.signal.retention-days', '90', 'INT', '热度原始信号保留天数（来源条款更短的按来源期限）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('selection.verify.max-keywords', '10', 'INT', '采集任务对只能验证的来源（如 YouTube）每天验证的关键词数（当天各来源信号里出现最多的词；YouTube 每词约 101 单位）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('agent.ai.price.web-search', '10', 'DECIMAL', 'Claude 服务端网页搜索单价（美元 / 千次；X1-1）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('agent.ai.role-budget.selector', '120', 'DECIMAL', 'AI 角色子预算：选品员 selector（美元 / 月；用户 2026-11-19 决定起步 120）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
