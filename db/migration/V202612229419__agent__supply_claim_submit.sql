-- 归属：agent（agt_prompt、agt_action_policy）。平台 SPI 计划 AI1 动作 21 supply.claim.submit（S9 之后接入，设计变更 platform-spi #914 起）。
-- ① 提示词版本登记（正文在 modules/agent/src/main/resources/prompts/supply-claim/v1.md；改正文必须升版本并新增迁移登记）。
INSERT INTO agt_prompt (id, prompt_code, prompt_version, content_sha256, description, status, created_at, updated_at) VALUES
  (5600011, 'supply-claim', 1, 'e004a52759f83cf054a655a8d5d643af1d71f3340af1af484adb8b41e6a14bd8', '订单管家：向供应商提交索赔（确认类型、写给供应商的说明；金额由代码取可赔上限；supply.claim.submit，L1）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

-- ② 动作起始级别与限额（self.vsmall.2c；id 21 按 modules/agent/CLAUDE.md 预留）。动钱（供应商退款入账），L1 起步；每日 50 条。
--   INSERT IGNORE：后台配过的策略不覆盖。
INSERT IGNORE INTO agt_action_policy (id, action_code, biz_code, level, limits, shadow, changed_by, changed_at, version, created_at) VALUES
(21, 'supply.claim.submit', 'self.vsmall.2c', 'L1', JSON_OBJECT('perDay', 50), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3));
