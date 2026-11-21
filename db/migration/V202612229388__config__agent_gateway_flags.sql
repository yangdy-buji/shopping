-- 归属：config（feature_flag）。平台 SPI 计划 N2（设计变更 platform-spi #520–#539）：AI 动作网关的开关，均默认关闭。
--   agent.gateway：关闭时 ActionGatewayApi.submit 一律返回 AGT_GATEWAY_DISABLED（不记录、不进收件箱）；收件箱里已有的条目仍可处理与回滚。
--   agent.suggest-only：总开关（AI 自动化页「升级与降级 → 总开关」），打开后所有动作按 L0 只建议、不执行；后台「自动化级别」页的按钮改它。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('agent.gateway', 0, NULL, 'AI 动作网关：关闭时 AI 写操作一律拒绝（AGT_GATEWAY_DISABLED）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
('agent.suggest-only', 0, NULL, 'AI 动作总开关：打开后所有动作只建议（L0），不准备、不执行', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
