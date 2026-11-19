-- 归属：selection。平台 SPI 计划 X1（设计变更 platform-spi #608–#612）：热度来源配置、原始信号与每日采集记录。
--   sel_source_config：每个来源一行（平台默认提供方 internal / manual / websearch + 接入包来源如 youtube）；启停、权重、来源参数、合规确认、合同信息、
--                      最近一次结果。接入包来源在后台第一次列出时补行（未启用）。
--   sel_signal：原始信号（provider 只报原始值；strength 由 X2 按来源近 30 天分位数归一后回填）。同一来源、同一业务日、同一去重键只一行（当天重跑幂等，
--               跨天保留每日观测供归一与增长）；保留 90 天（sys_config selection.signal.retention-days），来源条款更短的按来源期限清理。
--   sel_collect_run：每个业务日 × 来源一行（重跑覆盖并累加 attempts）：阶段、状态、条数、失败分类。
-- 时间一律 UTC DATETIME(3)；业务日 biz_date 按 America/Los_Angeles。
CREATE TABLE sel_source_config (
  source_code              VARCHAR(32)    NOT NULL COMMENT '来源 code（= 提供方 code）',
  enabled                  TINYINT        NOT NULL DEFAULT 0,
  schedule                 VARCHAR(16)    NOT NULL DEFAULT 'DAILY' COMMENT '一期只有 DAILY（任务 selection.signal-collect）；导入类来源为 MANUAL',
  quota                    JSON           NULL COMMENT '来源的配额覆盖（预留；R7 统一计量前不执行）',
  settings                 JSON           NULL COMMENT '来源参数（不含凭证），合并进调用上下文',
  credential_ref           VARCHAR(128)   NULL COMMENT '凭证引用（接入包来源的凭证在连接配置里，此列只作展示）',
  compliance_class         VARCHAR(16)    NOT NULL COMMENT 'OFFICIAL_API / LICENSED_VENDOR / OPERATOR_IMPORT（取自提供方声明）',
  compliance_confirmed_by  BIGINT         NULL,
  compliance_confirmed_at  DATETIME(3)    NULL,
  contract_no              VARCHAR(64)    NULL,
  contract_expires_at      DATE           NULL COMMENT 'LICENSED_VENDOR 必填；过期由采集任务自动停用',
  weight                   DECIMAL(5,2)   NOT NULL DEFAULT 1.00,
  reliability              DECIMAL(5,4)   NULL COMMENT '可信度（X4 复盘后按月统计；一期只展示）',
  last_run_at              DATETIME(3)    NULL,
  last_status              VARCHAR(16)    NULL,
  last_error               VARCHAR(255)   NULL COMMENT '失败分类与说明，不含凭证与个人信息',
  version                  INT            NOT NULL DEFAULT 0,
  updated_by               BIGINT         NOT NULL DEFAULT 0,
  created_at               DATETIME(3)    NOT NULL,
  updated_at               DATETIME(3)    NOT NULL,
  PRIMARY KEY (source_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '热度来源配置（平台 SPI X1）';

CREATE TABLE sel_signal (
  id             BIGINT          NOT NULL COMMENT '雪花 id',
  source_code    VARCHAR(32)     NOT NULL,
  biz_date       DATE            NOT NULL COMMENT '采集业务日（America/Los_Angeles）',
  dedup_key      VARCHAR(128)    NOT NULL COMMENT '来源内稳定的去重键',
  kind           VARCHAR(24)     NOT NULL COMMENT 'KEYWORD / PRODUCT_MENTION / VIDEO / RANKING_ITEM / SEARCH_QUERY',
  text           VARCHAR(255)    NOT NULL COMMENT '关键词或商品名',
  category_hint  VARCHAR(128)    NULL,
  metric_type    VARCHAR(24)     NOT NULL,
  raw_value      DECIMAL(20,4)   NOT NULL COMMENT '来源原始值（尺度各异）',
  strength       DECIMAL(6,4)    NULL COMMENT '0–1 强度（X2 归一后回填）',
  growth         DECIMAL(12,4)   NULL COMMENT '来源自带的增长率',
  evidence       JSON            NOT NULL COMMENT '[{url, title, publisher, excerpt}]，摘录不含个人信息',
  product_hint   JSON            NULL COMMENT '{title, imageUrl, url, observedPrice}',
  region         VARCHAR(8)      NOT NULL,
  observed_at    DATETIME(3)     NOT NULL,
  window_from    DATETIME(3)     NOT NULL,
  window_to      DATETIME(3)     NOT NULL,
  created_by     BIGINT          NOT NULL DEFAULT 0 COMMENT '人工导入的员工 id；采集为 0',
  created_at     DATETIME(3)     NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_sel_signal_day (source_code, biz_date, dedup_key),
  KEY idx_sel_signal_key (source_code, dedup_key),
  KEY idx_sel_signal_date (biz_date),
  KEY idx_sel_signal_created (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '热度原始信号（平台 SPI X1）';

CREATE TABLE sel_collect_run (
  id             BIGINT         NOT NULL COMMENT '雪花 id',
  biz_date       DATE           NOT NULL,
  source_code    VARCHAR(32)    NOT NULL,
  phase          VARCHAR(16)    NOT NULL COMMENT 'DISCOVER / VERIFY',
  status         VARCHAR(16)    NOT NULL COMMENT 'SUCCEEDED / FAILED / SKIPPED',
  signal_count   INT            NOT NULL DEFAULT 0 COMMENT '本次新入库条数',
  error_kind     VARCHAR(32)    NULL COMMENT '失败分类（SpiException.Kind）或跳过原因',
  error_detail   VARCHAR(255)   NULL,
  attempts       INT            NOT NULL DEFAULT 1,
  started_at     DATETIME(3)    NOT NULL,
  finished_at    DATETIME(3)    NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_sel_collect_run (biz_date, source_code),
  KEY idx_sel_collect_run_finished (finished_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '热度来源每日采集记录（平台 SPI X1）';

-- 平台默认提供方的缺省配置：站内（自有数据，启用）、人工（只接受导入，启用；不参与调度）、网页搜索（未启用，启用时须确认合规；另受开关 selection.source.websearch）
INSERT INTO sel_source_config (source_code, enabled, schedule, compliance_class, weight, version, updated_by, created_at, updated_at) VALUES
  ('internal', 1, 'DAILY', 'OFFICIAL_API', 1.00, 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('manual', 1, 'MANUAL', 'OPERATOR_IMPORT', 1.00, 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('websearch', 0, 'DAILY', 'OFFICIAL_API', 1.00, 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
