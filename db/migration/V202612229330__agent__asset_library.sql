-- 归属：agent（平台 SPI 计划 G1，设计变更 platform-spi #700–#719）。引流页「模块与数据表」agt_asset（公共素材库，归 shop-agent）；评审页 A8。
--   agt_asset：一张素材一行。去重键 dedup_hash = 内容 SHA-256（已知时），否则外部地址的 SHA-256（"url:" 前缀）或对象 key 的 SHA-256；
--              重复登记返回原行、不改授权。license_scope 为授权范围 JSON 数组（SITE / SOCIAL_ORGANIC / SOCIAL_PAID / FEED）；
--              供应商图片缺省只许站内（sys_config agent.asset.supplier-default-license，待定 G1-2）。s3_key 为自有存储对象（外部图转存，G1 未做，见 #707）。
--   agt_asset_usage：素材被谁引用（ref_type POST_VARIANT / LISTING，ref_id），usage_scope 为引用时校验的用途；撤销或收窄授权时据此列出受影响的引用。
-- 时间一律 UTC DATETIME(3)。
CREATE TABLE agt_asset (
  id                  BIGINT         NOT NULL,
  type                VARCHAR(16)    NOT NULL COMMENT 'IMAGE / VIDEO',
  source_url          VARCHAR(2048)  NULL COMMENT '外部原图地址（尚未转存）',
  s3_key              VARCHAR(512)   NULL COMMENT '自有存储对象 key',
  dedup_hash          CHAR(64)       NOT NULL COMMENT '去重键（内容或地址的 SHA-256）',
  sha256              CHAR(64)       NULL COMMENT '内容 SHA-256（已知时）',
  width               INT            NULL,
  height              INT            NULL,
  source              VARCHAR(64)    NOT NULL COMMENT 'SUPPLIER:<id> / OWN / UGC:<reviewId> / PARTNER',
  source_ref          VARCHAR(64)    NULL COMMENT '来源侧单据（供应商图片为货源商品 id）',
  license_scope       JSON           NOT NULL COMMENT '授权范围 ["SITE", "SOCIAL_ORGANIC", "SOCIAL_PAID", "FEED"] 的子集',
  license_note        VARCHAR(512)   NULL COMMENT '授权依据（协议、邮件、确认人）',
  license_expires_at  DATETIME(3)    NULL,
  product_id          BIGINT         NULL,
  status              VARCHAR(16)    NOT NULL COMMENT 'ACTIVE / REVOKED',
  version             INT            NOT NULL DEFAULT 0,
  created_by          BIGINT         NOT NULL,
  updated_by          BIGINT         NOT NULL,
  created_at          DATETIME(3)    NOT NULL,
  updated_at          DATETIME(3)    NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_dedup (dedup_hash),
  KEY idx_source (source, created_at),
  KEY idx_product (product_id),
  KEY idx_status_created (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '公共素材库（来源与授权范围）';

CREATE TABLE agt_asset_usage (
  id           BIGINT        NOT NULL,
  asset_id     BIGINT        NOT NULL,
  ref_type     VARCHAR(32)   NOT NULL COMMENT 'POST_VARIANT / LISTING',
  ref_id       VARCHAR(64)   NOT NULL,
  usage_scope  VARCHAR(32)   NOT NULL COMMENT '引用时校验的用途（LicenseScope）',
  created_at   DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_asset_ref (asset_id, ref_type, ref_id),
  KEY idx_ref (ref_type, ref_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '素材引用（撤销授权时找受影响的帖子变体）';
