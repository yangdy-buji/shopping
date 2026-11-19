-- 归属：selection。平台 SPI 计划 X2（设计变更 platform-spi #616–#639）：选品流水线——归一聚类、货源匹配、测算与硬过滤、六维打分、AI 分析报告。
--   sel_pipeline_run：每个业务日一行，步骤断点（NORMALIZE → CLUSTER → MATCH → SCORE → REPORT → DONE），重跑从未完成的步骤继续。
--   sel_topic：趋势主题（按归一名唯一，跨天合并，last_seen 更新）；驳回后 SUPPRESSED 到 suppressed_until（30 天）不进候选。
--   sel_topic_signal：主题与信号的关联（按业务日；信号按 90 天清理时一并清理）。
--   sel_candidate：候选品（主题 × 供应商 × 外部商品唯一，跨天复用、当天结果覆盖）：首选变体、测算、硬过滤结果。
--   sel_score：当天通过硬过滤的候选的分数（候选 × 业务日唯一），score_version = 权重内容哈希，历史分数不重算。
--   sel_ai_run：选品侧保存的 AI 产出（聚类、重排、品牌初筛、分析报告）；调用审计（模型、提示词版本、花费）以 agt_ai_call 为准。
-- 金额 DECIMAL(18,2) + currency；时间一律 UTC DATETIME(3)；业务日 biz_date 按 America/Los_Angeles。
CREATE TABLE sel_pipeline_run (
  id                  BIGINT        NOT NULL COMMENT '雪花 id',
  biz_date            DATE          NOT NULL,
  step                VARCHAR(16)   NOT NULL COMMENT '下一个要做的步骤：NORMALIZE / CLUSTER / MATCH / SCORE / REPORT / DONE',
  status              VARCHAR(16)   NOT NULL COMMENT 'RUNNING / WAITING_BATCH / SUCCEEDED / FAILED / SKIPPED',
  cluster_mode        VARCHAR(8)    NULL COMMENT 'BATCH / SYNC / RULE（AI 不可用时按关键词规则聚类）',
  batch_id            BIGINT        NULL COMMENT 'agt_ai_batch.id（聚类批次）',
  batch_submitted_at  DATETIME(3)   NULL,
  score_version       VARCHAR(16)   NULL,
  signal_count        INT           NOT NULL DEFAULT 0,
  topic_count         INT           NOT NULL DEFAULT 0,
  candidate_count     INT           NOT NULL DEFAULT 0,
  filtered_count      INT           NOT NULL DEFAULT 0,
  recommended_count   INT           NOT NULL DEFAULT 0,
  report_count        INT           NOT NULL DEFAULT 0,
  attempts            INT           NOT NULL DEFAULT 1,
  last_error          VARCHAR(255)  NULL COMMENT '失败步骤与分类，不含个人信息',
  started_at          DATETIME(3)   NOT NULL,
  finished_at         DATETIME(3)   NULL,
  version             INT           NOT NULL DEFAULT 0,
  updated_at          DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_sel_pipeline_run (biz_date),
  KEY idx_sel_pipeline_run_status (status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '选品流水线每日运行与断点（平台 SPI X2）';

CREATE TABLE sel_topic (
  id                    BIGINT        NOT NULL COMMENT '雪花 id',
  name                  VARCHAR(128)  NOT NULL COMMENT '归一名（小写、去标点），合并键',
  display_name          VARCHAR(128)  NOT NULL,
  platform_category_id  BIGINT        NULL COMMENT '平台叶子类目（AI 映射，代码校验在类目树内）',
  search_terms          JSON          NOT NULL COMMENT '3–5 个英文搜索词',
  sample_desc           VARCHAR(500)  NOT NULL DEFAULT '',
  first_seen            DATE          NOT NULL,
  last_seen             DATE          NOT NULL,
  status                VARCHAR(16)   NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / SUPPRESSED（驳回后 30 天）/ EXPIRED',
  suppressed_until      DATE          NULL,
  sourcing_status       VARCHAR(24)   NULL COMMENT '最近一次货源匹配：MATCHED / NO_MATCH / CATALOG_UNAVAILABLE / SKIPPED',
  sourcing_date         DATE          NULL,
  version               INT           NOT NULL DEFAULT 0,
  created_at            DATETIME(3)   NOT NULL,
  updated_at            DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_sel_topic_name (name),
  KEY idx_sel_topic_last_seen (last_seen)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '趋势主题（平台 SPI X2）';

CREATE TABLE sel_topic_signal (
  topic_id    BIGINT  NOT NULL,
  signal_id   BIGINT  NOT NULL,
  biz_date    DATE    NOT NULL,
  PRIMARY KEY (topic_id, signal_id),
  KEY idx_sel_topic_signal_signal (signal_id),
  KEY idx_sel_topic_signal_date (biz_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '主题与信号关联（平台 SPI X2）';

CREATE TABLE sel_candidate (
  id                BIGINT         NOT NULL COMMENT '雪花 id',
  topic_id          BIGINT         NOT NULL,
  supplier_id       BIGINT         NOT NULL COMMENT 'supply_supplier.id（只经 supply :: api）',
  ext_product_id    VARCHAR(64)    NOT NULL COMMENT '供应商商品 id',
  ext_variant_id    VARCHAR(64)    NULL COMMENT '首选变体（最低价、有库存）',
  title             VARCHAR(255)   NOT NULL DEFAULT '',
  image_url         VARCHAR(512)   NULL,
  match_rank        INT            NOT NULL COMMENT '主题内重排后的名次（1–3）',
  currency          CHAR(3)        NOT NULL DEFAULT 'USD',
  source_cost       DECIMAL(18,2)  NULL,
  shipping_cost     DECIMAL(18,2)  NULL,
  landed_cost       DECIMAL(18,2)  NULL COMMENT '建议价下的到手成本',
  floor_price       DECIMAL(18,2)  NULL COMMENT '达到毛利率底线的最低 .99 价',
  suggested_price   DECIMAL(18,2)  NULL,
  margin_amount     DECIMAL(18,2)  NULL,
  margin_rate       DECIMAL(6,4)   NULL,
  cost_detail       JSON           NULL COMMENT '成本拆分、库存、物流方式、重量尺寸、参数快照',
  filter_result     JSON           NULL COMMENT '{passed, hits:[{code, detail}], notes:[…]}',
  status            VARCHAR(16)    NOT NULL COMMENT 'PASSED / FILTERED / UNPRICED（测算没做成）/ DROPPED（重跑后不在主题前 N 个）',
  last_biz_date     DATE           NOT NULL COMMENT '最近一次被流水线评估的业务日',
  version           INT            NOT NULL DEFAULT 0,
  created_at        DATETIME(3)    NOT NULL,
  updated_at        DATETIME(3)    NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_sel_candidate (topic_id, supplier_id, ext_product_id),
  KEY idx_sel_candidate_date (last_biz_date, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '选品候选（平台 SPI X2）';

CREATE TABLE sel_score (
  id               BIGINT         NOT NULL COMMENT '雪花 id',
  candidate_id     BIGINT         NOT NULL,
  biz_date         DATE           NOT NULL,
  score_version    VARCHAR(16)    NOT NULL,
  total            DECIMAL(6,2)   NOT NULL COMMENT '加权和 × 置信系数（0–100）',
  weighted         DECIMAL(6,2)   NOT NULL COMMENT '置信系数之前的加权和',
  confidence       DECIMAL(4,2)   NOT NULL,
  source_count     INT            NOT NULL,
  dimensions       JSON           NOT NULL COMMENT '[{code, score, weight, basisKey, basisArgs}]',
  rank_no          INT            NOT NULL COMMENT '当天名次（分数降序，同分按候选 id）',
  report_status    VARCHAR(16)    NOT NULL DEFAULT 'NOT_REQUESTED' COMMENT 'GENERATED / REUSED / NOT_GENERATED / NOT_REQUESTED（不在前 N 名）',
  ai_run_id        BIGINT         NULL COMMENT 'sel_ai_run.id（分析报告）',
  scored_at        DATETIME(3)    NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_sel_score (candidate_id, biz_date),
  KEY idx_sel_score_day (biz_date, rank_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '选品综合分（平台 SPI X2）';

CREATE TABLE sel_ai_run (
  id               BIGINT         NOT NULL COMMENT '雪花 id',
  ref_type         VARCHAR(16)    NOT NULL COMMENT 'CANDIDATE / TOPIC / RUN',
  ref_id           BIGINT         NOT NULL,
  biz_date         DATE           NOT NULL,
  purpose          VARCHAR(32)    NOT NULL COMMENT 'selection.cluster / selection.rerank / selection.brand-screen / selection.analysis',
  model            VARCHAR(64)    NOT NULL DEFAULT '',
  prompt_code      VARCHAR(64)    NOT NULL,
  prompt_version   INT            NOT NULL,
  input_hash       CHAR(64)       NOT NULL COMMENT '提示变量的 SHA-256',
  outcome          VARCHAR(24)    NOT NULL COMMENT 'AiOutcome 或 UNAVAILABLE / BUDGET_EXHAUSTED / DISABLED',
  output           JSON           NULL,
  citations        JSON           NULL,
  verification     JSON           NULL COMMENT '代码校验：未核实的事实、AI 价格的毛利重算',
  cost_usd         DECIMAL(12,6)  NOT NULL DEFAULT 0,
  ai_call_id       BIGINT         NULL COMMENT 'agt_ai_call.id',
  created_at       DATETIME(3)    NOT NULL,
  PRIMARY KEY (id),
  KEY idx_sel_ai_run_ref (ref_type, ref_id, purpose, created_at),
  KEY idx_sel_ai_run_date (biz_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '选品 AI 产出（平台 SPI X2）';
