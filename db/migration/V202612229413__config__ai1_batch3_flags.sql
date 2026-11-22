-- 归属：config（feature_flag）。平台 SPI 计划 AI1 第三批（设计变更 platform-spi #590 起）：开关均默认关闭（另需 agent.triggers、agent.gateway；调 AI 的另需 agent.ai）。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('agent.trigger.logistics-remedy', 0, NULL, '丢件后提交补救（aftersale.logistics-remedy，仅退款，规则算金额不调 AI，进待我处理）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.trigger.dispute-evidence', 0, NULL, 'AI 起草拒付证据（dispute.evidence.prepare，只存草稿，提交永远人工）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.trigger.promotion-plan', 0, NULL, 'AI 每周促销方案（promotion.plan，只建议，预算由人定）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
