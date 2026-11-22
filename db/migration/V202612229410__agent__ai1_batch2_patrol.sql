-- 归属：agent（agt_prompt、agt_action_policy、agt_patrol_rule、agt_patrol_finding）。平台 SPI 计划 AI1 第二批（设计变更 platform-spi #580 起）。
-- ① 提示词版本登记（正文在 modules/agent/src/main/resources/prompts/<code>/v1.md；改正文必须升版本并新增迁移登记）。
INSERT INTO agt_prompt (id, prompt_code, prompt_version, content_sha256, description, status, created_at, updated_at) VALUES
  (5600006, 'supply-triage', 1, 'e1ae99fd1fa5b8f9eeba860d8983424a3cd354ab9ab6d7261c4848f4b8426a3f', '订单管家：供应链异常工单分诊（重试 / 换源 / 转人，涉及钱的转人；supply.exception.*，L1）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5600007, 'recon-explain', 1, '4b3b7487cc884a28aed00ba7f371b7cf57cb43991dd549750998920a07b947b6', '财务助理：对账差异原因说明（只出说明不调账，数字只用输入；recon.explain，L2）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  (5600008, 'patrol-summarize', 1, 'f3aa787b7de1ef73af6875bc0466e8b0d6025277d7b50346616082829af317b2', '运营：巡检发现一句话摘要（只用发现里的数字；patrol.finding 的依据）', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

-- ② 动作起始级别与限额（self.vsmall.2c；id 13–17 按 modules/agent/CLAUDE.md 登记）。用户决定 AI1-1：跟价 ±5%、一期动作均 L1；
--   recon.explain 内部类直接 L2（只出说明）；patrol.finding 只建议 L0。INSERT IGNORE：后台配过的策略不覆盖。
INSERT IGNORE INTO agt_action_policy (id, action_code, biz_code, level, limits, shadow, changed_by, changed_at, version, created_at) VALUES
(13, 'pricing.follow-cost', 'self.vsmall.2c', 'L1', JSON_OBJECT('maxPctPerChange', 0.05, 'perOfferPerDay', 1, 'perDay', 50), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3)),
(14, 'supply.exception.retry', 'self.vsmall.2c', 'L1', JSON_OBJECT('perDay', 100), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3)),
(15, 'supply.exception.switch-source', 'self.vsmall.2c', 'L1', JSON_OBJECT('perDay', 100), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3)),
(16, 'recon.explain', 'self.vsmall.2c', 'L2', JSON_OBJECT('perDay', 200), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3)),
(17, 'patrol.finding', 'self.vsmall.2c', 'L0', JSON_OBJECT(), 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3));

-- ③ 巡检：规则开关（没有行的规则按启用）与发现去重（同一规则同一对象 7 天内不重复进收件箱）。
CREATE TABLE agt_patrol_rule (
  rule_code   VARCHAR(64)  NOT NULL,
  enabled     TINYINT      NOT NULL DEFAULT 1,
  updated_by  BIGINT       NOT NULL DEFAULT 0,
  updated_at  DATETIME(3)  NOT NULL,
  version     INT          NOT NULL DEFAULT 0,
  PRIMARY KEY (rule_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'AI 主动巡检规则开关';

CREATE TABLE agt_patrol_finding (
  rule_code         VARCHAR(64)   NOT NULL,
  target            VARCHAR(128)  NOT NULL COMMENT '对象，如 order:<订单号>、offer:<id>',
  last_reported_at  DATETIME(3)   NOT NULL COMMENT '最近一次写进收件箱的时间（UTC）',
  run_id            BIGINT        NOT NULL COMMENT '最近一次的动作记录（agt_action_run.id）',
  times             INT           NOT NULL DEFAULT 1,
  PRIMARY KEY (rule_code, target)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'AI 主动巡检发现去重';
