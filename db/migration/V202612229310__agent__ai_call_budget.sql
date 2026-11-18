-- 归属：agent（平台 SPI 计划 N1，设计变更 platform-spi #504–#509）。AI 自动化页「护栏」「成本」；评审页 A9、模块命名表（预算、审计留平台侧）。
--   agt_prompt：提示词版本登记（正文在仓库 modules/agent/src/main/resources/prompts/<code>/v<n>.md，这里只登记版本与正文 SHA-256，
--               网关渲染前核对哈希，正文被改而未登记新版本即拒绝调用）。生产提示词由各技能的任务（N3、AI1）登记，本脚本不预置。
--   agt_ai_call：每次 AI 调用的审计（不存提示词与输出原文，只存渲染后全文与输出的 SHA-256、模型、用量、花费与结果）；保留 13 个月（agent.ai-call-purge）。
--   agt_ai_budget_month：月度预算与累计花费（业务月按 America/Los_Angeles），scope = TOTAL 或 ROLE:<角色>；累加用条件更新（version）。
--   agt_ai_batch：批量请求的批次（提供方批次 id、状态、调用方用途），轮询任务 agent.ai-batch-poll 推进；条目的审计行带 batch_id。
-- 时间一律 UTC DATETIME(3)；美元花费 DECIMAL(18,6)（单次调用常不足 1 美分），预算上限 DECIMAL(18,2)。
CREATE TABLE agt_prompt (
  id              BIGINT        NOT NULL,
  prompt_code     VARCHAR(64)   NOT NULL COMMENT '提示词编码（= prompts/ 下的目录名）',
  prompt_version  INT           NOT NULL,
  content_sha256  CHAR(64)      NOT NULL COMMENT '正文文件的 SHA-256（十六进制小写）',
  description     VARCHAR(255)  NULL,
  status          VARCHAR(16)   NOT NULL COMMENT 'ACTIVE / RETIRED',
  created_at      DATETIME(3)   NOT NULL,
  updated_at      DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_code_version (prompt_code, prompt_version)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'AI 提示词版本登记（正文在仓库）';

CREATE TABLE agt_ai_call (
  id                  BIGINT         NOT NULL,
  biz_code            VARCHAR(64)    NOT NULL DEFAULT '',
  role                VARCHAR(32)    NOT NULL,
  skill               VARCHAR(64)    NOT NULL,
  prompt_code         VARCHAR(64)    NOT NULL,
  prompt_version      INT            NOT NULL,
  model_tier          VARCHAR(16)    NOT NULL COMMENT 'LIGHT / STANDARD',
  model               VARCHAR(64)    NOT NULL DEFAULT '' COMMENT '实际作答的模型（回落时与请求的不同）；未发出时为请求的模型',
  provider_code       VARCHAR(32)    NOT NULL DEFAULT '',
  batch_id            BIGINT         NULL COMMENT '批量条目所属的 agt_ai_batch',
  custom_id           VARCHAR(64)    NULL COMMENT '批量条目的对应键',
  input_hash          CHAR(64)       NOT NULL COMMENT '渲染后的系统提示 + 用户消息全文的 SHA-256',
  output_hash         CHAR(64)       NULL,
  input_tokens        BIGINT         NOT NULL DEFAULT 0,
  output_tokens       BIGINT         NOT NULL DEFAULT 0,
  cache_read_tokens   BIGINT         NOT NULL DEFAULT 0,
  cache_write_tokens  BIGINT         NOT NULL DEFAULT 0,
  cost_usd            DECIMAL(18,6)  NOT NULL DEFAULT 0,
  outcome             VARCHAR(24)    NOT NULL COMMENT 'OK / REFUSED / INVALID_OUTPUT / BUDGET_EXHAUSTED / PII_BLOCKED / FAILED / PENDING（批量处理中）',
  error_kind          VARCHAR(32)    NULL COMMENT 'SPI 错误分类或提供方错误类型',
  duration_ms         BIGINT         NOT NULL DEFAULT 0,
  created_at          DATETIME(3)    NOT NULL,
  updated_at          DATETIME(3)    NOT NULL,
  PRIMARY KEY (id),
  KEY idx_created (created_at),
  KEY idx_role_created (role, created_at),
  KEY idx_skill_created (skill, created_at),
  KEY idx_batch (batch_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'AI 调用审计（不存提示词与输出原文；保留 13 个月）';

CREATE TABLE agt_ai_budget_month (
  month       CHAR(7)        NOT NULL COMMENT '业务月 yyyy-MM（America/Los_Angeles）',
  scope       VARCHAR(48)    NOT NULL COMMENT 'TOTAL / ROLE:<角色>',
  limit_usd   DECIMAL(18,2)  NOT NULL COMMENT '最近一次预检时的上限（取自 sys_config，仅供展示；判定以 sys_config 现值为准）',
  spent_usd   DECIMAL(18,6)  NOT NULL DEFAULT 0,
  version     INT            NOT NULL DEFAULT 0,
  created_at  DATETIME(3)    NOT NULL,
  updated_at  DATETIME(3)    NOT NULL,
  PRIMARY KEY (month, scope)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'AI 月度预算与累计花费';

CREATE TABLE agt_ai_batch (
  id                 BIGINT        NOT NULL,
  provider_code      VARCHAR(32)   NOT NULL,
  connection_id      VARCHAR(64)   NOT NULL,
  provider_batch_id  VARCHAR(128)  NOT NULL,
  biz_code           VARCHAR(64)   NOT NULL DEFAULT '',
  role               VARCHAR(32)   NOT NULL,
  skill              VARCHAR(64)   NOT NULL,
  purpose            VARCHAR(64)   NOT NULL COMMENT '调用方给的用途标记，随 AiBatchCompleted 发出，调用方据此认领',
  item_count         INT           NOT NULL,
  output_schema      TEXT          NULL COMMENT '结构化输出的 JSON Schema（代码里定义，不含业务数据）；结果按它校验',
  status             VARCHAR(16)   NOT NULL COMMENT 'IN_PROGRESS / ENDED / FAILED',
  succeeded          INT           NOT NULL DEFAULT 0,
  errored            INT           NOT NULL DEFAULT 0,
  canceled           INT           NOT NULL DEFAULT 0,
  expired            INT           NOT NULL DEFAULT 0,
  poll_count         INT           NOT NULL DEFAULT 0,
  next_poll_at       DATETIME(3)   NOT NULL,
  ended_at           DATETIME(3)   NULL,
  version            INT           NOT NULL DEFAULT 0,
  created_at         DATETIME(3)   NOT NULL,
  updated_at         DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_provider_batch (provider_code, provider_batch_id),
  KEY idx_status_poll (status, next_poll_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'AI 批量批次';
