-- 归属：product（产品库：款、产品、规格属性、媒体、图文、版本快照、商家提交）。规格：03-商品（产品库与商家商品）“表结构”。
-- tags / ext_attrs 为“模型扩展与打标”预留字段，一期不写入。
CREATE TABLE product_family (
  id               BIGINT       NOT NULL PRIMARY KEY,
  category_id      BIGINT       NOT NULL,
  brand_id         BIGINT       NULL,
  name             VARCHAR(255) NOT NULL,
  model_series     VARCHAR(128) NULL,
  slug             VARCHAR(160) NOT NULL COMMENT 'URL 片段；详情页 canonical 指向款页',
  variant_attr_ids JSON         NOT NULL COMMENT '变体维度属性 id 列表',
  common_attrs     JSON         NULL COMMENT '款级共同属性 [{attrId,valueIds,text,number}]',
  status           VARCHAR(32)  NOT NULL COMMENT 'DRAFT / ACTIVE / RETIRED',
  version          INT          NOT NULL DEFAULT 0,
  created_at       DATETIME(3)  NOT NULL,
  updated_at       DATETIME(3)  NOT NULL,
  KEY idx_category (category_id, status),
  KEY idx_brand (brand_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '款';

CREATE TABLE product (
  id               BIGINT        NOT NULL PRIMARY KEY,
  family_id        BIGINT        NOT NULL,
  category_id      BIGINT        NOT NULL COMMENT '冗余自款',
  product_type     VARCHAR(32)   NOT NULL COMMENT 'GOODS / SERVICE / VIRTUAL',
  gtin             VARCHAR(14)   NULL COMMENT 'UPC/EAN 规范化为 14 位；服务、自有品牌可为空',
  brand_id         BIGINT        NULL,
  model_number     VARCHAR(128)  NULL COMMENT '制造商型号 MPN',
  title            VARCHAR(255)  NOT NULL,
  variant_attrs    JSON          NULL COMMENT '[{attrId,valueId,value}]',
  variant_key      VARCHAR(255)  NOT NULL COMMENT '规范化的变体组合键',
  main_image       VARCHAR(512)  NULL,
  tax_code         VARCHAR(32)   NULL,
  weight_lb        DECIMAL(10,3) NULL COMMENT '标准毛重（磅）',
  package_dims     JSON          NULL COMMENT '长宽高（英寸）',
  service_spec     JSON          NULL COMMENT '仅 SERVICE',
  compliance       JSON          NULL,
  slug             VARCHAR(160)  NOT NULL,
  bullet_points    JSON          NULL,
  in_the_box       JSON          NULL,
  net_content      DECIMAL(12,3) NULL,
  net_content_unit VARCHAR(16)   NULL,
  unit_count       INT           NULL,
  is_bundle        TINYINT       NOT NULL DEFAULT 0,
  bundle_contents  JSON          NULL,
  ship_restriction JSON          NULL COMMENT '覆盖类目默认',
  tags             JSON          NULL COMMENT '预留：生效标签物化，一期不写',
  ext_attrs        JSON          NULL COMMENT '预留：买家可选扩展属性，一期不写',
  status           VARCHAR(32)   NOT NULL COMMENT 'DRAFT / ACTIVE / RETIRED / BLOCKED',
  status_reason    VARCHAR(255)  NULL COMMENT '停产或封禁原因',
  data_source      VARCHAR(32)   NOT NULL COMMENT 'BRAND / PLATFORM / SELLER',
  version          INT           NOT NULL DEFAULT 0,
  created_at       DATETIME(3)   NOT NULL,
  updated_at       DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_gtin (gtin),
  UNIQUE KEY uk_family_variant (family_id, variant_key),
  KEY idx_brand_model (brand_id, model_number),
  KEY idx_type_status (product_type, status),
  KEY idx_family (family_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '标准产品（变体）';

CREATE TABLE product_attribute_value (
  id           BIGINT        NOT NULL PRIMARY KEY,
  product_id   BIGINT        NOT NULL,
  attribute_id BIGINT        NOT NULL,
  value_id     BIGINT        NULL,
  text_value   VARCHAR(255)  NULL,
  num_value    DECIMAL(18,3) NULL,
  source       VARCHAR(32)   NOT NULL COMMENT 'BRAND / PLATFORM / SELLER',
  KEY idx_product (product_id, attribute_id),
  KEY idx_attr_num (attribute_id, num_value)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '产品规格属性';

CREATE TABLE product_media (
  id          BIGINT       NOT NULL PRIMARY KEY,
  product_id  BIGINT       NULL COMMENT '挂在产品或款上，二选一',
  family_id   BIGINT       NULL,
  media_type  VARCHAR(16)  NOT NULL COMMENT 'IMAGE / VIDEO / MANUAL_PDF',
  url         VARCHAR(512) NOT NULL,
  alt_text    VARCHAR(255) NULL,
  sort        INT          NOT NULL DEFAULT 0,
  created_at  DATETIME(3)  NOT NULL,
  KEY idx_product (product_id, sort),
  KEY idx_family (family_id, sort)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '产品媒体';

CREATE TABLE product_detail (
  product_id BIGINT      NOT NULL PRIMARY KEY,
  content    MEDIUMTEXT  NOT NULL COMMENT '标准图文（已净化的 HTML）',
  updated_at DATETIME(3) NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '产品图文详情';

CREATE TABLE product_version (
  id          BIGINT      NOT NULL PRIMARY KEY,
  product_id  BIGINT      NOT NULL,
  version     INT         NOT NULL,
  content     JSON        NOT NULL,
  operator_id BIGINT      NOT NULL,
  created_at  DATETIME(3) NOT NULL,
  UNIQUE KEY uk_product_version (product_id, version)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '产品变更快照（只追加）';

CREATE TABLE product_submission (
  id                    BIGINT       NOT NULL PRIMARY KEY,
  seller_id             BIGINT       NOT NULL,
  submission_type       VARCHAR(32)  NOT NULL COMMENT 'NEW_PRODUCT / EDIT_SUGGESTION',
  target_product_id     BIGINT       NULL COMMENT '修改建议时指向的产品',
  payload               JSON         NOT NULL COMMENT '款与变体草稿或字段修改',
  evidence              JSON         NULL,
  listing_task_id       BIGINT       NULL,
  listing_submission_no VARCHAR(32)  NULL,
  status                VARCHAR(32)  NOT NULL COMMENT 'PENDING / APPROVED / REJECTED / WITHDRAWN',
  reviewer_id           BIGINT       NULL,
  review_note           VARCHAR(512) NULL,
  result_product_id     BIGINT       NULL,
  version               INT          NOT NULL DEFAULT 0,
  created_at            DATETIME(3)  NOT NULL,
  updated_at            DATETIME(3)  NOT NULL,
  KEY idx_status (status, created_at),
  KEY idx_seller (seller_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '商家提交的新产品或修改建议';
