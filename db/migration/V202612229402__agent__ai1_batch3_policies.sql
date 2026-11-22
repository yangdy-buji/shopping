-- 归属：agent（agt_prompt、agt_action_policy）。平台 SPI 计划 AI1 第三批（设计变更 platform-spi #590 起）。
-- ① 提示词版本登记（正文在 modules/agent/src/main/resources/prompts/<code>/v1.md；改正文必须升版本并新增迁移登记）。
INSERT INTO agt_prompt (id, prompt_code, prompt_version, content_sha256, description, status, created_at, updated_at) VALUES
  (5600009, 'dispute-evidence', 1, 'e4d566e2f54883e3a40501dd2d20d80335cd9926434dbada01f06932be463f42', '客服：拒付证据草稿（商品描述与抗辩说明，只用订单事实；dispute.evidence.prepare，L1，提交永远人工）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5600010, 'promotion-plan', 1, '6e8f9315abca9436ddfccdb09d6d6cbb28834f0b8d80eea35ce531a5962a1c9b', '营销员：每周促销方案（只出方案，预算由人定；promotion.plan，L0）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

-- ② 动作起始级别与限额（self.vsmall.2c；id 18–20 按 modules/agent/CLAUDE.md 登记）。用户决定 AI1-1：物流异常补发或退款单笔 $30、每个买家每月 1 次、
--   每日 $300，一期动作均 L1；拒付证据只存草稿（L1，提交永远人工）；促销方案只出方案（L0）。INSERT IGNORE：后台配过的策略不覆盖。
INSERT IGNORE INTO agt_action_policy (id, action_code, biz_code, level, limits, shadow, changed_by, changed_at, version, created_at) VALUES
(18, 'aftersale.logistics-remedy', 'self.vsmall.2c', 'L1', JSON_OBJECT('maxAmount', 30.00, 'perBuyerPerMonth', 1, 'perDayAmount', 300.00), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3)),
(19, 'dispute.evidence.prepare', 'self.vsmall.2c', 'L1', JSON_OBJECT('perDay', 20), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3)),
(20, 'promotion.plan', 'self.vsmall.2c', 'L0', JSON_OBJECT(), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3));
