-- 归属：inventory（库存与仓储“详细设计：表结构与接口”）。一期单仓：选仓规则链、服务区域、服务能力、承运商、运费分区等表按设计建好，
-- 逻辑只走“只有一个候选仓”（默认仓）；多仓与选仓规则链随迭代 2 多仓拆单启用。

-- 仓库主数据
CREATE TABLE warehouse (
  id              BIGINT        NOT NULL PRIMARY KEY,
  seller_id       BIGINT        NOT NULL COMMENT '一期自营 = 1',
  code            VARCHAR(32)   NOT NULL COMMENT '如 OAK1',
  name            VARCHAR(128)  NOT NULL,
  type            VARCHAR(32)   NOT NULL COMMENT 'SELF_OPERATED / THIRD_PARTY / SELLER_SITE',
  operator_type   VARCHAR(16)   NOT NULL DEFAULT 'PLATFORM' COMMENT 'PLATFORM 平台运营 / SELLER 商家自管（声明库存）',
  country         CHAR(2)       NOT NULL DEFAULT 'US',
  state           CHAR(2)       NOT NULL,
  city            VARCHAR(64)   NOT NULL,
  postal_code     VARCHAR(10)   NOT NULL,
  address_line1   VARCHAR(255)  NOT NULL,
  address_line2   VARCHAR(255)  NULL,
  contact_phone   VARCHAR(32)   NULL,
  timezone        VARCHAR(64)   NOT NULL COMMENT '如 America/Los_Angeles',
  cutoff_time     TIME          NOT NULL COMMENT '仓库当地时间的当日截单时间',
  handling_days   INT           NOT NULL DEFAULT 1 COMMENT '备货天数（工作日）',
  capabilities    JSON          NOT NULL COMMENT '["FOOD","HAZMAT","OVERSIZE"]',
  priority        INT           NOT NULL DEFAULT 100 COMMENT '越小越优先，选仓平手时使用',
  is_default      TINYINT       NOT NULL DEFAULT 0 COMMENT '同一商家、同一 operator_type 下的默认仓；新 offer 在此建 0 库存行',
  status          VARCHAR(32)   NOT NULL COMMENT 'ACTIVE / SUSPENDED / CLOSED',
  version         INT           NOT NULL DEFAULT 0,
  deleted         TINYINT       NOT NULL DEFAULT 0,
  created_at      DATETIME(3)   NOT NULL,
  updated_at      DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_seller_code (seller_id, code),
  KEY idx_seller_status (seller_id, status),
  KEY idx_seller_operator (seller_id, operator_type, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '仓库';

CREATE TABLE warehouse_service_area (
  id              BIGINT        NOT NULL PRIMARY KEY,
  warehouse_id    BIGINT        NOT NULL,
  area_type       VARCHAR(16)   NOT NULL COMMENT 'STATE / ZIP3 / ZIP5',
  area_code       VARCHAR(10)   NOT NULL COMMENT 'CA / 941 / 94107',
  excluded        TINYINT       NOT NULL DEFAULT 0,
  created_at      DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_wh_area (warehouse_id, area_type, area_code),
  KEY idx_area (area_type, area_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '仓库配送区域（一行一个州或邮编前缀，excluded = 1 表示排除）';

CREATE TABLE warehouse_carrier (
  id                  BIGINT       NOT NULL PRIMARY KEY,
  warehouse_id        BIGINT       NOT NULL,
  carrier_code        VARCHAR(32)  NOT NULL COMMENT 'USPS / UPS',
  carrier_account_id  BIGINT       NOT NULL COMMENT '履约 carrier_account.id',
  services            JSON         NOT NULL,
  pickup_schedule     JSON         NULL,
  enabled             TINYINT      NOT NULL DEFAULT 1,
  created_at          DATETIME(3)  NOT NULL,
  updated_at          DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_wh_carrier (warehouse_id, carrier_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '仓库可用的承运商';

CREATE TABLE warehouse_service_capability (
  id              BIGINT        NOT NULL PRIMARY KEY,
  warehouse_id    BIGINT        NOT NULL,
  service_type    VARCHAR(24)   NOT NULL COMMENT 'DELIVERY_INSTALL / DELIVERY_UPGRADE 等',
  provider_id     BIGINT        NOT NULL DEFAULT 0 COMMENT '履约 service_provider.id；0 = 不限服务方',
  zip_prefixes    JSON          NOT NULL,
  enabled         TINYINT       NOT NULL DEFAULT 1,
  created_at      DATETIME(3)   NOT NULL,
  updated_at      DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_wh_service (warehouse_id, service_type, provider_id),
  KEY idx_service (service_type, enabled)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '仓库 × 服务类型的到仓提货能力';

CREATE TABLE warehouse_return_rule (
  warehouse_id            BIGINT      NOT NULL PRIMARY KEY,
  accepts_returns         TINYINT     NOT NULL DEFAULT 1,
  return_to_warehouse_id  BIGINT      NULL COMMENT '不收退货时的集中退货仓',
  updated_at              DATETIME(3) NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '仓库退货规则';

CREATE TABLE shipping_zone (
  origin_zip3     CHAR(3)       NOT NULL,
  dest_zip3       CHAR(3)       NOT NULL,
  zone            TINYINT       NOT NULL COMMENT '1–9',
  source          VARCHAR(16)   NOT NULL COMMENT 'USPS / UPS',
  updated_at      DATETIME(3)   NOT NULL,
  PRIMARY KEY (origin_zip3, dest_zip3)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '运费分区（“就近”规则使用）';

-- 库存：offer × 仓。只有实物 offer 建行（消费 OfferChanged 的 CREATED（已绑定产品）与 PRODUCT_BOUND 在默认仓建 0 库存行）
CREATE TABLE stock (
  id                   BIGINT         NOT NULL PRIMARY KEY,
  seller_id            BIGINT         NOT NULL,
  offer_id             BIGINT         NOT NULL,
  product_id           BIGINT         NOT NULL,
  warehouse_id         BIGINT         NOT NULL,
  available            DECIMAL(18,3)  NOT NULL DEFAULT 0 COMMENT '可售（已扣除预占）',
  locked               DECIMAL(18,3)  NOT NULL DEFAULT 0 COMMENT '待支付订单预占',
  committed            DECIMAL(18,3)  NOT NULL DEFAULT 0 COMMENT '已扣减未出库',
  defective            DECIMAL(18,3)  NOT NULL DEFAULT 0 COMMENT '残次（不可售）',
  safety_stock         DECIMAL(18,3)  NOT NULL DEFAULT 0,
  low_stock_threshold  DECIMAL(18,3)  NULL COMMENT '为空取 sourcing_setting 的默认值',
  in_stock             TINYINT        NOT NULL DEFAULT 0 COMMENT 'available − safety_stock > 0 的冗余，用于判断是否发 StockChanged',
  version              INT            NOT NULL DEFAULT 0,
  created_at           DATETIME(3)    NOT NULL,
  updated_at           DATETIME(3)    NOT NULL,
  UNIQUE KEY uk_offer_wh (offer_id, warehouse_id),
  KEY idx_seller_offer (seller_id, offer_id),
  KEY idx_product (product_id),
  KEY idx_wh (warehouse_id),
  CONSTRAINT chk_stock_nonneg CHECK (available >= 0 AND locked >= 0 AND committed >= 0 AND defective >= 0 AND safety_stock >= 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '库存（offer × 仓）';

CREATE TABLE stock_log (
  id               BIGINT         NOT NULL PRIMARY KEY,
  seller_id        BIGINT         NOT NULL,
  offer_id         BIGINT         NOT NULL,
  item_id          BIGINT         NOT NULL COMMENT '订单行；非订单类流水取 offer_id',
  warehouse_id     BIGINT         NOT NULL,
  biz_type         VARCHAR(32)    NOT NULL COMMENT 'INIT / ADJUST / STOCKTAKE / LOCK / UNLOCK / DEDUCT / SHIP / RESTORE / RESTORE_DEFECTIVE / SCRAP / RTV / LIQUIDATE / HAZMAT_DISPOSAL / RESHIP_DEDUCT / REALLOCATE_OUT / REALLOCATE_IN',
  biz_no           VARCHAR(64)    NOT NULL COMMENT '父单号 / 订单号 / 发货单号 / 售后单号 / 调整单号',
  delta_available  DECIMAL(18,3)  NOT NULL,
  delta_locked     DECIMAL(18,3)  NOT NULL,
  delta_committed  DECIMAL(18,3)  NOT NULL DEFAULT 0,
  delta_defective  DECIMAL(18,3)  NOT NULL DEFAULT 0,
  after_available  DECIMAL(18,3)  NOT NULL,
  after_locked     DECIMAL(18,3)  NOT NULL,
  after_committed  DECIMAL(18,3)  NOT NULL DEFAULT 0,
  after_defective  DECIMAL(18,3)  NOT NULL DEFAULT 0,
  unit_cost        DECIMAL(18,4)  NULL COMMENT '入库为采购单价；SHIP / RESHIP_DEDUCT 为出库时的移动加权成本',
  reason           VARCHAR(255)   NULL,
  operator         VARCHAR(64)    NOT NULL COMMENT 'SYSTEM / staff:{id}',
  created_at       DATETIME(3)    NOT NULL,
  UNIQUE KEY uk_biz (biz_type, biz_no, item_id, warehouse_id),
  KEY idx_offer_time (offer_id, created_at),
  KEY idx_biz_no (biz_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '库存流水（唯一键兼做幂等）';

CREATE TABLE stock_adjustment (
  id              BIGINT        NOT NULL PRIMARY KEY,
  adjustment_no   VARCHAR(32)   NOT NULL,
  seller_id       BIGINT        NOT NULL,
  warehouse_id    BIGINT        NOT NULL,
  type            VARCHAR(32)   NOT NULL COMMENT 'INBOUND / ADJUST / STOCKTAKE / DAMAGE / SCRAP / RTV / LIQUIDATE / HAZMAT_DISPOSAL',
  status          VARCHAR(32)   NOT NULL COMMENT 'DRAFT / CONFIRMED / CANCELLED',
  request_id      VARCHAR(64)   NOT NULL COMMENT '幂等键',
  remark          VARCHAR(255)  NULL,
  supplier_name   VARCHAR(128)  NULL,
  po_ref          VARCHAR(64)   NULL,
  recovery_amount DECIMAL(18,2) NULL,
  operator_id     BIGINT        NOT NULL,
  confirmed_at    DATETIME(3)   NULL,
  created_at      DATETIME(3)   NOT NULL,
  updated_at      DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_no (adjustment_no),
  UNIQUE KEY uk_request (seller_id, request_id),
  KEY idx_wh_time (warehouse_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '库存调整单（确认后才写 stock 与 stock_log）';

CREATE TABLE stock_adjustment_item (
  id               BIGINT         NOT NULL PRIMARY KEY,
  adjustment_no    VARCHAR(32)    NOT NULL,
  offer_id         BIGINT         NOT NULL,
  quantity         DECIMAL(18,3)  NOT NULL COMMENT 'INBOUND/ADJUST 为增量（可负）；DAMAGE 与处置类为数量（正数）；STOCKTAKE 为实盘可售数',
  unit_cost        DECIMAL(18,4)  NULL COMMENT 'INBOUND 必填：采购单价',
  before_available DECIMAL(18,3)  NULL,
  after_available  DECIMAL(18,3)  NULL,
  UNIQUE KEY uk_adj_offer (adjustment_no, offer_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '库存调整单明细';

CREATE TABLE offer_cost (
  offer_id       BIGINT         NOT NULL PRIMARY KEY,
  seller_id      BIGINT         NOT NULL,
  avg_unit_cost  DECIMAL(18,4)  NOT NULL,
  qty_basis      DECIMAL(18,3)  NOT NULL COMMENT '计算均价时的在手数量',
  currency       CHAR(3)        NOT NULL DEFAULT 'USD',
  version        INT            NOT NULL DEFAULT 0,
  updated_at     DATETIME(3)    NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '商品成本（移动加权）';

CREATE TABLE order_allocation (
  id               BIGINT         NOT NULL PRIMARY KEY,
  parent_order_no  VARCHAR(32)    NOT NULL,
  order_no         VARCHAR(32)    NOT NULL,
  item_id          BIGINT         NOT NULL,
  item_type        VARCHAR(16)    NOT NULL DEFAULT 'GOODS' COMMENT 'GOODS / GIFT',
  parent_item_id   BIGINT         NULL COMMENT 'GIFT 行指向主商品行',
  seller_id        BIGINT         NOT NULL,
  offer_id         BIGINT         NOT NULL,
  product_id       BIGINT         NOT NULL,
  warehouse_id     BIGINT         NOT NULL,
  quantity         DECIMAL(18,3)  NOT NULL,
  shipped_quantity  DECIMAL(18,3) NOT NULL DEFAULT 0 COMMENT '已出库数量（实现补充：支持一行分多次出库）',
  released_quantity DECIMAL(18,3) NOT NULL DEFAULT 0 COMMENT '已扣减后释放的数量（未发货仅退款，实现补充）',
  status           VARCHAR(32)    NOT NULL COMMENT 'LOCKED / DEDUCTED / SHIPPED / RELEASED / REALLOCATED',
  source_biz_no    VARCHAR(32)    NOT NULL DEFAULT '' COMMENT '空 = 正常下单；补发时为售后单号',
  version          INT            NOT NULL DEFAULT 0,
  created_at       DATETIME(3)    NOT NULL,
  updated_at       DATETIME(3)    NOT NULL,
  UNIQUE KEY uk_item_wh (order_no, item_id, warehouse_id, source_biz_no),
  KEY idx_parent (parent_order_no),
  KEY idx_wh_status (warehouse_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '订单行的发货仓分配';

-- 预占防悬挂（废单与资源补偿“空回滚 / 防悬挂”）：整父单释放后写入，保留 7 天；之后同父单号的 sourceAndLock 返回 INV_ORDER_ABORTED
CREATE TABLE stock_lock_tombstone (
  parent_order_no  VARCHAR(32)   NOT NULL PRIMARY KEY,
  reason           VARCHAR(64)   NULL,
  created_at       DATETIME(3)   NOT NULL,
  expires_at       DATETIME(3)   NOT NULL,
  KEY idx_expires (expires_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '预占释放墓碑（防悬挂）';

CREATE TABLE sourcing_rule_config (
  id           BIGINT       NOT NULL PRIMARY KEY,
  seller_id    BIGINT       NOT NULL,
  rule_code    VARCHAR(32)  NOT NULL COMMENT 'WHOLE_ORDER / NEAREST_ZONE / CUTOFF / COVERAGE_DAYS / WAREHOUSE_PRIORITY',
  sort_order   INT          NOT NULL,
  enabled      TINYINT      NOT NULL DEFAULT 1,
  params       JSON         NULL,
  version      INT          NOT NULL DEFAULT 0,
  updated_by   BIGINT       NOT NULL,
  updated_at   DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_seller_rule (seller_id, rule_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '选仓规则链配置（按商家）';

CREATE TABLE sourcing_setting (
  seller_id                    BIGINT         NOT NULL PRIMARY KEY,
  max_packages                 INT            NOT NULL DEFAULT 3,
  allow_safety_stock_fallback  TINYINT        NOT NULL DEFAULT 0,
  default_low_stock_threshold  DECIMAL(18,3)  NOT NULL DEFAULT 10,
  version                      INT            NOT NULL DEFAULT 0,
  updated_at                   DATETIME(3)    NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '选仓设置（按商家）';

CREATE TABLE sourcing_log (
  id               BIGINT        NOT NULL PRIMARY KEY,
  biz_no           VARCHAR(64)   NOT NULL COMMENT '父单号或改派请求号',
  seller_id        BIGINT        NOT NULL,
  ship_to_zip      VARCHAR(10)   NOT NULL,
  ship_to_state    CHAR(2)       NOT NULL,
  candidates       JSON          NOT NULL,
  excluded         JSON          NOT NULL,
  rule_trace       JSON          NOT NULL,
  result           JSON          NOT NULL,
  split            TINYINT       NOT NULL DEFAULT 0,
  fallback_used    TINYINT       NOT NULL DEFAULT 0,
  created_at       DATETIME(3)   NOT NULL,
  KEY idx_biz (biz_no),
  KEY idx_seller_time (seller_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '选仓日志（只记真实选仓）';

CREATE TABLE stock_velocity (
  offer_id         BIGINT         NOT NULL,
  warehouse_id     BIGINT         NOT NULL,
  avg_daily_30d    DECIMAL(18,3)  NOT NULL,
  updated_at       DATETIME(3)    NOT NULL,
  PRIMARY KEY (offer_id, warehouse_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '近 30 天日均销量';

-- 自营默认仓（示例地址，运营在仓库管理上线后改为真实仓库）
INSERT INTO warehouse (id, seller_id, code, name, type, operator_type, country, state, city, postal_code,
                       address_line1, address_line2, contact_phone, timezone, cutoff_time, handling_days,
                       capabilities, priority, is_default, status, created_at, updated_at)
VALUES (1, 1, 'OAK1', 'Oakland Fulfillment Center', 'SELF_OPERATED', 'PLATFORM', 'US', 'CA', 'Oakland', '94621',
        '7901 Oakport St', NULL, '+15105550100', 'America/Los_Angeles', '14:00:00', 1,
        JSON_ARRAY(), 100, 1, 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

INSERT INTO warehouse_return_rule (warehouse_id, accepts_returns, return_to_warehouse_id, updated_at)
VALUES (1, 1, NULL, UTC_TIMESTAMP(3));

INSERT INTO sourcing_setting (seller_id, max_packages, allow_safety_stock_fallback, default_low_stock_threshold, updated_at)
VALUES (1, 3, 0, 10, UTC_TIMESTAMP(3));

INSERT INTO sourcing_rule_config (id, seller_id, rule_code, sort_order, enabled, params, updated_by, updated_at)
VALUES (1, 1, 'WHOLE_ORDER', 1, 1, NULL, 0, UTC_TIMESTAMP(3)),
       (2, 1, 'NEAREST_ZONE', 2, 1, NULL, 0, UTC_TIMESTAMP(3)),
       (3, 1, 'CUTOFF', 3, 1, NULL, 0, UTC_TIMESTAMP(3)),
       (4, 1, 'COVERAGE_DAYS', 4, 1, NULL, 0, UTC_TIMESTAMP(3)),
       (5, 1, 'WAREHOUSE_PRIORITY', 5, 1, NULL, 0, UTC_TIMESTAMP(3));
