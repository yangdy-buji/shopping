-- 归属：selection。平台 SPI 计划 X3（设计变更 platform-spi #640–#659）：人工决策与一键上架的可续传流程。
--   sel_decision：人对候选的决定（LIST / WATCH / REJECT）与 AI 当时的建议并列；overrides = 人改过的上架内容，expectation = 报告的预期指标快照（X4 复盘对比）。
--   sel_listing：一个 LIST 决定一行：上架内容快照、流程状态、各步产出的外部单据 id（货源、提交号、商品、offer、绑定），租约防并发执行。
--   sel_listing_flow：流程每步一行（决策 × 步骤唯一），status / attempt / last_error / output，断点续传；幂等键 = 决策 id + 步骤。
-- 选品只写自己的表，其他模块一律经各自 api（评审页 A3）。金额 DECIMAL(18,2) + currency；时间 UTC DATETIME(3)；业务日按洛杉矶。
CREATE TABLE sel_decision (
  id                 BIGINT        NOT NULL COMMENT '雪花 id',
  candidate_id       BIGINT        NOT NULL COMMENT 'sel_candidate.id',
  topic_id           BIGINT        NOT NULL,
  biz_date           DATE          NOT NULL COMMENT '做决定的业务日（洛杉矶）',
  decision           VARCHAR(8)    NOT NULL COMMENT 'LIST / WATCH / REJECT',
  reason_code        VARCHAR(24)   NULL COMMENT '驳回原因：LOW_MARGIN / HIGH_RISK / OFF_POSITIONING / SOURCE_QUALITY / OTHER',
  note               VARCHAR(500)  NULL,
  ai_recommendation  VARCHAR(8)    NULL COMMENT 'AI 当时的建议 LIST / WATCH / SKIP（只是建议）',
  overrides          JSON          NULL COMMENT '人改过的上架内容（与 AI 草稿或缺省值不同的字段）',
  expectation        JSON          NULL COMMENT '报告的预期指标快照（30 天销量区间、转化率区间等）',
  watch_until        DATE          NULL COMMENT 'WATCH：到期前不再出现在今日推荐',
  decided_by         BIGINT        NOT NULL,
  decided_at         DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  KEY idx_sel_decision_candidate (candidate_id, decided_at),
  KEY idx_sel_decision_day (biz_date, decision)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '选品人工决策（平台 SPI X3）';

CREATE TABLE sel_listing (
  id                  BIGINT         NOT NULL COMMENT '雪花 id',
  decision_id         BIGINT         NOT NULL,
  candidate_id        BIGINT         NOT NULL,
  supplier_id         BIGINT         NOT NULL,
  ext_product_id      VARCHAR(64)    NOT NULL,
  ext_variant_id      VARCHAR(64)    NOT NULL,
  content             JSON           NOT NULL COMMENT '上架内容：title、features、description、imageUrls、categoryId、brand、attributes',
  currency            CHAR(3)        NOT NULL DEFAULT 'USD',
  price               DECIMAL(18,2)  NOT NULL COMMENT '售价（预览里确认的）',
  stock_cap           INT            NOT NULL COMMENT '同步到供应商虚拟仓的可售上限',
  status              VARCHAR(16)    NOT NULL COMMENT 'RUNNING / WAITING / FAILED / LISTED / ABORTED（发品被驳回，决定回到候选）',
  current_step        VARCHAR(16)    NOT NULL COMMENT '下一个要做的步骤；完成后为 DONE',
  source_product_id   BIGINT         NULL COMMENT 'supply 货源商品 id（①）',
  source_variant_id   BIGINT         NULL,
  submission_no       VARCHAR(32)    NULL COMMENT '发品协议提交号（③）',
  product_id          BIGINT         NULL COMMENT '审核通过后的产品（④）',
  offer_id            BIGINT         NULL,
  binding_id          BIGINT         NULL COMMENT 'supply_sku_binding.id（⑤，只经 BindingApi 写）',
  last_error          VARCHAR(500)   NULL COMMENT '最近一次失败的步骤与原因（资源 key + 参数，不含个人信息）',
  next_retry_at       DATETIME(3)    NULL COMMENT '可重试错误的下次自动重试时间；等待中的步骤为下次轮询时间',
  lease_until         DATETIME(3)    NULL COMMENT '执行租约：未过期时别的执行者不进入',
  listed_at           DATETIME(3)    NULL,
  delisted_at         DATETIME(3)    NULL,
  created_by          BIGINT         NOT NULL,
  version             INT            NOT NULL DEFAULT 0,
  created_at          DATETIME(3)    NOT NULL,
  updated_at          DATETIME(3)    NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_sel_listing_decision (decision_id),
  KEY idx_sel_listing_candidate (candidate_id),
  KEY idx_sel_listing_status (status, next_retry_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '一键上架实例（平台 SPI X3）';

CREATE TABLE sel_listing_flow (
  decision_id   BIGINT        NOT NULL,
  step          VARCHAR(16)   NOT NULL COMMENT 'SOURCE_APPROVE / ASSET_REGISTER / LISTING_SUBMIT / REVIEW / BIND / PRICE / ON_SHELF',
  seq           INT           NOT NULL COMMENT '步骤顺序 1–7',
  status        VARCHAR(16)   NOT NULL COMMENT 'PENDING / SUCCEEDED / WAITING / FAILED',
  attempt       INT           NOT NULL DEFAULT 0,
  error_kind    VARCHAR(16)   NULL COMMENT 'RETRYABLE（自动重试）/ BUSINESS（等人处理）',
  last_error    VARCHAR(500)  NULL,
  output        JSON          NULL COMMENT '该步产出（外部单据 id、提示），幂等续传依据',
  updated_at    DATETIME(3)   NOT NULL,
  PRIMARY KEY (decision_id, step)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '一键上架的步骤进度（平台 SPI X3）';
