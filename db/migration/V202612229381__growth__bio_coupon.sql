-- 归属：growth。平台 SPI 计划 G4（设计变更 platform-spi #754 起）：link-in-bio 条目、渠道券码、商品不可售暂停排期帖。只做前向兼容变更（加列、加表）。
--   grw_bio_entry：主页链接页（买家站 /bio）的条目，每条是追踪短链（ana_short_link）；AUTO = Instagram / TikTok 变体发布后自动置顶（variant_id 唯一），
--                  MANUAL = 运营手工添加；读时过滤过期与引用商品不可售的条目。
--   grw_channel_coupon：每个变体一个渠道专属公开券码（promotion 的 promo_code 没有渠道字段，渠道 / 帖子与码的对应由 growth 存）。
--   grw_post：pause_reason / paused_at（商品下架或无货时暂停排期帖）、resume_suggested_at（商品恢复可售后建议运营重新排期，不自动恢复）。
CREATE TABLE grw_bio_entry (
  id              BIGINT        NOT NULL COMMENT '雪花 id',
  account_id      BIGINT        NOT NULL COMMENT 'grw_account.id（bio 页按账号名展示）',
  position        INT           NOT NULL DEFAULT 100 COMMENT '排序（小在前；自动置顶为 0）',
  title           VARCHAR(120)  NOT NULL,
  image_asset_id  BIGINT        NULL COMMENT 'agt_asset.id（只展示已在公开前缀的图）',
  short_link_id   BIGINT        NOT NULL COMMENT 'ana_short_link.id',
  short_url       VARCHAR(255)  NOT NULL,
  product_id      BIGINT        NULL COMMENT '引用商品（不可售时条目隐藏）',
  variant_id      BIGINT        NULL COMMENT '自动置顶来源的变体',
  source          VARCHAR(8)    NOT NULL COMMENT 'AUTO / MANUAL',
  starts_at       DATETIME(3)   NOT NULL,
  ends_at         DATETIME(3)   NULL COMMENT '过期自动下线（空 = 不过期）',
  status          VARCHAR(16)   NOT NULL COMMENT 'ACTIVE / HIDDEN',
  created_by      BIGINT        NOT NULL,
  version         INT           NOT NULL DEFAULT 0,
  created_at      DATETIME(3)   NOT NULL,
  updated_at      DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_grw_bio_variant (variant_id),
  KEY idx_grw_bio_account (account_id, status, position)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'link-in-bio 条目（平台 SPI G4）';

CREATE TABLE grw_channel_coupon (
  id           BIGINT        NOT NULL COMMENT '雪花 id',
  variant_id   BIGINT        NOT NULL,
  post_id      BIGINT        NOT NULL,
  campaign_id  BIGINT        NULL,
  template_id  BIGINT        NOT NULL COMMENT 'coupon_template.id（发码分发、每人限 1）',
  code_id      BIGINT        NULL COMMENT 'promo_code.id（报表取兑换与使用次数）',
  code         VARCHAR(32)   NOT NULL,
  batch_no     VARCHAR(32)   NOT NULL COMMENT 'promotion 的发码幂等键 grw-<变体 id 的 base36>',
  created_by   BIGINT        NOT NULL,
  created_at   DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_grw_coupon_variant (variant_id),
  KEY idx_grw_coupon_post (post_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '帖子变体的渠道专属券码（平台 SPI G4）';

ALTER TABLE grw_post
  ADD COLUMN pause_reason         VARCHAR(64)  NULL COMMENT '暂停原因（OFFER_OFF_SHELF:<商品 id> / OUT_OF_STOCK:<商品 id> 等）' AFTER review_note,
  ADD COLUMN paused_at            DATETIME(3)  NULL AFTER pause_reason,
  ADD COLUMN resume_suggested_at  DATETIME(3)  NULL COMMENT '引用商品已恢复可售、建议重新排期的时间' AFTER paused_at;
