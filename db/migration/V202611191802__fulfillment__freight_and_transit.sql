-- 归属：fulfillment。迭代 2 切片 1 运费模板与预计送达（履约与物流“详细设计：表结构”freight_template / freight_template_rule /
-- transit_time / carrier_holiday；docs/design-changes/iteration-2.md #15、#45–#47）。
-- 运费模板只算基础运费；满额包邮与运费券在营销服务。delivery_by 区分平台配送模板与商家配送模板（变更 #15 已决定）。

CREATE TABLE freight_template (
  id           BIGINT       NOT NULL PRIMARY KEY,
  seller_id    BIGINT       NOT NULL,
  delivery_by  VARCHAR(16)  NOT NULL DEFAULT 'PLATFORM' COMMENT 'PLATFORM 平台配送运费模板 / SELLER 商家配送运费模板',
  name         VARCHAR(64)  NOT NULL,
  charge_mode  VARCHAR(16)  NOT NULL COMMENT 'FIXED / BY_WEIGHT / BY_QUANTITY',
  is_default   TINYINT      NOT NULL DEFAULT 0 COMMENT '同一卖家、同一配送方的默认模板（至多一个）',
  status       VARCHAR(16)  NOT NULL COMMENT 'ACTIVE / DISABLED',
  version      INT          NOT NULL DEFAULT 0,
  operator_id  BIGINT       NOT NULL DEFAULT 0 COMMENT '最后修改人（实现补充）',
  created_at   DATETIME(3)  NOT NULL,
  updated_at   DATETIME(3)  NOT NULL,
  KEY idx_seller (seller_id, status),
  KEY idx_seller_delivery (seller_id, delivery_by, is_default)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '运费模板（只算基础运费）';

CREATE TABLE freight_template_rule (
  id                BIGINT         NOT NULL PRIMARY KEY,
  template_id       BIGINT         NOT NULL,
  service_level     VARCHAR(32)    NOT NULL DEFAULT 'STANDARD' COMMENT 'STANDARD / EXPEDITED',
  region_type       VARCHAR(16)    NOT NULL COMMENT 'ALL / STATE',
  region_codes      JSON           NULL COMMENT '["AK","HI"]',
  undeliverable     TINYINT        NOT NULL DEFAULT 0 COMMENT '1 = 不配送该区域',
  first_unit        DECIMAL(10,2)  NOT NULL COMMENT '首重（oz）或首件',
  first_fee         DECIMAL(18,2)  NOT NULL,
  additional_unit   DECIMAL(10,2)  NOT NULL DEFAULT 0,
  additional_fee    DECIMAL(18,2)  NOT NULL DEFAULT 0,
  currency          CHAR(3)        NOT NULL DEFAULT 'USD',
  priority          INT            NOT NULL,
  KEY idx_template (template_id, priority)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '运费模板规则（按服务级别、区域）';

CREATE TABLE transit_time (
  service_level  VARCHAR(64)  NOT NULL,
  zone           TINYINT      NOT NULL,
  min_days       INT          NOT NULL,
  max_days       INT          NOT NULL,
  sample_count   INT          NOT NULL DEFAULT 0,
  source         VARCHAR(16)  NOT NULL COMMENT 'PUBLISHED / HISTORY',
  updated_at     DATETIME(3)  NOT NULL,
  PRIMARY KEY (service_level, zone)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '运输时效（承运服务 × 运费分区，工作日）';

CREATE TABLE carrier_holiday (
  holiday_date   DATE         NOT NULL,
  carrier_code   VARCHAR(32)  NOT NULL DEFAULT '*' COMMENT '* = 所有承运商',
  description    VARCHAR(64)  NOT NULL,
  PRIMARY KEY (holiday_date, carrier_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '承运商非工作日';

-- 冷启动时效：按承运商公布的服务时效整理（STANDARD ≈ USPS Ground Advantage / UPS Ground，EXPEDITED ≈ Priority Mail / 2nd Day），
-- 上线后由历史轨迹统计（source = HISTORY）覆盖；zone 9 为属地与未知分区
INSERT INTO transit_time (service_level, zone, min_days, max_days, sample_count, source, updated_at) VALUES
  ('STANDARD', 1, 2, 3, 0, 'PUBLISHED', UTC_TIMESTAMP(3)),
  ('STANDARD', 2, 2, 3, 0, 'PUBLISHED', UTC_TIMESTAMP(3)),
  ('STANDARD', 3, 2, 4, 0, 'PUBLISHED', UTC_TIMESTAMP(3)),
  ('STANDARD', 4, 3, 4, 0, 'PUBLISHED', UTC_TIMESTAMP(3)),
  ('STANDARD', 5, 3, 5, 0, 'PUBLISHED', UTC_TIMESTAMP(3)),
  ('STANDARD', 6, 4, 5, 0, 'PUBLISHED', UTC_TIMESTAMP(3)),
  ('STANDARD', 7, 4, 5, 0, 'PUBLISHED', UTC_TIMESTAMP(3)),
  ('STANDARD', 8, 4, 6, 0, 'PUBLISHED', UTC_TIMESTAMP(3)),
  ('STANDARD', 9, 5, 8, 0, 'PUBLISHED', UTC_TIMESTAMP(3)),
  ('EXPEDITED', 1, 1, 2, 0, 'PUBLISHED', UTC_TIMESTAMP(3)),
  ('EXPEDITED', 2, 1, 2, 0, 'PUBLISHED', UTC_TIMESTAMP(3)),
  ('EXPEDITED', 3, 1, 2, 0, 'PUBLISHED', UTC_TIMESTAMP(3)),
  ('EXPEDITED', 4, 1, 2, 0, 'PUBLISHED', UTC_TIMESTAMP(3)),
  ('EXPEDITED', 5, 2, 3, 0, 'PUBLISHED', UTC_TIMESTAMP(3)),
  ('EXPEDITED', 6, 2, 3, 0, 'PUBLISHED', UTC_TIMESTAMP(3)),
  ('EXPEDITED', 7, 2, 3, 0, 'PUBLISHED', UTC_TIMESTAMP(3)),
  ('EXPEDITED', 8, 2, 3, 0, 'PUBLISHED', UTC_TIMESTAMP(3)),
  ('EXPEDITED', 9, 2, 4, 0, 'PUBLISHED', UTC_TIMESTAMP(3));

-- 美国联邦假日（遇周末按观察日）；USPS 不投递
INSERT INTO carrier_holiday (holiday_date, carrier_code, description) VALUES
  ('2026-01-01', '*', 'New Year''s Day'),
  ('2026-01-19', '*', 'Martin Luther King Jr. Day'),
  ('2026-02-16', '*', 'Presidents'' Day'),
  ('2026-05-25', '*', 'Memorial Day'),
  ('2026-06-19', '*', 'Juneteenth'),
  ('2026-07-03', '*', 'Independence Day (observed)'),
  ('2026-09-07', '*', 'Labor Day'),
  ('2026-10-12', '*', 'Columbus Day'),
  ('2026-11-11', '*', 'Veterans Day'),
  ('2026-11-26', '*', 'Thanksgiving Day'),
  ('2026-12-25', '*', 'Christmas Day'),
  ('2027-01-01', '*', 'New Year''s Day'),
  ('2027-01-18', '*', 'Martin Luther King Jr. Day'),
  ('2027-02-15', '*', 'Presidents'' Day'),
  ('2027-05-31', '*', 'Memorial Day'),
  ('2027-06-18', '*', 'Juneteenth (observed)'),
  ('2027-07-05', '*', 'Independence Day (observed)'),
  ('2027-09-06', '*', 'Labor Day'),
  ('2027-10-11', '*', 'Columbus Day'),
  ('2027-11-11', '*', 'Veterans Day'),
  ('2027-11-25', '*', 'Thanksgiving Day'),
  ('2027-12-24', '*', 'Christmas Day (observed)');

-- 自营（seller 1）平台配送默认运费模板：按重量，首重 16 oz；金额为示例值，运营在“运费模板”页按成本调整（变更 #47，待用户确认）
INSERT INTO freight_template (id, seller_id, delivery_by, name, charge_mode, is_default, status, version, operator_id,
                              created_at, updated_at)
VALUES (1, 1, 'PLATFORM', 'Standard shipping', 'BY_WEIGHT', 1, 'ACTIVE', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO freight_template_rule (id, template_id, service_level, region_type, region_codes, undeliverable,
                                   first_unit, first_fee, additional_unit, additional_fee, currency, priority) VALUES
  (1, 1, 'STANDARD', 'STATE', JSON_ARRAY('AK', 'HI', 'PR'), 0, 16, 12.99, 16, 2.00, 'USD', 1),
  (2, 1, 'STANDARD', 'STATE', JSON_ARRAY('AA', 'AE', 'AP', 'GU', 'VI'), 1, 16, 0, 0, 0, 'USD', 2),
  (3, 1, 'STANDARD', 'ALL', NULL, 0, 16, 5.99, 16, 1.00, 'USD', 10),
  (4, 1, 'EXPEDITED', 'STATE', JSON_ARRAY('AK', 'HI', 'PR', 'AA', 'AE', 'AP', 'GU', 'VI'), 1, 16, 0, 0, 0, 'USD', 1),
  (5, 1, 'EXPEDITED', 'ALL', NULL, 0, 16, 14.99, 16, 2.00, 'USD', 10);
