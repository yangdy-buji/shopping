-- 归属：agent（平台 SPI 计划 G1b，设计变更 platform-spi #730–#739）。外部图片转存队列：素材库登记了外部地址、还没有自有对象的图片，
-- 由 worker 任务 agent.asset-rehost 经 product ImageIngestApi（SSRF 防护）抓取并转存到公开前缀 assets/，回填 agt_asset 的 s3_key、sha256、宽高。
--   agt_asset_rehost：一张待转存素材一行（asset_id 主键）。status PENDING / DONE / FAILED；attempts 已尝试次数；next_at 下次可处理时间
--     （认领时推后作租约，进程中断后到点重来）；failure 原因码（product ImageIngestApi.Failure）；duplicate_of 内容 sha256 与更早的素材相同时指向那一行
--     （两行各自保留来源与授权，共用同一对象）。version 用于认领与回写的条件更新。
--   回填：已登记、有外部地址、没有对象 key 的图片全部入队（G1 时期登记的供应商图片）。
--   agt_asset 加 sha256 索引（按内容找更早的同图素材）。
-- 时间一律 UTC DATETIME(3)。
CREATE TABLE agt_asset_rehost (
  asset_id      BIGINT        NOT NULL,
  status        VARCHAR(16)   NOT NULL COMMENT 'PENDING / DONE / FAILED',
  attempts      INT           NOT NULL DEFAULT 0,
  next_at       DATETIME(3)   NOT NULL COMMENT '下次可处理时间（认领时推后作租约）',
  failure       VARCHAR(32)   NULL COMMENT '最近一次失败的原因码（BLOCKED_ADDRESS / HTTP_ERROR / ...）',
  duplicate_of  BIGINT        NULL COMMENT '同内容的更早素材 id',
  version       INT           NOT NULL DEFAULT 0,
  created_at    DATETIME(3)   NOT NULL,
  updated_at    DATETIME(3)   NOT NULL,
  PRIMARY KEY (asset_id),
  KEY idx_due (status, next_at),
  KEY idx_duplicate (duplicate_of)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '素材外部图片转存队列';

ALTER TABLE agt_asset ADD KEY idx_sha256 (sha256);

INSERT INTO agt_asset_rehost (asset_id, status, attempts, next_at, version, created_at, updated_at)
SELECT id, 'PENDING', 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
FROM agt_asset
WHERE type = 'IMAGE' AND source_url IS NOT NULL AND s3_key IS NULL;
