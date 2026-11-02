-- 归属：fulfillment（履约与物流“详细设计：表结构”；迭代 3 切片 1，设计变更 iteration-3 #40–#59）。
-- 实物履约：履约单 → 发货单（每仓一张，补发另建）→ 包裹（正向与退货共用）→ 轨迹；FTC 延迟通知、交接单、发货规则、箱规与发货设置。
-- 收件人以 AES-GCM 密文保存（receiver_snapshot），明文只留邮编、州与城市（筛选与列表展示）。
-- 虚拟商品 / 服务券 / 凭证 / 上门服务表随迭代 5–6；carrier_account、logistics_route 一期只有一个 provider 不建（#41）。

CREATE TABLE fulfillment_order (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  fulfillment_no     VARCHAR(32)   NOT NULL,
  order_no           VARCHAR(32)   NOT NULL,
  parent_order_no    VARCHAR(32)   NOT NULL,
  seller_id          BIGINT        NOT NULL,
  buyer_id           BIGINT        NOT NULL,
  fulfillment_type   VARCHAR(32)   NOT NULL COMMENT 'PHYSICAL（迭代 3 只处理实物）',
  period_no          INT           NOT NULL DEFAULT 0,
  delivery_by        VARCHAR(16)   NOT NULL DEFAULT 'PLATFORM',
  status             VARCHAR(32)   NOT NULL COMMENT 'PENDING / IN_PROGRESS / FULFILLED / FAILED',
  shipped_event_at   DATETIME(3)   NULL     COMMENT '已发 OrderShipped(allShipped) 的时间：条件更新保证只发一次',
  delivered_event_at DATETIME(3)   NULL     COMMENT '已发 OrderDelivered 的时间',
  fulfilled_at       DATETIME(3)   NULL,
  version            INT           NOT NULL DEFAULT 0,
  created_at         DATETIME(3)   NOT NULL,
  updated_at         DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_no (fulfillment_no),
  UNIQUE KEY uk_order_period_type (order_no, period_no, fulfillment_type),
  KEY idx_seller_status (seller_id, status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '履约单（每个子单一张）';

CREATE TABLE fulfillment_item (
  id              BIGINT         NOT NULL PRIMARY KEY,
  fulfillment_no  VARCHAR(32)    NOT NULL,
  item_id         BIGINT         NOT NULL,
  offer_id        BIGINT         NOT NULL,
  product_id      BIGINT         NOT NULL,
  item_type       VARCHAR(16)    NOT NULL DEFAULT 'GOODS' COMMENT 'GOODS / GIFT / SERVICE',
  parent_item_id  BIGINT         NULL,
  quantity        DECIMAL(18,3)  NOT NULL,
  UNIQUE KEY uk_fo_item (fulfillment_no, item_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '履约单行';

CREATE TABLE delivery_order (
  id                      BIGINT          NOT NULL PRIMARY KEY,
  delivery_no             VARCHAR(32)     NOT NULL,
  fulfillment_no          VARCHAR(32)     NOT NULL,
  order_no                VARCHAR(32)     NOT NULL,
  parent_order_no         VARCHAR(32)     NOT NULL,
  seller_id               BIGINT          NOT NULL,
  buyer_id                BIGINT          NOT NULL,
  warehouse_id            BIGINT          NOT NULL,
  ship_from_address_id    BIGINT          NOT NULL DEFAULT 0 COMMENT '0 = 未登记发货地址，打单时用仓库地址',
  ship_mode               VARCHAR(24)     NOT NULL DEFAULT 'CARRIER',
  delivery_by             VARCHAR(16)     NOT NULL DEFAULT 'PLATFORM' COMMENT 'PLATFORM / SELLER',
  delivery_type           VARCHAR(16)     NOT NULL DEFAULT 'NORMAL' COMMENT 'NORMAL / RESHIP',
  seq                     INT             NOT NULL DEFAULT 1,
  source_biz_no           VARCHAR(32)     NULL     COMMENT 'RESHIP 时为售后单号',
  split_by_reallocation   TINYINT         NOT NULL DEFAULT 0,
  aftersale_hold          VARCHAR(32)     NULL     COMMENT '非空 = 被该售后单暂停自动打单与出库',
  status                  VARCHAR(32)     NOT NULL COMMENT 'PENDING_LABEL / PENDING_SELLER_SHIP / LABELED / PARTIALLY_SHIPPED / SHIPPED / DELIVERED / INTERCEPTED / CANCELLED',
  receiver_snapshot       VARBINARY(2048) NOT NULL COMMENT '收件人 JSON，应用层 AES-GCM 加密',
  receiver_zip            VARCHAR(10)     NOT NULL,
  receiver_state          CHAR(2)         NOT NULL,
  receiver_city           VARCHAR(64)     NOT NULL DEFAULT '',
  address_version         INT             NOT NULL DEFAULT 1,
  address_changed         TINYINT         NOT NULL DEFAULT 0 COMMENT '付款后改过地址（商家配送列表标“地址已变更”）',
  risk_hold               TINYINT         NOT NULL DEFAULT 0 COMMENT '1 = 改地址命中人工复核，暂停打单与发货',
  auto_label_at           DATETIME(3)     NULL     COMMENT '下次自动打单时间（冷静期 / 截单批次 / 重试退避）；为空 = 不自动打单（人工队列或商家配送）',
  label_attempts          INT             NOT NULL DEFAULT 0,
  label_fail_reason       VARCHAR(32)     NULL,
  ship_remark             VARCHAR(255)    NULL     COMMENT '配送备注（面单备注，承运商限长截断）',
  promised_ship_by        DATETIME(3)     NOT NULL,
  current_ship_by         DATETIME(3)     NOT NULL COMMENT '当前有效发货期限（FTC 延迟同意后顺延）',
  promised_delivery_latest DATETIME(3)    NULL     COMMENT '承诺送达上限（丢件判定）',
  delay_notice_status     VARCHAR(32)     NOT NULL DEFAULT 'NONE' COMMENT 'NONE / SENT（待回复）/ BUYER_AGREED / CANCELLED',
  delay_seq               INT             NOT NULL DEFAULT 0,
  delay_consent           VARCHAR(16)     NOT NULL DEFAULT 'NONE' COMMENT 'NONE / DEEMED / EXPRESS / DECLINED',
  consent_deadline_at     DATETIME(3)     NULL,
  registered_new_ship_by  DATE            NULL     COMMENT '仓库 / 采购登记的新预计发货日（下一次延迟通知使用）',
  ship_reminded           TINYINT         NOT NULL DEFAULT 0 COMMENT '已做截止前 24 小时提醒（按当前期限）',
  overdue_flag            TINYINT         NOT NULL DEFAULT 0,
  first_pickup_at         DATETIME(3)     NULL,
  pickup_check_status     VARCHAR(16)     NOT NULL DEFAULT 'NONE' COMMENT '商家配送：NONE / REMINDED / SUSPECTED_FAKE / PICKED_UP',
  shipped_by              BIGINT          NULL,
  intercepted_at          DATETIME(3)     NULL,
  shipped_at              DATETIME(3)     NULL,
  delivered_at            DATETIME(3)     NULL,
  version                 INT             NOT NULL DEFAULT 0,
  created_at              DATETIME(3)     NOT NULL,
  updated_at              DATETIME(3)     NOT NULL,
  UNIQUE KEY uk_no (delivery_no),
  UNIQUE KEY uk_order_wh (order_no, warehouse_id, ship_mode, delivery_type, seq),
  KEY idx_order (order_no),
  KEY idx_auto_label (status, auto_label_at),
  KEY idx_seller_status (seller_id, status, created_at),
  KEY idx_ship_by (status, current_ship_by),
  KEY idx_pickup_check (pickup_check_status, shipped_at),
  KEY idx_source (source_biz_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '发货单（实物子单每仓一张；补发另建）';

CREATE TABLE delivery_item (
  id                    BIGINT         NOT NULL PRIMARY KEY,
  delivery_no           VARCHAR(32)    NOT NULL,
  item_id               BIGINT         NOT NULL,
  offer_id              BIGINT         NOT NULL,
  product_id            BIGINT         NOT NULL,
  item_type             VARCHAR(16)    NOT NULL DEFAULT 'GOODS',
  title                 VARCHAR(255)   NOT NULL DEFAULT '',
  quantity              DECIMAL(18,3)  NOT NULL,
  shipped_quantity      DECIMAL(18,3)  NOT NULL DEFAULT 0,
  intercepted_quantity  DECIMAL(18,3)  NOT NULL DEFAULT 0 COMMENT '已拦截数量（未发货仅退款）',
  weight_lb             DECIMAL(10,3)  NULL     COMMENT '产品重量（磅，来自 offer 快照）；为空进人工打单队列',
  hazmat_class          VARCHAR(32)    NULL,
  pay_amount            DECIMAL(18,2)  NOT NULL DEFAULT 0 COMMENT '行实付（签名件与保价阈值）',
  currency              CHAR(3)        NOT NULL DEFAULT 'USD',
  UNIQUE KEY uk_delivery_item (delivery_no, item_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '发货单行';

CREATE TABLE `package` (
  id                    BIGINT         NOT NULL PRIMARY KEY,
  package_no            VARCHAR(32)    NOT NULL,
  direction             VARCHAR(16)    NOT NULL COMMENT 'OUTBOUND / RETURN',
  biz_no                VARCHAR(32)    NOT NULL COMMENT '发货单号或售后单号',
  order_no              VARCHAR(32)    NOT NULL,
  seq                   INT            NOT NULL,
  seller_id             BIGINT         NOT NULL,
  warehouse_id          BIGINT         NOT NULL DEFAULT 0 COMMENT '正向为发货仓，退货为退货仓',
  carrier_code          VARCHAR(32)    NULL,
  service_level         VARCHAR(64)    NULL,
  tracking_no           VARCHAR(64)    NULL,
  provider              VARCHAR(32)    NULL     COMMENT 'easypost；手工录入（商家配送、买家自寄）为空',
  carrier_name_other    VARCHAR(64)    NULL,
  tracking_url          VARCHAR(512)   NULL,
  tracking_edit_count   INT            NOT NULL DEFAULT 0,
  claimed_tracking_no   VARCHAR(64)    NULL     COMMENT '买家自寄填写的运单号已被其他包裹使用时记在这里（tracking_no 为空，risk_flag = TRACKING_REUSED）',
  provider_shipment_id  VARCHAR(64)    NULL,
  packaging_code        VARCHAR(32)    NULL,
  weight_oz             DECIMAL(10,2)  NULL,
  length_in             DECIMAL(8,2)   NULL,
  width_in              DECIMAL(8,2)   NULL,
  height_in             DECIMAL(8,2)   NULL,
  label_url             VARCHAR(512)   NULL,
  label_format          VARCHAR(8)     NULL,
  qr_code_url           VARCHAR(512)   NULL,
  postage_cost          DECIMAL(18,2)  NULL,
  cost_adjustment       DECIMAL(18,2)  NOT NULL DEFAULT 0,
  insured_value         DECIMAL(18,2)  NULL,
  signature_required    TINYINT        NOT NULL DEFAULT 0,
  charge_buyer          TINYINT        NOT NULL DEFAULT 0 COMMENT '退货面单买家责任',
  claim_status          VARCHAR(16)    NOT NULL DEFAULT 'NONE',
  claim_amount          DECIMAL(18,2)  NULL,
  claim_deadline_at     DATETIME(3)    NULL,
  currency              CHAR(3)        NOT NULL DEFAULT 'USD',
  status                VARCHAR(32)    NOT NULL COMMENT 'LABELED / OUTBOUND / VOIDED / MANUAL / LOST / RECOVERED',
  void_status           VARCHAR(32)    NOT NULL DEFAULT 'NONE' COMMENT 'NONE / REQUESTED（待提交渠道）/ SUBMITTED / REFUNDED / REJECTED',
  void_attempts         INT            NOT NULL DEFAULT 0,
  track_status          VARCHAR(32)    NOT NULL DEFAULT 'PRE_TRANSIT',
  risk_flag             VARCHAR(32)    NULL     COMMENT 'DEST_MISMATCH / TRACKING_REUSED',
  dest_zip              VARCHAR(10)    NULL     COMMENT '应到邮编：正向为收件邮编，退货为退货仓邮编',
  delivered_zip         VARCHAR(10)    NULL,
  signature_obtained    TINYINT        NOT NULL DEFAULT 0,
  delivery_photo        TINYINT        NOT NULL DEFAULT 0,
  est_delivery_from     DATE           NULL,
  est_delivery_to       DATE           NULL,
  latest_event          VARCHAR(512)   NULL,
  handover_batch_no     VARCHAR(32)    NULL     COMMENT '非空即视为已出库，不再拦截',
  idempotency_key       VARCHAR(64)    NOT NULL COMMENT 'biz_no#seq，防重复买面单',
  scanned_at            DATETIME(3)    NULL     COMMENT '仓库扫码时间（ship_trigger = FIRST_PICKUP 时扫码不等于发货）',
  labeled_at            DATETIME(3)    NULL,
  outbound_at           DATETIME(3)    NULL,
  picked_up_at          DATETIME(3)    NULL,
  delivered_at          DATETIME(3)    NULL,
  lost_at               DATETIME(3)    NULL,
  last_track_at         DATETIME(3)    NULL,
  stale_alerted         TINYINT        NOT NULL DEFAULT 0 COMMENT 'LabeledNotShippedJob 已告警',
  version               INT            NOT NULL DEFAULT 0,
  created_at            DATETIME(3)    NOT NULL,
  updated_at            DATETIME(3)    NOT NULL,
  UNIQUE KEY uk_no (package_no),
  UNIQUE KEY uk_idem (idempotency_key),
  UNIQUE KEY uk_tracking (carrier_code, tracking_no),
  KEY idx_biz (biz_no),
  KEY idx_order (order_no),
  KEY idx_provider_shipment (provider_shipment_id),
  KEY idx_track_poll (track_status, last_track_at),
  KEY idx_status_labeled (status, labeled_at),
  KEY idx_void (void_status, updated_at),
  KEY idx_handover (handover_batch_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '包裹（正向与退货共用）';

CREATE TABLE package_item (
  id          BIGINT         NOT NULL PRIMARY KEY,
  package_no  VARCHAR(32)    NOT NULL,
  item_id     BIGINT         NOT NULL,
  quantity    DECIMAL(18,3)  NOT NULL,
  UNIQUE KEY uk_pkg_item (package_no, item_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '包裹内商品';

CREATE TABLE tracking_event (
  id                  BIGINT        NOT NULL PRIMARY KEY,
  carrier_code        VARCHAR(32)   NOT NULL,
  tracking_no         VARCHAR(64)   NOT NULL,
  event_time          DATETIME(3)   NOT NULL,
  std_status          VARCHAR(32)   NOT NULL,
  raw_code            VARCHAR(64)   NOT NULL,
  description         VARCHAR(512)  NULL,
  location            VARCHAR(255)  NULL COMMENT '只到城市与州',
  zip                 VARCHAR(10)   NULL,
  signature_obtained  TINYINT       NOT NULL DEFAULT 0,
  delivery_photo      TINYINT       NOT NULL DEFAULT 0,
  provider            VARCHAR(32)   NOT NULL,
  created_at          DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_event (carrier_code, tracking_no, event_time, raw_code),
  KEY idx_tracking (carrier_code, tracking_no, event_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '物流轨迹（按唯一键去重）';

CREATE TABLE carrier (
  carrier_code           VARCHAR(32)   NOT NULL PRIMARY KEY,
  name                   VARCHAR(64)   NOT NULL,
  tracking_regex         VARCHAR(255)  NULL,
  tracking_url_template  VARCHAR(512)  NULL COMMENT '{trackingNo} 占位',
  seller_selectable      TINYINT       NOT NULL DEFAULT 1,
  enabled                TINYINT       NOT NULL DEFAULT 1,
  updated_at             DATETIME(3)   NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '标准承运商字典';

CREATE TABLE ship_from_address (
  id            BIGINT        NOT NULL PRIMARY KEY,
  warehouse_id  BIGINT        NOT NULL,
  name          VARCHAR(128)  NOT NULL,
  company       VARCHAR(128)  NULL,
  street1       VARCHAR(255)  NOT NULL,
  street2       VARCHAR(255)  NULL,
  city          VARCHAR(64)   NOT NULL,
  state         CHAR(2)       NOT NULL,
  zip           VARCHAR(10)   NOT NULL,
  phone         VARCHAR(32)   NOT NULL,
  updated_at    DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_wh (warehouse_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '发货地址（同时作为默认退货收件地址）';

CREATE TABLE packaging_preset (
  id              BIGINT        NOT NULL PRIMARY KEY,
  seller_id       BIGINT        NOT NULL,
  code            VARCHAR(32)   NOT NULL,
  name            VARCHAR(64)   NOT NULL,
  length_in       DECIMAL(8,2)  NOT NULL,
  width_in        DECIMAL(8,2)  NOT NULL,
  height_in       DECIMAL(8,2)  NOT NULL,
  tare_weight_oz  DECIMAL(10,2) NOT NULL,
  max_weight_oz   DECIMAL(10,2) NULL,
  enabled         TINYINT       NOT NULL DEFAULT 1,
  UNIQUE KEY uk_seller_code (seller_id, code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '常用箱规';

CREATE TABLE shipping_rule (
  id                  BIGINT        NOT NULL PRIMARY KEY,
  seller_id           BIGINT        NOT NULL,
  priority            INT           NOT NULL,
  direction           VARCHAR(16)   NOT NULL DEFAULT 'OUTBOUND',
  weight_min_oz       DECIMAL(10,2) NOT NULL,
  weight_max_oz       DECIMAL(10,2) NOT NULL,
  address_types       JSON          NULL,
  hazmat_classes      JSON          NULL COMMENT '为空表示不接危险品',
  max_length_in       DECIMAL(8,2)  NULL,
  max_girth_in        DECIMAL(8,2)  NULL,
  candidate_services  JSON          NOT NULL,
  strategy            VARCHAR(16)   NOT NULL COMMENT 'FIXED / CHEAPEST',
  max_transit_days    INT           NULL,
  enabled             TINYINT       NOT NULL DEFAULT 1,
  version             INT           NOT NULL DEFAULT 0,
  updated_at          DATETIME(3)   NOT NULL,
  KEY idx_seller_prio (seller_id, enabled, priority)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '承运商与服务选择规则（整组替换，组版本在 fulfillment_setting.rule_version）';

CREATE TABLE handover_batch (
  id                    BIGINT        NOT NULL PRIMARY KEY,
  batch_no              VARCHAR(32)   NOT NULL,
  seller_id             BIGINT        NOT NULL,
  warehouse_id          BIGINT        NOT NULL,
  carrier_code          VARCHAR(32)   NOT NULL,
  provider_handover_id  VARCHAR(64)   NULL,
  document_url          VARCHAR(512)  NULL,
  package_count         INT           NOT NULL,
  handover_date         DATE          NOT NULL COMMENT '业务日 America/Los_Angeles',
  created_by            BIGINT        NOT NULL,
  created_at            DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_no (batch_no),
  UNIQUE KEY uk_wh_carrier_date (warehouse_id, carrier_code, handover_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '每日交接单（USPS ScanForm / UPS 揽收）';

CREATE TABLE fulfillment_setting (
  seller_id                    BIGINT       NOT NULL PRIMARY KEY,
  auto_label_enabled           TINYINT      NOT NULL DEFAULT 1,
  cooling_minutes              INT          NOT NULL DEFAULT 30,
  label_mode                   VARCHAR(16)  NOT NULL DEFAULT 'PER_ORDER' COMMENT 'PER_ORDER / BATCH_AT_CUTOFF',
  ship_trigger                 VARCHAR(16)  NOT NULL DEFAULT 'SCAN' COMMENT 'SCAN / FIRST_PICKUP / EITHER',
  show_tracking_before_pickup  TINYINT      NOT NULL DEFAULT 1,
  rule_version                 INT          NOT NULL DEFAULT 0 COMMENT 'shipping_rule 整组版本',
  version                      INT          NOT NULL DEFAULT 0,
  updated_at                   DATETIME(3)  NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '发货设置';

CREATE TABLE delivery_delay_notice (
  id                   BIGINT       NOT NULL PRIMARY KEY,
  delivery_no          VARCHAR(32)  NOT NULL,
  order_no             VARCHAR(32)  NOT NULL,
  buyer_id             BIGINT       NOT NULL,
  seq                  INT          NOT NULL,
  original_ship_by     DATETIME(3)  NOT NULL COMMENT '本次延迟前的发货期限',
  new_ship_by          DATE         NULL     COMMENT '新的预计发货日；为空 = 无法给出日期',
  consent_required     TINYINT      NOT NULL COMMENT '1 = 必须买家明确同意',
  consent_deadline_at  DATETIME(3)  NOT NULL,
  sent_at              DATETIME(3)  NOT NULL,
  channel              VARCHAR(16)  NOT NULL DEFAULT 'EMAIL',
  response             VARCHAR(16)  NULL     COMMENT 'CONSENT / CANCEL / DEEMED / EXPIRED',
  responded_at         DATETIME(3)  NULL,
  UNIQUE KEY uk_delivery_seq (delivery_no, seq),
  KEY idx_order (order_no),
  KEY idx_pending (response, consent_deadline_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'FTC 延迟通知';

CREATE TABLE delivery_intercept (
  aftersale_no  VARCHAR(32)  NOT NULL PRIMARY KEY,
  order_no      VARCHAR(32)  NOT NULL,
  result        JSON         NOT NULL COMMENT '按行结果（幂等重放原样返回）',
  created_at    DATETIME(3)  NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '拦截请求（一期自营仓同步确定结果，按售后单号幂等）';

CREATE TABLE delivery_receiver_change (
  change_no    VARCHAR(32)  NOT NULL,
  delivery_no  VARCHAR(32)  NOT NULL,
  new_version  INT          NOT NULL,
  created_at   DATETIME(3)  NOT NULL,
  PRIMARY KEY (change_no, delivery_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '改地址同步记录（幂等键 changeNo + deliveryNo）';

CREATE TABLE label_print_batch (
  batch_no     VARCHAR(32)   NOT NULL PRIMARY KEY,
  seller_id    BIGINT        NOT NULL,
  package_nos  JSON          NOT NULL,
  content      MEDIUMBLOB    NOT NULL COMMENT '合并后的 PDF（含收件地址，只经管理后台鉴权下载）',
  created_by   BIGINT        NOT NULL,
  created_at   DATETIME(3)   NOT NULL,
  expires_at   DATETIME(3)   NOT NULL,
  KEY idx_expires (expires_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '合并打印批次（24 小时后清理）';

-- ---------------- 种子数据 ----------------

INSERT INTO carrier (carrier_code, name, tracking_regex, tracking_url_template, seller_selectable, enabled, updated_at) VALUES
  ('USPS', 'USPS', '^(9[2-5][0-9]{20}|[A-Z]{2}[0-9]{9}US)$', 'https://tools.usps.com/go/TrackConfirmAction?tLabels={trackingNo}', 1, 1, UTC_TIMESTAMP(3)),
  ('UPS', 'UPS', '^1Z[0-9A-Z]{16}$', 'https://www.ups.com/track?tracknum={trackingNo}', 1, 1, UTC_TIMESTAMP(3)),
  ('FEDEX', 'FedEx', '^([0-9]{12}|[0-9]{15}|[0-9]{20})$', 'https://www.fedex.com/fedextrack/?trknbr={trackingNo}', 1, 1, UTC_TIMESTAMP(3)),
  ('DHL', 'DHL Express', '^[0-9]{10,11}$', 'https://www.dhl.com/us-en/home/tracking/tracking-express.html?tracking-id={trackingNo}', 1, 1, UTC_TIMESTAMP(3)),
  ('ONTRAC', 'OnTrac', '^[CD][0-9]{14}$', 'https://www.ontrac.com/tracking/?number={trackingNo}', 1, 1, UTC_TIMESTAMP(3)),
  ('OTHER', 'Other carrier', NULL, NULL, 1, 1, UTC_TIMESTAMP(3));

INSERT INTO ship_from_address (id, warehouse_id, name, company, street1, street2, city, state, zip, phone, updated_at) VALUES
  (1, 1, 'Shipping Dept', 'Yuanyuan Oakland Fulfillment Center', '7901 Oakport St', NULL, 'Oakland', 'CA', '94621', '+15105550100', UTC_TIMESTAMP(3));

INSERT INTO packaging_preset (id, seller_id, code, name, length_in, width_in, height_in, tare_weight_oz, max_weight_oz, enabled) VALUES
  (1, 1, 'BOX_S', 'Small box 9x6x3', 9, 6, 3, 3, 160, 1),
  (2, 1, 'BOX_M', 'Medium box 12x10x6', 12, 10, 6, 8, 640, 1),
  (3, 1, 'BOX_L', 'Large box 18x14x12', 18, 14, 12, 16, 1120, 1),
  (4, 1, 'BOX_XL', 'Extra large box 24x18x18', 24, 18, 18, 32, 2400, 1);

-- 平台发货规则（履约“承运商与服务选择规则”建议默认值；危险品承运规则待核实）
INSERT INTO shipping_rule (id, seller_id, priority, direction, weight_min_oz, weight_max_oz, address_types, hazmat_classes,
                           max_length_in, max_girth_in, candidate_services, strategy, max_transit_days, enabled, version, updated_at) VALUES
  (1, 1, 10, 'OUTBOUND', 0, 16, NULL, NULL, NULL, NULL, JSON_ARRAY('USPS_GROUND_ADVANTAGE'), 'FIXED', NULL, 1, 0, UTC_TIMESTAMP(3)),
  (2, 1, 20, 'OUTBOUND', 16, 160, NULL, NULL, NULL, NULL, JSON_ARRAY('USPS_GROUND_ADVANTAGE', 'UPS_GROUND'), 'CHEAPEST', 5, 1, 0, UTC_TIMESTAMP(3)),
  (3, 1, 30, 'OUTBOUND', 160, 1120, NULL, NULL, NULL, NULL, JSON_ARRAY('UPS_GROUND', 'USPS_GROUND_ADVANTAGE'), 'CHEAPEST', 5, 1, 0, UTC_TIMESTAMP(3)),
  (4, 1, 40, 'OUTBOUND', 1120, 2400, NULL, NULL, NULL, NULL, JSON_ARRAY('UPS_GROUND'), 'FIXED', NULL, 1, 0, UTC_TIMESTAMP(3)),
  (5, 1, 50, 'OUTBOUND', 0, 1120, JSON_ARRAY('RESIDENTIAL', 'COMMERCIAL'),
     JSON_ARRAY('LIMITED_QUANTITY', 'LITHIUM_ION_CONTAINED', 'LITHIUM_ION_PACKED_WITH'), NULL, NULL,
     JSON_ARRAY('USPS_GROUND_ADVANTAGE', 'UPS_GROUND'), 'CHEAPEST', NULL, 1, 0, UTC_TIMESTAMP(3)),
  (6, 1, 10, 'RETURN', 0, 1120, NULL, NULL, NULL, NULL, JSON_ARRAY('USPS_GROUND_ADVANTAGE'), 'FIXED', NULL, 1, 0, UTC_TIMESTAMP(3)),
  (7, 1, 20, 'RETURN', 1120, 2400, NULL, NULL, NULL, NULL, JSON_ARRAY('UPS_GROUND'), 'FIXED', NULL, 1, 0, UTC_TIMESTAMP(3));

INSERT INTO fulfillment_setting (seller_id, auto_label_enabled, cooling_minutes, label_mode, ship_trigger, show_tracking_before_pickup,
                                 rule_version, version, updated_at)
VALUES (1, 1, 30, 'PER_ORDER', 'SCAN', 1, 0, 0, UTC_TIMESTAMP(3));
