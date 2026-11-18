-- 归属：config（feature_flag、sys_config）。平台 SPI 计划 N1（设计变更 platform-spi #504–#509）：AI 模型接入的开关、模型名、月预算与单价。
-- 开关 agent.ai 默认关闭：关闭时 AiCompletionApi 一律返回 AGT_AI_DISABLED、不发请求。Claude API 的月预算上限与生产 key 由用户确认后再打开
-- （docs/handoff.md「上线前配置」，主计划「需要你处理的事项」）。
-- 单价为每百万 token 美元（Claude API 官方价，2026-11 核对；缓存写入按 5 分钟缓存 = 输入价 × 1.25），用户确认 AI 预算时一并确认（请用户确认）。
-- 实际作答的模型不在单价表里时（如服务端拒答回落到的模型）按表内最高价计并打 WARN，不按 0 计。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('agent.ai', 0, NULL, 'AI 模型调用总开关（AiModelGateway）：关闭时所有 AI 调用返回 AGT_AI_DISABLED、不发请求；打开前须确认月预算与 key', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
('agent.ai.monthly-budget-usd', '200', 'DECIMAL', 'AI 月度总预算（美元，业务月按洛杉矶时区）；累计花费 + 本次预估超过即拒绝（AGT_AI_BUDGET_EXHAUSTED）。角色子预算另设 agent.ai.role-budget.<角色>', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.ai.model.standard', 'claude-opus-5-5', 'STRING', 'AI 重任务档（STANDARD）的模型名', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.ai.model.light', 'claude-haiku-5-5', 'STRING', 'AI 轻任务档（LIGHT）的模型名', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.ai.batch-discount', '0.5', 'DECIMAL', 'AI 批量接口的计价系数（Claude Message Batches 为同步价的一半）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.ai.price.claude-opus-5-5.input', '4.00', 'DECIMAL', 'claude-opus-5-5 输入单价（美元 / 百万 token）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.ai.price.claude-opus-5-5.output', '20.00', 'DECIMAL', 'claude-opus-5-5 输出单价（美元 / 百万 token）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.ai.price.claude-opus-5-5.cache_read', '0.20', 'DECIMAL', 'claude-opus-5-5 缓存读取单价（美元 / 百万 token）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.ai.price.claude-opus-5-5.cache_write', '5.00', 'DECIMAL', 'claude-opus-5-5 缓存写入单价（5 分钟缓存，美元 / 百万 token）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.ai.price.claude-haiku-5-5.input', '0.10', 'DECIMAL', 'claude-haiku-5-5 输入单价（美元 / 百万 token，提示 ≤ 10 万 token）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.ai.price.claude-haiku-5-5.output', '0.50', 'DECIMAL', 'claude-haiku-5-5 输出单价（美元 / 百万 token）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.ai.price.claude-haiku-5-5.cache_read', '0.01', 'DECIMAL', 'claude-haiku-5-5 缓存读取单价（美元 / 百万 token）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.ai.price.claude-haiku-5-5.cache_write', '0.125', 'DECIMAL', 'claude-haiku-5-5 缓存写入单价（5 分钟缓存，美元 / 百万 token）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.ai.price.claude-opus-4-8.input', '5.00', 'DECIMAL', 'claude-opus-4-8 输入单价（服务端拒答回落可能用到，美元 / 百万 token）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.ai.price.claude-opus-4-8.output', '25.00', 'DECIMAL', 'claude-opus-4-8 输出单价（美元 / 百万 token）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.ai.price.claude-opus-4-8.cache_read', '0.50', 'DECIMAL', 'claude-opus-4-8 缓存读取单价（美元 / 百万 token）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.ai.price.claude-opus-4-8.cache_write', '6.25', 'DECIMAL', 'claude-opus-4-8 缓存写入单价（美元 / 百万 token）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
