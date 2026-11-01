-- 归属：product（商家商品 offer、店铺保修条款、已授权品牌清单、写接口幂等记录）。规格：03-商品（产品库与商家商品）“表结构”。
-- offer_service（迭代 6 送装）、offer_shelf_schedule（定时上下架）、recall_case（迭代 5）按计划不在本迭代建表。
-- tags / ext_attrs 预留，一期不写；cap_flags 默认 0（模型扩展与打标）。
CREATE TABLE warranty_terms (
  id            BIGINT       NOT NULL PRIMARY KEY,
  seller_id     BIGINT       NOT NULL,
  name          VARCHAR(128) NOT NULL,
  duration_days INT          NOT NULL,
  coverage      TEXT         NOT NULL COMMENT '保修范围与排除项全文（Magnuson-Moss 售前公示）',
  version       INT          NOT NULL DEFAULT 1,
  status        VARCHAR(32)  NOT NULL COMMENT 'ACTIVE / DISABLED',
  created_at    DATETIME(3)  NOT NULL,
  updated_at    DATETIME(3)  NOT NULL,
  KEY idx_seller (seller_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '店铺保修条款';

CREATE TABLE offer (
  id                    BIGINT       NOT NULL PRIMARY KEY,
  seller_id             BIGINT       NOT NULL,
  shop_id               BIGINT       NOT NULL,
  product_id            BIGINT       NULL COMMENT '待审核新产品的 DRAFT offer 可为空，审核通过时回填',
  family_id             BIGINT       NULL,
  seller_sku            VARCHAR(64)  NOT NULL,
  item_condition        VARCHAR(32)  NOT NULL DEFAULT 'NEW',
  sale_mode             VARCHAR(32)  NOT NULL,
  pricing_unit_mode     VARCHAR(16)  NOT NULL DEFAULT 'UNIT',
  measure_unit          VARCHAR(8)   NOT NULL DEFAULT 'EA',
  fulfillment_type      VARCHAR(32)  NOT NULL,
  fulfillment_config    JSON         NULL,
  delivery_modes        JSON         NULL COMMENT '仅实物：["PLATFORM","SELLER"]，为空按商家默认',
  freight_template_id   BIGINT       NULL,
  handling_days         INT          NULL,
  warranty_terms_id     BIGINT       NULL,
  return_policy         JSON         NOT NULL,
  gift_only             TINYINT      NOT NULL DEFAULT 0,
  title_suffix          VARCHAR(128) NULL,
  status                VARCHAR(32)  NOT NULL COMMENT 'DRAFT / ON_SHELF / OFF_SHELF / BANNED',
  ban_reason            VARCHAR(255) NULL,
  submission_id         BIGINT       NULL,
  publish_intent        TINYINT      NOT NULL DEFAULT 0,
  content_review_status VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / APPROVED / REJECTED',
  content_review_note   VARCHAR(512) NULL,
  tags                  JSON         NULL,
  ext_attrs             JSON         NULL,
  cap_flags             BIGINT       NOT NULL DEFAULT 0,
  created_via           VARCHAR(32)  NOT NULL COMMENT 'FORM / AGENT / IMPORT / OPEN_API',
  on_shelf_at           DATETIME(3)  NULL,
  version               INT          NOT NULL DEFAULT 0,
  created_at            DATETIME(3)  NOT NULL,
  updated_at            DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_seller_sku (seller_id, seller_sku),
  UNIQUE KEY uk_seller_product_cond (seller_id, product_id, item_condition),
  KEY idx_product_status (product_id, status),
  KEY idx_seller_status (seller_id, status, updated_at),
  KEY idx_submission (submission_id),
  CONSTRAINT chk_offer_product CHECK (product_id IS NOT NULL OR (status = 'DRAFT' AND submission_id IS NOT NULL))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '商家商品';

CREATE TABLE brand_authorization (
  id          BIGINT      NOT NULL PRIMARY KEY,
  seller_id   BIGINT      NOT NULL,
  brand_id    BIGINT      NOT NULL,
  auth_type   VARCHAR(32) NOT NULL COMMENT 'BRAND_OWNER / AUTHORIZED_DEALER / INVOICE（设计为 VARCHAR(16)，放不下 AUTHORIZED_DEALER，改为 32）',
  evidence    JSON        NOT NULL COMMENT '授权书、进货发票等文件 key',
  valid_to    DATE        NULL,
  status      VARCHAR(16) NOT NULL COMMENT 'PENDING / ACTIVE / EXPIRED / REVOKED；到期按读时判定',
  reviewer_id BIGINT      NULL,
  review_note VARCHAR(512) NULL,
  version     INT         NOT NULL DEFAULT 0,
  created_at  DATETIME(3) NOT NULL,
  updated_at  DATETIME(3) NOT NULL,
  UNIQUE KEY uk_seller_brand (seller_id, brand_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '已授权品牌清单（快速通道）';

CREATE TABLE product_request_log (
  request_id  VARCHAR(64) NOT NULL,
  operation   VARCHAR(32) NOT NULL COMMENT 'SAVE_PRODUCT / SAVE_OFFER / SUBMIT_PRODUCT / SUGGEST_EDIT',
  result_id   BIGINT      NOT NULL,
  created_at  DATETIME(3) NOT NULL,
  PRIMARY KEY (operation, request_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '商品写接口幂等记录（requestId），与业务同事务';
