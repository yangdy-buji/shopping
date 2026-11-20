-- 归属：selection。平台 SPI 计划 X4（设计变更 platform-spi #660–#679）：上架后复盘、AI 采纳率与命中率。
--   sel_review：智能选品上架的商品在第 7、14、30 天（之后每 30 天）一张复盘卡片：实际指标（全部经各模块 api 取得）对比上架时的预期，AI 五类建议
--     （经确定性护栏 ReviewRules），运营采纳 / 不采纳与执行结果；outcome_label 由 selection.hit-rate 在卡片 30 天后回填（命中率依据）。
--   sel_ai_stats：按月、按决策类型与建议的采纳率与命中率汇总（AI 与人工并排），由 selection.hit-rate 每天重算。
--   sel_listing 增列：上架决策 30 天后的结果（命中率的「上架」一类）与货源连续缺货的起始日（复盘任务每天按 SourceHealthApi 维护）。
-- 选品只写自己的表，其他模块一律经各自 api。时间 UTC DATETIME(3)；业务日按洛杉矶。
CREATE TABLE sel_review (
  id                  BIGINT        NOT NULL COMMENT '雪花 id',
  listing_id          BIGINT        NOT NULL COMMENT 'sel_listing.id',
  decision_id         BIGINT        NOT NULL,
  offer_id            BIGINT        NOT NULL,
  product_id          BIGINT        NOT NULL,
  period              VARCHAR(8)    NOT NULL COMMENT 'D7 / D14 / D30 / M2（第 60 天）/ M3 …',
  period_days         INT           NOT NULL COMMENT '周期结束距上架的天数（7、14、30、60…）',
  window_from         DATETIME(3)   NOT NULL COMMENT '统计窗口（UTC）：D7 / D14 / D30 从上架起；Mn 为最近 30 天',
  window_to           DATETIME(3)   NOT NULL,
  biz_date            DATE          NOT NULL COMMENT '生成卡片的业务日（洛杉矶）',
  metrics             JSON          NOT NULL COMMENT 'ReviewMetricsAssembler 汇总的指标（来源模块、口径、不可用的标注）',
  verdict             VARCHAR(16)   NOT NULL COMMENT '销量对比预期（按窗口天数折算）：ABOVE / WITHIN / BELOW / NO_EXPECTATION',
  ai_status           VARCHAR(24)   NOT NULL COMMENT 'OK / NOT_GENERATED（AI 不可用、超预算、输出不合法）',
  ai_recommendation   VARCHAR(8)    NULL COMMENT '护栏后的建议：BOOST / KEEP / ADJUST / WATCH / DELIST（只是建议）',
  ai_raw              VARCHAR(8)    NULL COMMENT 'AI 原始建议（护栏前）',
  guard_code          VARCHAR(32)   NULL COMMENT '护栏改写原因：DELIST_CONDITION_UNMET / NO_EXPOSURE / INSUFFICIENT_DATA',
  delist_conditions   JSON          NULL COMMENT '满足的下架条件：BELOW_TWICE_TREND_DOWN / RETURN_RATE / DISPUTE_RATE / LONG_OOS',
  ai_output           JSON          NULL COMMENT 'AI 结构化输出（reasons、adjustments）',
  ai_run_id           BIGINT        NULL COMMENT 'sel_ai_run.id',
  human_action        VARCHAR(16)   NULL COMMENT 'ADOPTED / DECLINED',
  action_status       VARCHAR(16)   NULL COMMENT '采纳后的执行：DONE / FAILED / RECORDED（维持、观察只记录）',
  action_result       JSON          NULL COMMENT '执行结果（帖子 id、下架、改标题主图的修改建议号与回滚句柄、失败原因 key）',
  action_note         VARCHAR(500)  NULL,
  acted_by            BIGINT        NULL,
  acted_at            DATETIME(3)   NULL,
  outcome_label       VARCHAR(16)   NULL COMMENT '卡片 30 天后：MET / MISSED（对比预期下沿）/ DELISTED（期间已下架，不评估）/ NO_EXPECTATION',
  outcome_at          DATETIME(3)   NULL,
  version             INT           NOT NULL DEFAULT 0,
  created_at          DATETIME(3)   NOT NULL,
  updated_at          DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_sel_review_period (listing_id, period),
  KEY idx_sel_review_day (biz_date, human_action),
  KEY idx_sel_review_outcome (outcome_label, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '选品上架后复盘卡片（平台 SPI X4）';

CREATE TABLE sel_ai_stats (
  month             CHAR(7)       NOT NULL COMMENT 'yyyy-MM（洛杉矶，按卡片 / 上架决策所在月）',
  kind              VARCHAR(8)    NOT NULL COMMENT 'LISTING（上架决策）/ REVIEW（复盘建议）',
  recommendation    VARCHAR(8)    NOT NULL COMMENT 'AI 建议（LIST / WATCH / SKIP / BOOST / KEEP / ADJUST / DELIST）或 ALL（合计）',
  total             INT           NOT NULL COMMENT '有 AI 建议的数',
  acted             INT           NOT NULL COMMENT '人已处理的（复盘：采纳或不采纳；上架：做了决定）',
  adopted           INT           NOT NULL COMMENT '人采纳 AI 建议的',
  ai_evaluated      INT           NOT NULL COMMENT '30 天后能评估 AI 建议的',
  ai_hits           INT           NOT NULL,
  human_evaluated   INT           NOT NULL COMMENT '30 天后能评估人工决策的',
  human_hits        INT           NOT NULL,
  updated_at        DATETIME(3)   NOT NULL,
  PRIMARY KEY (month, kind, recommendation)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '选品 AI 采纳率与命中率月度汇总（平台 SPI X4）';

ALTER TABLE sel_listing
  ADD COLUMN outcome_label VARCHAR(16) NULL COMMENT '上架 30 天后：MET / MISSED（30 天销量对比预期下沿）/ NO_EXPECTATION / DELISTED' AFTER delisted_at,
  ADD COLUMN outcome_at    DATETIME(3) NULL AFTER outcome_label,
  ADD COLUMN oos_since     DATE        NULL COMMENT '货源可售数为 0 的起始业务日（复盘任务每天维护；有货时清空）' AFTER outcome_at;
