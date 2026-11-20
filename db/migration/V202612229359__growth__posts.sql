-- 归属：growth。平台 SPI 计划 G2（设计变更 platform-spi #710–#729）：社媒账号、活动、帖子创意与各平台变体、发布任务。
--   grw_account：官方社媒账号（授权与令牌 G3）；新账号预热期 warmup_until 之前只允许人工发。
--   grw_campaign：活动，code 即 utm_campaign（[a-z0-9_]{3,40}）。
--   grw_post：一篇创意（AI 生成 + 人工编辑），状态 DRAFT / IN_REVIEW / APPROVED / SCHEDULED / PUBLISHED / FAILED / ARCHIVED / PAUSED；
--             request_id 幂等；ai_call_id 关联 agt_ai_call（审计与花费以 agent 为准）；check_result 为最近一次自动检查。
--   grw_post_variant：各平台变体，每个变体一个短链（short_link_id → ana_short_link，utm_content = pv_<id 的 base36>）。
--   grw_publish_task：发布队列（G3 执行）。只能由审核通过写入（PublishQueueWriter：写入条件含帖子已审核通过），变体唯一。
-- 时间一律 UTC DATETIME(3)；金额 DECIMAL(18,2) + currency。
CREATE TABLE grw_account (
  id                BIGINT        NOT NULL COMMENT '雪花 id',
  platform          VARCHAR(16)   NOT NULL COMMENT 'PINTEREST / INSTAGRAM / FACEBOOK / TIKTOK / X',
  handle            VARCHAR(64)   NOT NULL COMMENT '平台账号名（不带 @）',
  display_name      VARCHAR(128)  NULL,
  provider_code     VARCHAR(64)   NULL COMMENT '发布接入包（G3）',
  credential_ref    VARCHAR(255)  NULL COMMENT '凭证引用（G3，不存令牌明文）',
  token_expires_at  DATETIME(3)   NULL,
  daily_cap         INT           NOT NULL DEFAULT 3,
  status            VARCHAR(16)   NOT NULL COMMENT 'ACTIVE / DISABLED',
  warmup_until      DATETIME(3)   NULL COMMENT '预热截止：之前只允许人工发（growth.account.warmup-days）',
  created_by        BIGINT        NOT NULL,
  version           INT           NOT NULL DEFAULT 0,
  created_at        DATETIME(3)   NOT NULL,
  updated_at        DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_grw_account (platform, handle)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '官方社媒账号（平台 SPI G2）';

CREATE TABLE grw_campaign (
  id              BIGINT         NOT NULL COMMENT '雪花 id',
  code            VARCHAR(40)    NOT NULL COMMENT 'utm_campaign',
  name            VARCHAR(128)   NOT NULL,
  start_at        DATETIME(3)    NULL,
  end_at          DATETIME(3)    NULL,
  coupon_rule_id  BIGINT         NULL COMMENT '券规则 id（G4 渠道券码）',
  budget          DECIMAL(18,2)  NULL,
  currency        CHAR(3)        NULL,
  status          VARCHAR(16)    NOT NULL COMMENT 'ACTIVE / ENDED',
  created_by      BIGINT         NOT NULL,
  version         INT            NOT NULL DEFAULT 0,
  created_at      DATETIME(3)    NOT NULL,
  updated_at      DATETIME(3)    NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_grw_campaign_code (code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '引流活动（平台 SPI G2）';

CREATE TABLE grw_post (
  id               BIGINT         NOT NULL COMMENT '雪花 id',
  request_id       VARCHAR(64)    NOT NULL COMMENT '幂等键',
  campaign_id      BIGINT         NULL,
  topic            VARCHAR(255)   NOT NULL,
  trend_topic_id   BIGINT         NULL COMMENT '选品趋势主题（selection 传入）',
  trend_evidence   VARCHAR(2000)  NULL,
  product_ids      JSON           NOT NULL COMMENT '引用的产品 id',
  status           VARCHAR(16)    NOT NULL,
  source           VARCHAR(24)    NOT NULL COMMENT 'MANUAL / SELECTION_REVIEW / TREND',
  ai_status        VARCHAR(16)    NOT NULL COMMENT 'OK / FALLBACK / UNAVAILABLE / NONE',
  ai_call_id       BIGINT         NULL COMMENT 'agt_ai_call.id',
  title            VARCHAR(255)   NULL,
  body             TEXT           NULL,
  selling_points   JSON           NULL,
  cta              VARCHAR(255)   NULL,
  hashtags         JSON           NULL,
  scheduled_at     DATETIME(3)    NULL COMMENT '统一排期时间（空 = 审核通过即发）',
  check_result     JSON           NULL COMMENT '最近一次自动检查的问题',
  checked_at       DATETIME(3)    NULL,
  review_note      VARCHAR(500)   NULL,
  submitted_by     BIGINT         NULL,
  submitted_at     DATETIME(3)    NULL,
  approved_by      BIGINT         NULL,
  approved_at      DATETIME(3)    NULL,
  created_by       BIGINT         NOT NULL,
  version          INT            NOT NULL DEFAULT 0,
  created_at       DATETIME(3)    NOT NULL,
  updated_at       DATETIME(3)    NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_grw_post_request (request_id),
  KEY idx_grw_post_status (status, updated_at),
  KEY idx_grw_post_campaign (campaign_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '帖子创意（平台 SPI G2）';

CREATE TABLE grw_post_variant (
  id                 BIGINT         NOT NULL COMMENT '雪花 id',
  post_id            BIGINT         NOT NULL,
  platform           VARCHAR(16)    NOT NULL,
  account_id         BIGINT         NULL,
  text               TEXT           NULL,
  hashtags           JSON           NULL,
  asset_ids          JSON           NULL COMMENT '素材库 id（agt_asset），顺序即发布顺序',
  overlay_text       VARCHAR(120)   NULL COMMENT '模板叠字',
  link_url           VARCHAR(1024)  NULL COMMENT '帖子里放的链接（Pinterest 为商品页 + UTM，Facebook / X 为短链，Instagram / TikTok 为空）',
  short_link_id      BIGINT         NULL COMMENT 'ana_short_link.id',
  short_url          VARCHAR(255)   NULL,
  utm_content        VARCHAR(32)    NOT NULL COMMENT 'pv_<id 的 base36>',
  scheduled_at       DATETIME(3)    NULL COMMENT '变体希望的发布时间（空 = 帖子统一时间）',
  publish_mode       VARCHAR(8)     NOT NULL DEFAULT 'AUTO' COMMENT 'AUTO / MANUAL（预热期只人工发）',
  publish_status     VARCHAR(16)    NOT NULL DEFAULT 'NONE' COMMENT 'NONE / QUEUED / PUBLISHED / FAILED（G3）',
  external_post_id   VARCHAR(128)   NULL,
  external_url       VARCHAR(1024)  NULL,
  error              VARCHAR(500)   NULL,
  violations         JSON           NULL COMMENT '保存时的内容检查结果',
  version            INT            NOT NULL DEFAULT 0,
  created_at         DATETIME(3)    NOT NULL,
  updated_at         DATETIME(3)    NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_grw_variant_platform (post_id, platform),
  KEY idx_grw_variant_account (account_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '帖子的各平台变体（平台 SPI G2）';

CREATE TABLE grw_publish_task (
  id               BIGINT        NOT NULL COMMENT '雪花 id',
  variant_id       BIGINT        NOT NULL,
  post_id          BIGINT        NOT NULL,
  account_id       BIGINT        NULL,
  due_at           DATETIME(3)   NOT NULL COMMENT '到期发布时间（UTC）',
  mode             VARCHAR(8)    NOT NULL COMMENT 'AUTO / MANUAL',
  status           VARCHAR(16)   NOT NULL COMMENT 'PENDING / RUNNING / DONE / FAILED / CANCELLED',
  attempt          INT           NOT NULL DEFAULT 0,
  next_attempt_at  DATETIME(3)   NULL,
  lease_until      DATETIME(3)   NULL,
  approved_by      BIGINT        NOT NULL COMMENT '审核人（写入时取帖子的 approved_by）',
  post_version     INT           NOT NULL COMMENT '审核通过时的帖子版本',
  last_error       VARCHAR(500)  NULL,
  created_at       DATETIME(3)   NOT NULL,
  updated_at       DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_grw_task_variant (variant_id),
  KEY idx_grw_task_due (status, due_at),
  KEY idx_grw_task_post (post_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '发布队列（平台 SPI G2 写入、G3 执行；只能由审核通过写入）';
