-- 归属：config（feature_flag、sys_config）。平台 SPI 计划 AI1 第二批（设计变更 platform-spi #580 起）：开关均默认关闭，阈值为起步值。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('agent.trigger.pricing-follow', 0, NULL, '成本变动后跟价（pricing.follow-cost，规则算价不调 AI，进待我处理；另需 agent.triggers）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.trigger.supply-triage', 0, NULL, 'AI 供应链异常工单分诊（重试 / 换源，进待我处理；另需 agent.triggers）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.trigger.recon-explain', 0, NULL, 'AI 对账差异原因说明（recon.explain，只出说明不调账；另需 agent.triggers）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.trigger.patrol-summarize', 0, NULL, 'AI 给巡检发现写一句话摘要（另需 agent.triggers；关闭时只有规则结果）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.patrol', 0, NULL, '每日主动巡检（洛杉矶 06:40，发现进待我处理）：关闭时不跑', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
('agent.patrol.ship-overdue-hours', '48', 'INT', '巡检：没有承诺发货时间的订单，付款后超过多少小时未发货算超时', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.patrol.cost-rise-ratio', '0.10', 'DECIMAL', '巡检：首选货源近 30 天成本涨幅达到多少算持续上涨', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.patrol.bestseller-orders', '3', 'INT', '巡检：近 7 天订单数达到多少算畅销（配合低库存预警）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.patrol.out-of-stock-days', '14', 'INT', '巡检：无货超过多少天算长期缺货', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.patrol.return-rate', '0.15', 'DECIMAL', '巡检：近 30 天退货退款率达到多少算异常', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.patrol.return-min-orders', '10', 'INT', '巡检：近 30 天订单数不少于多少才判退货率', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.patrol.ai-spend-ratio', '2', 'DECIMAL', '巡检：昨天的 AI 花费是前 7 天日均的多少倍算异常', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.patrol.ai-spend-min-usd', '5', 'DECIMAL', '巡检：昨天的 AI 花费至少多少美元才判异常', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
