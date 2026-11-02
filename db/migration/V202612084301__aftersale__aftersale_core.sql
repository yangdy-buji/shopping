-- 售后（逆向交易）核心表：设计“售后（逆向交易）· 详细设计：表结构”。迭代 3 切片 3。
-- 相对设计的细化（docs/design-changes/iteration-3.md #80–#99）：
--   aftersale_order 增加 sub_node（细分节点，超时配置按它匹配）、policy_in、refund_on_scan（首扫即退）、case_no（转客服工单号）、
--     close_reason 扩展 INTERCEPT_FAILED 等；aftersale_refund_split 的 promotion_id / coupon_id 改为 source_id 字符串（同 ComponentBalance）；
--   return_shipment 增加 package_no、qr_code_url、label_expires_at、ship_by；aftersale_reason 增加 buyer_selectable、system 原因；
--   新增 aftersale_request（写接口 requestId 与系统建单的业务幂等键）；平台介入表 aftersale_intervention 为二期，不建。

CREATE TABLE aftersale_order (
  id                      BIGINT        NOT NULL PRIMARY KEY,
  aftersale_no            VARCHAR(32)   NOT NULL COMMENT '售后单号，如 AS2611030007',
  order_no                VARCHAR(32)   NOT NULL COMMENT '子单号；一张售后单只属于一个子单',
  parent_order_no         VARCHAR(32)   NOT NULL,
  pay_no                  VARCHAR(32)   NOT NULL COMMENT '支付单号，退款时使用',
  user_id                 BIGINT        NOT NULL,
  seller_id               BIGINT        NOT NULL,
  initiator               VARCHAR(16)   NOT NULL COMMENT 'BUYER / SELLER / PLATFORM / SYSTEM',
  system_trigger          VARCHAR(32)   NULL     COMMENT 'SYSTEM 发起时的来源（SystemTrigger）',
  type                    VARCHAR(32)   NOT NULL COMMENT 'REFUND_ONLY_UNSHIPPED / REFUND_ONLY_SHIPPED / RETURN_REFUND / RESHIP',
  fulfillment_type        VARCHAR(32)   NOT NULL DEFAULT 'PHYSICAL',
  delivery_by             VARCHAR(16)   NULL     COMMENT 'PLATFORM / SELLER（快照）',
  reason_code             VARCHAR(32)   NOT NULL,
  responsibility          VARCHAR(16)   NOT NULL COMMENT 'BUYER / SELLER，申请时从原因配置快照',
  description             VARCHAR(1000) NULL,
  policy_in               TINYINT       NOT NULL DEFAULT 0 COMMENT '1 = 政策内自动批准',
  apply_amount            DECIMAL(18,2) NOT NULL COMMENT '各售后行申请金额之和',
  approved_amount         DECIMAL(18,2) NULL     COMMENT '各售后行同意金额之和',
  refund_freight_amount   DECIMAL(18,2) NOT NULL DEFAULT 0,
  seller_borne_freight    DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '卖家同意追加的退运费 + 卖家责任的退货面单费',
  return_label_fee        DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '买家责任且使用平台面单时从退款中扣除',
  gift_deduction_amount   DECIMAL(18,2) NOT NULL DEFAULT 0,
  refund_total            DECIMAL(18,2) NULL     COMMENT '= approved + 退运费 - 面单费 - 赠品扣减，不小于 0',
  currency                CHAR(3)       NOT NULL DEFAULT 'USD',
  status                  VARCHAR(32)   NOT NULL,
  sub_node                VARCHAR(32)   NOT NULL DEFAULT '*' COMMENT 'WAIT_SELLER_AUDIT：POLICY_REVIEW / INR_REVIEW / LOST_CHOICE；WAIT_SELLER_RECEIVE：IN_TRANSIT / RECEIVED',
  prev_status             VARCHAR(32)   NULL,
  node_deadline_at        DATETIME(3)   NULL     COMMENT '当前节点超时时间，终态为空',
  intervene_status        VARCHAR(16)   NOT NULL DEFAULT 'NONE',
  dispute_hold            TINYINT       NOT NULL DEFAULT 0,
  return_method           VARCHAR(16)   NULL     COMMENT 'PREPAID_LABEL / QR_CODE / BUYER_SELF / RETURNLESS',
  return_address_snapshot JSON          NULL,
  refund_no               VARCHAR(32)   NULL,
  refund_status           VARCHAR(16)   NULL     COMMENT 'PROCESSING / SUCCEEDED / FAILED / OFFLINE_PENDING',
  refund_on_scan          TINYINT       NOT NULL DEFAULT 0 COMMENT '1 = 首扫即退（到仓后补验收）',
  linked_aftersale_no     VARCHAR(32)   NULL,
  return_warehouse_id     BIGINT        NULL,
  reship_with_return      TINYINT       NOT NULL DEFAULT 0,
  reship_delivery_no      VARCHAR(32)   NULL,
  risk_flag               VARCHAR(32)   NULL     COMMENT 'DEST_MISMATCH / TRACKING_REUSED；非空时关闭自动验收',
  close_reason            VARCHAR(32)   NULL     COMMENT 'CANCELLED / TIMEOUT / INTERCEPT_FAILED / REJECTED / SELLER_WON …',
  case_no                 VARCHAR(32)   NULL     COMMENT '升级或转客服的工单号（最近一次）',
  resubmit_count          INT           NOT NULL DEFAULT 0,
  created_at              DATETIME(3)   NOT NULL,
  updated_at              DATETIME(3)   NOT NULL,
  finished_at             DATETIME(3)   NULL,
  version                 INT           NOT NULL DEFAULT 0,
  UNIQUE KEY uk_aftersale_no (aftersale_no),
  KEY idx_order (order_no),
  KEY idx_user_created (user_id, created_at),
  KEY idx_seller_status (seller_id, status, node_deadline_at),
  KEY idx_status_deadline (status, node_deadline_at),
  KEY idx_linked (linked_aftersale_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '售后单';

CREATE TABLE aftersale_item (
  id                   BIGINT        NOT NULL PRIMARY KEY,
  aftersale_no         VARCHAR(32)   NOT NULL,
  item_id              BIGINT        NOT NULL COMMENT '订单行 id',
  offer_id             BIGINT        NOT NULL,
  product_id           BIGINT        NOT NULL DEFAULT 0,
  title                VARCHAR(255)  NOT NULL COMMENT '快照',
  item_type            VARCHAR(16)   NOT NULL DEFAULT 'GOODS' COMMENT 'GOODS / GIFT / SERVICE',
  parent_item_id       BIGINT        NULL,
  work_order_no        VARCHAR(32)   NULL,
  quantity             DECIMAL(18,3) NOT NULL COMMENT '申请件数（0 = 非按件的部分退款）',
  line_quantity        DECIMAL(18,3) NOT NULL COMMENT '订单行总数量快照',
  line_pay_amount      DECIMAL(18,2) NOT NULL COMMENT '订单行实付快照',
  line_refunded_before DECIMAL(18,2) NOT NULL COMMENT '申请时该行已退金额',
  max_refundable       DECIMAL(18,2) NOT NULL COMMENT '按件计算的可退上限',
  apply_amount         DECIMAL(18,2) NOT NULL,
  approved_amount      DECIMAL(18,2) NULL,
  inspected_amount     DECIMAL(18,2) NULL     COMMENT '验收后调低的金额，不高于 approved_amount',
  restock              TINYINT       NOT NULL DEFAULT 0 COMMENT '退款成功（或验收）后是否回补库存',
  restock_condition    VARCHAR(16)   NULL     COMMENT 'RESELLABLE 回补可售 / DEFECTIVE 计入残次',
  restocked            TINYINT       NOT NULL DEFAULT 0 COMMENT '1 = 已调用库存回补',
  currency             CHAR(3)       NOT NULL DEFAULT 'USD',
  created_at           DATETIME(3)   NOT NULL,
  updated_at           DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_aftersale_item (aftersale_no, item_id),
  KEY idx_item (item_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '售后行';

CREATE TABLE aftersale_item_lock (
  item_id      BIGINT      NOT NULL PRIMARY KEY COMMENT '订单行 id；存在即表示有进行中的售后单',
  aftersale_no VARCHAR(32) NOT NULL,
  locked_at    DATETIME(3) NOT NULL,
  KEY idx_aftersale (aftersale_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '进行中售后的行锁；售后单进入终态时删除';

CREATE TABLE aftersale_freight_lock (
  order_no     VARCHAR(32) NOT NULL PRIMARY KEY COMMENT '子单号；存在即表示有售后单正在追加退运费',
  aftersale_no VARCHAR(32) NOT NULL,
  locked_at    DATETIME(3) NOT NULL,
  KEY idx_aftersale (aftersale_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '子单运费锁：追加退运费时加锁，售后单终态时删除';

CREATE TABLE aftersale_fast_track (
  order_no         VARCHAR(32)  NOT NULL,
  reason           VARCHAR(24)  NOT NULL COMMENT 'SELLER_OVERDUE 商家配送迟发 / SUSPECTED_FAKE 疑似虚假发货',
  source_event_id  VARCHAR(64)  NOT NULL,
  created_at       DATETIME(3)  NOT NULL,
  revoked_at       DATETIME(3)  NULL,
  PRIMARY KEY (order_no, reason)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '买家免审仅退款资格';

CREATE TABLE aftersale_gift (
  id             BIGINT        NOT NULL PRIMARY KEY,
  aftersale_no   VARCHAR(32)   NOT NULL,
  gift_item_id   BIGINT        NOT NULL COMMENT '赠品订单行 id（item_type = GIFT）',
  promotion_id   BIGINT        NOT NULL DEFAULT 0,
  offer_id       BIGINT        NOT NULL,
  title          VARCHAR(255)  NOT NULL DEFAULT '',
  quantity       DECIMAL(18,3) NOT NULL,
  deduct_value   DECIMAL(18,2) NOT NULL COMMENT '不退回时的扣减额 = 下单时原价 × 数量',
  handling       VARCHAR(16)   NOT NULL COMMENT 'RETURN / KEEP_DEDUCT',
  result         VARCHAR(16)   NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / RETURNED / DEDUCTED',
  currency       CHAR(3)       NOT NULL DEFAULT 'USD',
  created_at     DATETIME(3)   NOT NULL,
  updated_at     DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_aftersale_gift (aftersale_no, gift_item_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '售后赠品处理';

CREATE TABLE aftersale_refund_split (
  id            BIGINT        NOT NULL PRIMARY KEY,
  aftersale_no  VARCHAR(32)   NOT NULL,
  item_id       BIGINT        NOT NULL COMMENT '子单级（运费、运费优惠、运费税）为 0',
  component     VARCHAR(32)   NOT NULL COMMENT 'AmountComponent',
  source_id     VARCHAR(64)   NOT NULL DEFAULT '' COMMENT '活动 / 券 ID（同 order_amount_detail.source_id）',
  bearer        VARCHAR(16)   NULL     COMMENT 'PLATFORM / SELLER',
  amount        DECIMAL(18,2) NOT NULL COMMENT '带符号：原价与税为正，优惠为负；同一行求和 = 该行同意金额',
  currency      CHAR(3)       NOT NULL DEFAULT 'USD',
  created_at    DATETIME(3)   NOT NULL,
  KEY idx_aftersale (aftersale_no, item_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '退款金额按订单金额明细的拆分，进入退款中时生成';

CREATE TABLE aftersale_log (
  id               BIGINT        NOT NULL PRIMARY KEY,
  aftersale_no     VARCHAR(32)   NOT NULL,
  actor_type       VARCHAR(16)   NOT NULL COMMENT 'BUYER / SELLER / PLATFORM / SYSTEM',
  actor_id         BIGINT        NULL,
  action           VARCHAR(32)   NOT NULL COMMENT 'AftersaleAction',
  from_status      VARCHAR(32)   NULL,
  to_status        VARCHAR(32)   NULL,
  content          VARCHAR(2000) NULL,
  proposed_amount  DECIMAL(18,2) NULL,
  visible_to_buyer TINYINT       NOT NULL DEFAULT 1,
  created_at       DATETIME(3)   NOT NULL,
  KEY idx_aftersale_time (aftersale_no, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '协商记录与状态流转';

CREATE TABLE aftersale_evidence (
  id            BIGINT       NOT NULL PRIMARY KEY,
  aftersale_no  VARCHAR(32)  NOT NULL,
  log_id        BIGINT       NULL,
  uploader_type VARCHAR(16)  NOT NULL COMMENT 'BUYER / SELLER / PLATFORM',
  file_key      VARCHAR(255) NOT NULL COMMENT '对象存储 key，访问用短时签名 URL',
  mime_type     VARCHAR(64)  NOT NULL,
  created_at    DATETIME(3)  NOT NULL,
  KEY idx_aftersale (aftersale_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '凭证图片与视频';

CREATE TABLE return_shipment (
  id                     BIGINT        NOT NULL PRIMARY KEY,
  aftersale_no           VARCHAR(32)   NOT NULL,
  method                 VARCHAR(16)   NOT NULL COMMENT 'PREPAID_LABEL / QR_CODE / BUYER_SELF',
  package_no             VARCHAR(32)   NULL     COMMENT '履约退货包裹号',
  carrier_code           VARCHAR(32)   NULL,
  tracking_no            VARCHAR(64)   NULL,
  label_id               VARCHAR(64)   NULL,
  label_url              VARCHAR(512)  NULL,
  qr_code_url            VARCHAR(512)  NULL,
  label_fee              DECIMAL(18,2) NULL,
  charge_buyer           TINYINT       NOT NULL DEFAULT 0 COMMENT '1 = 面单费从退款扣除（买家责任）',
  label_expires_at       DATETIME(3)   NULL,
  currency               CHAR(3)       NOT NULL DEFAULT 'USD',
  ship_by                DATETIME(3)   NULL     COMMENT '寄回截止（批准后 30 天）',
  shipped_at             DATETIME(3)   NULL     COMMENT '承运商首扫或买家提交运单',
  signed_at              DATETIME(3)   NULL,
  signed_zip             VARCHAR(10)   NULL,
  in_transit_deadline_at DATETIME(3)   NULL,
  inspect_result         VARCHAR(16)   NULL,
  inspect_remark         VARCHAR(1000) NULL,
  inspector_id           BIGINT        NULL,
  inspected_at           DATETIME(3)   NULL,
  label_voided           TINYINT       NOT NULL DEFAULT 0,
  created_at             DATETIME(3)   NOT NULL,
  updated_at             DATETIME(3)   NOT NULL,
  version                INT           NOT NULL DEFAULT 0,
  UNIQUE KEY uk_aftersale (aftersale_no),
  KEY idx_tracking (carrier_code, tracking_no),
  KEY idx_in_transit (in_transit_deadline_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '退货物流与验收';

CREATE TABLE aftersale_reason (
  code                  VARCHAR(32)  NOT NULL PRIMARY KEY,
  name                  VARCHAR(64)  NOT NULL,
  applicable_types      JSON         NOT NULL COMMENT '适用的售后类型数组',
  applicable_item_types JSON         NOT NULL COMMENT '适用的行类型',
  responsibility        VARCHAR(16)  NOT NULL COMMENT 'BUYER / SELLER',
  require_evidence      TINYINT      NOT NULL DEFAULT 0,
  buyer_selectable      TINYINT      NOT NULL DEFAULT 1 COMMENT '0 = 系统建单专用',
  sort_no               INT          NOT NULL DEFAULT 0,
  enabled               TINYINT      NOT NULL DEFAULT 1,
  created_at            DATETIME(3)  NOT NULL,
  updated_at            DATETIME(3)  NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '申请原因配置';

-- 退货原因字典（一期）+ 设计示例数据的合并；MISSING_ITEM / WRONG_ITEM / PACKAGE_LOST 取两处的并集
INSERT INTO aftersale_reason (code, name, applicable_types, applicable_item_types, responsibility, require_evidence, buyer_selectable, sort_no, enabled, created_at, updated_at) VALUES
 ('NO_LONGER_NEEDED',   'No longer needed',                     '["RETURN_REFUND"]', '["GOODS"]', 'BUYER',  0, 1, 10, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('ORDERED_BY_MISTAKE', 'Ordered by mistake',                   '["RETURN_REFUND"]', '["GOODS"]', 'BUYER',  0, 1, 20, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('BETTER_PRICE',       'Found a better price',                 '["RETURN_REFUND"]', '["GOODS"]', 'BUYER',  0, 1, 30, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('ARRIVED_LATE',       'Arrived too late',                     '["RETURN_REFUND"]', '["GOODS"]', 'SELLER', 0, 1, 40, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('DEFECTIVE',          'Defective or doesn''t work',           '["RETURN_REFUND","RESHIP","REFUND_ONLY_SHIPPED"]', '["GOODS"]', 'SELLER', 1, 1, 50, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('DAMAGED_IN_SHIPPING','Damaged in shipping',                  '["RETURN_REFUND","RESHIP"]', '["GOODS"]', 'SELLER', 1, 1, 60, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('NOT_AS_DESCRIBED',   'Not as described',                     '["RETURN_REFUND"]', '["GOODS"]', 'SELLER', 1, 1, 70, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('WRONG_ITEM',         'Wrong item was sent',                  '["RETURN_REFUND","RESHIP"]', '["GOODS"]', 'SELLER', 1, 1, 80, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('MISSING_ITEM',       'Missing item or parts',                '["REFUND_ONLY_SHIPPED","RESHIP"]', '["GOODS"]', 'SELLER', 1, 1, 90, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('NOT_RECEIVED',       'Package not received',                 '["REFUND_ONLY_SHIPPED","RESHIP"]', '["GOODS"]', 'SELLER', 0, 0, 100, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('PACKAGE_LOST',       'Package lost in transit',              '["REFUND_ONLY_SHIPPED","RESHIP"]', '["GOODS"]', 'SELLER', 0, 0, 110, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('CHANGED_MIND',       'Changed my mind',                      '["REFUND_ONLY_UNSHIPPED"]', '["GOODS"]', 'BUYER',  0, 1, 120, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('BUYER_CANCEL',       'Order canceled by customer',           '["REFUND_ONLY_UNSHIPPED"]', '["GOODS","GIFT","SERVICE"]', 'BUYER',  0, 0, 200, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('OPS_CANCEL',         'Order canceled by customer service',   '["REFUND_ONLY_UNSHIPPED"]', '["GOODS","GIFT","SERVICE"]', 'BUYER',  0, 0, 210, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('EARLY_FRAUD_WARNING','Payment flagged by the card issuer',   '["REFUND_ONLY_UNSHIPPED"]', '["GOODS","GIFT","SERVICE"]', 'BUYER',  0, 0, 220, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('SHIPMENT_DELAY',     'Order couldn''t ship on time',         '["REFUND_ONLY_UNSHIPPED"]', '["GOODS","GIFT","SERVICE"]', 'SELLER', 0, 0, 230, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('OUT_OF_STOCK',       'Out of stock',                         '["REFUND_ONLY_UNSHIPPED"]', '["GOODS","GIFT","SERVICE"]', 'SELLER', 0, 0, 240, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('RETURN_TO_SENDER',   'Package returned to sender',           '["REFUND_ONLY_SHIPPED"]', '["GOODS","GIFT"]', 'BUYER',  0, 0, 250, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('PRODUCT_RECALL',     'Product recall',                       '["REFUND_ONLY_UNSHIPPED","REFUND_ONLY_SHIPPED","RESHIP"]', '["GOODS","GIFT"]', 'SELLER', 0, 0, 260, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('SERVICE_NOT_NEEDED', 'Service no longer needed',             '["REFUND_ONLY_UNSHIPPED"]', '["SERVICE"]', 'BUYER',  0, 1, 300, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('SITE_NOT_READY',     'Site not ready for installation',      '["REFUND_ONLY_UNSHIPPED"]', '["SERVICE"]', 'BUYER',  1, 1, 310, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('INSTALL_QUALITY',    'Installation quality issue',           '["REFUND_ONLY_SHIPPED"]',   '["SERVICE"]', 'SELLER', 1, 1, 320, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
 ('OTHER',              'Other',                                '["REFUND_ONLY_SHIPPED"]',   '["GOODS"]', 'BUYER',  1, 1, 400, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));

CREATE TABLE aftersale_timeout_config (
  aftersale_type   VARCHAR(32) NOT NULL DEFAULT '*' COMMENT 'AftersaleType；* 表示所有类型',
  node             VARCHAR(32) NOT NULL COMMENT '与 AftersaleStatus 对应',
  sub_node         VARCHAR(32) NOT NULL DEFAULT '*',
  timeout_minutes  INT         NOT NULL,
  timeout_action   VARCHAR(32) NOT NULL COMMENT 'AUTO_APPROVE / CLOSE / AUTO_INSPECT_PASS / TRANSFER_TO_CS / ALERT',
  updated_by       BIGINT      NULL,
  updated_at       DATETIME(3) NOT NULL,
  PRIMARY KEY (aftersale_type, node, sub_node)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '各节点超时时长与动作，管理后台可改';

-- 设计“超时自动处理”默认值；RECEIVED 的 4320 分钟按 3 个工作日（America/Los_Angeles）计
INSERT INTO aftersale_timeout_config (aftersale_type, node, sub_node, timeout_minutes, timeout_action, updated_at) VALUES
 ('*', 'WAIT_SELLER_AUDIT',   '*',           1440,  'ALERT',             UTC_TIMESTAMP(3)),
 ('*', 'WAIT_SELLER_AUDIT',   'LOST_CHOICE', 4320,  'AUTO_APPROVE',      UTC_TIMESTAMP(3)),
 ('*', 'WAIT_BUYER_RETURN',   '*',           43200, 'CLOSE',             UTC_TIMESTAMP(3)),
 ('*', 'WAIT_SELLER_RECEIVE', 'IN_TRANSIT',  20160, 'TRANSFER_TO_CS',    UTC_TIMESTAMP(3)),
 ('*', 'WAIT_SELLER_RECEIVE', 'RECEIVED',    4320,  'AUTO_INSPECT_PASS', UTC_TIMESTAMP(3)),
 ('*', 'REJECTED',            '*',           10080, 'CLOSE',             UTC_TIMESTAMP(3)),
 ('*', 'INTERCEPTING',        '*',           120,   'TRANSFER_TO_CS',    UTC_TIMESTAMP(3));

CREATE TABLE aftersale_request (
  request_key   VARCHAR(128) NOT NULL PRIMARY KEY COMMENT '操作 + requestId，或系统建单的业务键（如 CANCEL:{requestNo}）',
  aftersale_no  VARCHAR(32)  NULL,
  created_at    DATETIME(3)  NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '写接口与系统建单幂等登记';
