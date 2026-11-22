-- 归属：config（feature_flag）。平台 SPI 计划 AI1 动作 21 supply.claim.submit（设计变更 platform-spi #914 起）：默认关闭（另需 agent.triggers、agent.gateway、agent.ai；
-- 提交本身另受 supply.claims 控制）。
INSERT INTO feature_flag (flag_key, enabled, rules, description, version, updated_by, created_at, updated_at) VALUES
('agent.trigger.supply-claim', 0, NULL, 'AI 起草向供应商提交索赔（supply.claim.submit，金额取可赔上限，进待我处理，批准后提交）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
