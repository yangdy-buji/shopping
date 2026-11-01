-- 归属：product（商品：后台类目、属性与类目模板、品牌、前台类目）。规格：03-商品（产品库与商家商品）“表结构”。
CREATE TABLE category (
  id                    BIGINT       NOT NULL PRIMARY KEY,
  parent_id             BIGINT       NOT NULL DEFAULT 0,
  level                 TINYINT      NOT NULL COMMENT '1~3',
  path                  VARCHAR(255) NOT NULL COMMENT '/1/12/123/',
  name                  VARCHAR(128) NOT NULL,
  is_leaf               TINYINT      NOT NULL DEFAULT 0,
  sort                  INT          NOT NULL DEFAULT 0,
  status                VARCHAR(32)  NOT NULL COMMENT 'ENABLED / DISABLED',
  tax_code              VARCHAR(32)  NULL COMMENT '默认税码，产品可覆盖',
  default_return_policy JSON         NULL COMMENT 'offer 的默认退货政策',
  default_handling_days INT          NULL,
  compliance_flags      JSON         NULL COMMENT '["PROP65","HAZMAT","CHILDREN"]',
  ship_restriction      JSON         NULL COMMENT '类目默认配送限制，产品可覆盖',
  restricted_type       VARCHAR(16)  NULL COMMENT 'AGE / FOOD / PERISHABLE；一期这些类目拒绝发品',
  deleted               TINYINT      NOT NULL DEFAULT 0,
  version               INT          NOT NULL DEFAULT 0,
  created_at            DATETIME(3)  NOT NULL,
  updated_at            DATETIME(3)  NOT NULL,
  KEY idx_parent (parent_id, sort)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '后台类目';

CREATE TABLE attribute (
  id          BIGINT       NOT NULL PRIMARY KEY,
  code        VARCHAR(64)  NOT NULL COMMENT '稳定编码，发品规范（listing-md）中引用，不暴露 id',
  name        VARCHAR(128) NOT NULL,
  type        VARCHAR(32)  NOT NULL COMMENT 'KEY 关键 / VARIANT 变体维度 / NORMAL 普通',
  input_type  VARCHAR(32)  NOT NULL COMMENT 'SINGLE / MULTI / TEXT / NUMBER',
  unit        VARCHAR(32)  NULL COMMENT '如 BTU、GB',
  deleted     TINYINT      NOT NULL DEFAULT 0,
  created_at  DATETIME(3)  NOT NULL,
  updated_at  DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_code (code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '属性';

CREATE TABLE attribute_value (
  id           BIGINT       NOT NULL PRIMARY KEY,
  attribute_id BIGINT       NOT NULL,
  `value`      VARCHAR(255) NOT NULL,
  sort         INT          NOT NULL DEFAULT 0,
  deleted      TINYINT      NOT NULL DEFAULT 0,
  created_at   DATETIME(3)  NOT NULL,
  updated_at   DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_attr_value (attribute_id, `value`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '属性可选值';

CREATE TABLE category_attribute (
  id           BIGINT      NOT NULL PRIMARY KEY,
  category_id  BIGINT      NOT NULL COMMENT '只能是叶子类目',
  attribute_id BIGINT      NOT NULL,
  required     TINYINT     NOT NULL DEFAULT 0,
  searchable   TINYINT     NOT NULL DEFAULT 0 COMMENT '进入搜索筛选聚合',
  sort         INT         NOT NULL DEFAULT 0,
  created_at   DATETIME(3) NOT NULL,
  updated_at   DATETIME(3) NOT NULL,
  UNIQUE KEY uk_cat_attr (category_id, attribute_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '类目属性模板';

CREATE TABLE brand (
  id         BIGINT       NOT NULL PRIMARY KEY,
  name       VARCHAR(128) NOT NULL,
  logo       VARCHAR(512) NULL,
  status     VARCHAR(32)  NOT NULL COMMENT 'ENABLED / DISABLED',
  deleted    TINYINT      NOT NULL DEFAULT 0,
  created_at DATETIME(3)  NOT NULL,
  updated_at DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_name (name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '品牌';

CREATE TABLE frontend_category (
  id         BIGINT       NOT NULL PRIMARY KEY,
  parent_id  BIGINT       NOT NULL DEFAULT 0,
  name       VARCHAR(128) NOT NULL,
  icon       VARCHAR(512) NULL,
  sort       INT          NOT NULL DEFAULT 0,
  status     VARCHAR(32)  NOT NULL COMMENT 'ENABLED / DISABLED',
  created_at DATETIME(3)  NOT NULL,
  updated_at DATETIME(3)  NOT NULL,
  KEY idx_parent (parent_id, sort)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '前台类目（买家导航）';

CREATE TABLE frontend_category_rel (
  frontend_category_id BIGINT NOT NULL,
  category_id          BIGINT NOT NULL COMMENT '后台叶子类目',
  PRIMARY KEY (frontend_category_id, category_id),
  KEY idx_category (category_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '前台类目绑定的后台叶子类目';
