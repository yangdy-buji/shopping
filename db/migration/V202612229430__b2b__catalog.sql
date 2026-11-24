-- 归属：b2b。B2B 贸易站步 1（设计 22-B2B 贸易站 §4.1–4.2）：对外展示的类目、商品展示内容（款级）、知识库与站点快照发布。
--   b2b_category：展示类目（slug 对外稳定），与商品域前台类目多对多（b2b_category_rel）。
--   b2b_listing：一款一条展示内容（family_id → product 域的款），content 为双语 JSON（ListingContent）；不存价格、库存、供应商与货源链接。
--   b2b_listing_product：展示内容引用的产品（SKU）；b2b_listing_media：展示图（object_key 在站点存储前缀下）；b2b_redirect：旧路径跳转。
--   b2b_kb_article / b2b_kb_version：知识库文章与版本（步 2、3 使用）。
--   b2b_publish_run：每次站点快照发布一行（catalog_version 唯一）；b2b_publish_request：单行（id=1）去抖标记，下一次发布要不要排队。
-- id 为雪花 id（应用生成，不用自增）。时间一律 UTC DATETIME(3)；双语字段统一 JSON {"en":..,"zh":..}，必填的用 JSON NOT NULL，
-- 可选的（cover_alt、reviewed_by、published_at 等）允许 NULL。乐观锁列 version，条件更新影响 0 行即冲突。
CREATE TABLE b2b_category (
  id          BIGINT        NOT NULL COMMENT '雪花 id',
  slug        VARCHAR(64)   NOT NULL COMMENT '对外路径片段，唯一',
  name        JSON          NOT NULL COMMENT '双语名称 {en, zh}',
  intro       JSON          NOT NULL COMMENT '双语简介 {en, zh}',
  cover_key   VARCHAR(255)  NULL COMMENT '封面图对象键；未设置为 NULL',
  cover_alt   JSON          NULL COMMENT '封面图双语替代文本；有封面时必填（应用校验）',
  sort        INT           NOT NULL DEFAULT 0,
  enabled     TINYINT       NOT NULL DEFAULT 1,
  version     INT           NOT NULL DEFAULT 0,
  created_by  BIGINT        NOT NULL DEFAULT 0,
  updated_by  BIGINT        NOT NULL DEFAULT 0,
  created_at  DATETIME(3)   NOT NULL,
  updated_at  DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_b2b_category_slug (slug)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 展示类目';

CREATE TABLE b2b_category_rel (
  b2b_category_id  BIGINT       NOT NULL,
  category_id      BIGINT       NOT NULL COMMENT 'product 域前台类目 id（不建外键）',
  created_at       DATETIME(3)  NOT NULL,
  PRIMARY KEY (b2b_category_id, category_id),
  KEY idx_b2b_category_rel_cat (category_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 展示类目与前台类目的对应';

CREATE TABLE b2b_listing (
  id                  BIGINT        NOT NULL COMMENT '雪花 id',
  family_id           BIGINT        NOT NULL COMMENT 'product 域的款 id（不建外键）',
  ref_no              VARCHAR(32)   NOT NULL COMMENT '对外参考编号，唯一',
  slug                VARCHAR(96)   NOT NULL COMMENT '对外路径片段，唯一；首次发布后锁定',
  category_id         BIGINT        NOT NULL COMMENT 'b2b_category.id（不建外键）',
  sort                INT           NOT NULL DEFAULT 0,
  content             JSON          NOT NULL COMMENT '双语展示内容 ListingContent；不含价格、库存、供应商、货源链接',
  status              VARCHAR(16)   NOT NULL COMMENT 'DRAFT / PUBLISHED / UNPUBLISHED',
  first_published_at  DATETIME(3)   NULL COMMENT '首次发布时间；NULL = 从未发布，slug 可改',
  unpublish_reason    VARCHAR(64)   NULL COMMENT '下架原因码；上架中为 NULL',
  version             INT           NOT NULL DEFAULT 0,
  created_by          BIGINT        NOT NULL DEFAULT 0,
  updated_by          BIGINT        NOT NULL DEFAULT 0,
  created_at          DATETIME(3)   NOT NULL,
  updated_at          DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_b2b_listing_ref (ref_no),
  UNIQUE KEY uk_b2b_listing_slug (slug),
  KEY idx_b2b_listing_cat (category_id, status),
  KEY idx_b2b_listing_family (family_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 商品展示内容（款级）';

CREATE TABLE b2b_listing_product (
  listing_id  BIGINT       NOT NULL,
  product_id  BIGINT       NOT NULL COMMENT 'product 域的产品 id（不建外键）',
  created_at  DATETIME(3)  NOT NULL,
  PRIMARY KEY (listing_id, product_id),
  KEY idx_b2b_listing_product_pid (product_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 展示内容引用的产品';

CREATE TABLE b2b_listing_media (
  id          BIGINT        NOT NULL COMMENT '雪花 id',
  listing_id  BIGINT        NOT NULL,
  sort        INT           NOT NULL,
  object_key  VARCHAR(255)  NOT NULL COMMENT '图片对象键（站点存储前缀下）',
  alt         JSON          NOT NULL COMMENT '双语替代文本 {en, zh}',
  created_at  DATETIME(3)   NOT NULL,
  updated_at  DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_b2b_listing_media (listing_id, sort)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 展示图';

CREATE TABLE b2b_redirect (
  id          BIGINT        NOT NULL COMMENT '雪花 id',
  from_path   VARCHAR(255)  NOT NULL,
  to_path     VARCHAR(255)  NOT NULL,
  created_at  DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_b2b_redirect_from (from_path)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 站点旧路径跳转';

CREATE TABLE b2b_kb_article (
  id                    BIGINT       NOT NULL COMMENT '雪花 id',
  code                  VARCHAR(64)  NOT NULL COMMENT '文章编码，唯一',
  category              VARCHAR(24)  NOT NULL COMMENT '知识库分类',
  sort                  INT          NOT NULL DEFAULT 0,
  enabled               TINYINT      NOT NULL DEFAULT 1,
  published_version_id  BIGINT       NULL COMMENT '当前对外版本 b2b_kb_version.id；NULL = 从未发布',
  owner_id              BIGINT       NOT NULL COMMENT '负责人（后台员工 id）',
  version               INT          NOT NULL DEFAULT 0,
  created_by            BIGINT       NOT NULL DEFAULT 0,
  updated_by            BIGINT       NOT NULL DEFAULT 0,
  created_at            DATETIME(3)  NOT NULL,
  updated_at            DATETIME(3)  NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_b2b_kb_article_code (code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 知识库文章';

CREATE TABLE b2b_kb_version (
  id            BIGINT       NOT NULL COMMENT '雪花 id',
  article_id    BIGINT       NOT NULL,
  version_no    INT          NOT NULL,
  title         JSON         NOT NULL COMMENT '双语标题 {en, zh}',
  body          JSON         NOT NULL COMMENT '双语正文 {en, zh}',
  status        VARCHAR(16)  NOT NULL COMMENT 'DRAFT / PUBLISHED',
  reviewed_by   BIGINT       NULL COMMENT '审核人；草稿为 NULL',
  published_at  DATETIME(3)  NULL COMMENT '发布时间；草稿为 NULL',
  created_by    BIGINT       NOT NULL DEFAULT 0,
  updated_by    BIGINT       NOT NULL DEFAULT 0,
  created_at    DATETIME(3)  NOT NULL,
  updated_at    DATETIME(3)  NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_b2b_kb_version (article_id, version_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 知识库文章版本';

CREATE TABLE b2b_publish_run (
  id               BIGINT        NOT NULL COMMENT '雪花 id',
  catalog_version  VARCHAR(40)   NOT NULL COMMENT '快照版本号，唯一',
  content_sha256   CHAR(64)      NULL COMMENT '快照内容摘要；构建完成前为 NULL',
  status           VARCHAR(16)   NOT NULL COMMENT 'REQUESTED / BUILDING / LIVE / FAILED / SUPERSEDED',
  trigger_type     VARCHAR(16)   NOT NULL COMMENT 'MANUAL / AUTO / ROLLBACK',
  trigger_by       BIGINT        NULL COMMENT '触发人（后台员工 id）；自动触发为 NULL',
  reason           VARCHAR(255)  NULL COMMENT '触发说明（回滚必填，应用校验）',
  requested_at     DATETIME(3)   NOT NULL,
  building_at      DATETIME(3)   NULL,
  live_at          DATETIME(3)   NULL,
  fail_reason      VARCHAR(255)  NULL,
  version          INT           NOT NULL DEFAULT 0,
  created_at       DATETIME(3)   NOT NULL,
  updated_at       DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_b2b_publish_run_ver (catalog_version),
  KEY idx_b2b_publish_run_status (status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 站点快照发布记录';

CREATE TABLE b2b_publish_request (
  id            BIGINT       NOT NULL COMMENT '固定 1（单行）',
  dirty         TINYINT      NOT NULL DEFAULT 0 COMMENT '1 = 内容有变更、等待去抖后自动发布',
  dirty_since   DATETIME(3)  NULL COMMENT '最早一次变更时间；dirty = 0 时为 NULL',
  requested_by  BIGINT       NULL COMMENT '最近一次变更的人；系统触发为 NULL',
  updated_at    DATETIME(3)  NOT NULL,
  PRIMARY KEY (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'B2B 站点发布去抖标记（单行）';

INSERT INTO b2b_publish_request (id, dirty, dirty_since, requested_by, updated_at) VALUES (1, 0, NULL, NULL, UTC_TIMESTAMP(3));
