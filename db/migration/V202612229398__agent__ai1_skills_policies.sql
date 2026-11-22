-- 归属：agent（agt_prompt、agt_action_policy、agt_inbox_item）。平台 SPI 计划 AI1 第一批（设计变更 platform-spi #560–#579）。
-- ① 提示词版本登记（正文在 modules/agent/src/main/resources/prompts/<code>/v1.md，网关按 classpath 读取并核对 SHA-256；改正文必须升版本并新增迁移登记）。
INSERT INTO agt_prompt (id, prompt_code, prompt_version, content_sha256, description, status, created_at, updated_at) VALUES
  (5600001, 'cs-classify', 1, 'c76a9023f5dbfb4568a5de80581f82977e2d128b5421c25ad658b28c2d1c5b3b', '客服：工单分类、摘要与关联订单（结构化输出；内部备注 cs.classify）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5600002, 'cs-reply-order-status', 1, '5771ad07ecb04f6b855a4a8582d44917f239aa4db51de0ef0e9d2bbfb22f44e6', '客服：订单状态类回复草稿（只用订单事实，不承诺补偿；cs.reply.order-status，L1）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5600003, 'cs-reply-general', 1, 'fb36c800fd34a73f298eb95d6e57cf6db8ba11daf78acca7449e4fa9b7bfa83c', '客服：其他工单回复草稿（不承诺补偿，要人工即转人；cs.reply.general，L1）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5600004, 'review-moderate', 1, '3e1c2cdebacd04e11dd4cc35d2ed73098dfaa464e876f61a27fcc153b17e3db5', '客服：评价审核（只能建议通过，其余转人；不看星级；review.moderate，L1）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5600005, 'review-reply', 1, '7d80f7e75bf9a695197cf0e9b125dcb8d00f21fa51d52c22d87b642deae38222', '客服：评价回复草稿（不给奖励、不要求改评；review.reply，L1）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

-- ② 动作起始级别与限额（self.vsmall.2c，子身份继承；id 按 modules/agent/CLAUDE.md 登记：8–12）。
--   cs.classify 内部类直接 L2（AI1-4：经网关）；对外可见的回复、评价审核与回复 L1（用户决定 AI1-1：一期动作均 L1）。
--   INSERT IGNORE：管理员已在后台配过的策略不覆盖。
INSERT IGNORE INTO agt_action_policy (id, action_code, biz_code, level, limits, shadow, changed_by, changed_at, version, created_at) VALUES
(8, 'cs.classify', 'self.vsmall.2c', 'L2', JSON_OBJECT('perDay', 1000), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3)),
(9, 'cs.reply.order-status', 'self.vsmall.2c', 'L1', JSON_OBJECT('perDay', 200), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3)),
(10, 'cs.reply.general', 'self.vsmall.2c', 'L1', JSON_OBJECT('perDay', 100), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3)),
(11, 'review.moderate', 'self.vsmall.2c', 'L1', JSON_OBJECT('perDay', 500), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3)),
(12, 'review.reply', 'self.vsmall.2c', 'L1', JSON_OBJECT('perDay', 50), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3));

-- ③ 业务页面按对象查待处理条目（InboxApi.pending，AGW 遗留 #544 ⑤）的索引。
ALTER TABLE agt_inbox_item ADD KEY idx_action_target (action_code, target, status);
