-- 归属：growth。平台 SPI 计划 G3（设计变更 platform-spi #740 起）：发布执行、主备提供方、账号授权引用与帖子指标。只做前向兼容变更（加列、加表）。
--   grw_publish_task：执行状态扩展为 PENDING / RUNNING / POLLING（平台异步处理中）/ DONE / FAILED / CANCELLED / MANUAL_DUE（到点待人工发）/ MANUAL_DONE；
--                     provider_code = 本次（或钉住的）提供方：已发出但结果未定（5xx、读超时）后只在同一提供方重试，不换备用（防重复发帖）；
--                     defer_count = 素材转存未完成而顺延的次数（不占重试次数）；prewarmed_at = 到期前预热商品页的时间；published_at 用于按账号、洛杉矶业务日计每日上限。
--   grw_post_variant：provider_code、published_at（回写发布结果；external_post_id / external_url / error 在 G2 已预留）。
--   grw_account_link：社媒账号在各聚合发布服务上的账号引用（令牌由聚合服务保管，这里不存令牌）。
--   grw_post_metrics：按天从平台拉取的累计指标（G4 帖子效果报表用）。
ALTER TABLE grw_publish_task
  ADD COLUMN provider_code     VARCHAR(32)   NULL COMMENT '发布提供方（钉住或已发出）' AFTER last_error,
  ADD COLUMN external_post_id  VARCHAR(128)  NULL COMMENT '提供方的帖子 id（查状态、指标、删帖）' AFTER provider_code,
  ADD COLUMN published_at      DATETIME(3)   NULL COMMENT '发出时间（UTC）' AFTER external_post_id,
  ADD COLUMN defer_count       INT           NOT NULL DEFAULT 0 COMMENT '素材未转存而顺延的次数' AFTER published_at,
  ADD COLUMN prewarmed_at      DATETIME(3)   NULL COMMENT '到期前预热商品页的时间' AFTER defer_count,
  ADD KEY idx_grw_task_account_published (account_id, published_at);

ALTER TABLE grw_post_variant
  ADD COLUMN provider_code  VARCHAR(32)  NULL COMMENT '发出该变体的提供方' AFTER external_url,
  ADD COLUMN published_at   DATETIME(3)  NULL COMMENT '发出时间（UTC）' AFTER provider_code;

CREATE TABLE grw_account_link (
  account_id     BIGINT        NOT NULL COMMENT 'grw_account.id',
  provider_code  VARCHAR(32)   NOT NULL COMMENT '聚合发布服务（ayrshare / zernio）',
  account_ref    VARCHAR(128)  NOT NULL COMMENT '提供方侧账号引用（Zernio 账号 _id；Ayrshare 为平台名）',
  ext_handle     VARCHAR(64)   NULL COMMENT '提供方报告的账号名',
  status         VARCHAR(16)   NOT NULL COMMENT 'LINKED / NEEDS_REAUTH / UNLINKED',
  linked_at      DATETIME(3)   NULL,
  checked_at     DATETIME(3)   NULL COMMENT '最近一次与提供方同步',
  last_error     VARCHAR(255)  NULL,
  version        INT           NOT NULL DEFAULT 0,
  created_at     DATETIME(3)   NOT NULL,
  updated_at     DATETIME(3)   NOT NULL,
  PRIMARY KEY (account_id, provider_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '社媒账号在聚合发布服务上的授权引用（平台 SPI G3；不存令牌）';

CREATE TABLE grw_post_metrics (
  variant_id       BIGINT        NOT NULL,
  stat_date        DATE          NOT NULL COMMENT '拉取日（洛杉矶业务日）',
  provider_code    VARCHAR(32)   NOT NULL,
  impressions      BIGINT        NOT NULL DEFAULT 0,
  engagements      BIGINT        NOT NULL DEFAULT 0,
  clicks_platform  BIGINT        NOT NULL DEFAULT 0,
  saves            BIGINT        NOT NULL DEFAULT 0,
  pulled_at        DATETIME(3)   NOT NULL,
  PRIMARY KEY (variant_id, stat_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '帖子变体按天的平台指标（平台 SPI G3，累计值）';
