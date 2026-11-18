-- 归属：supply（平台 SPI 计划 S3，设计变更 platform-spi #320–#349）。供应链核心：供应商与连接、货源商品与绑定（键 offer_id）、
-- 采购单与状态机、供应商订单、发货、索赔（S9 才用）、余额流水（S9）、Webhook 收件箱、同步游标、异常工单、类目与承运商映射、取消请求（S6）。
-- 设计：17-供应链「领域模型与数据表」。所有表带 supplier_id（供应商表自身为 id）；外部标识一律字符串 ext_*；不跨模块 join、不建外键，
-- offer、仓、订单、发货单只存 id / 单号。金额 DECIMAL(18,2) + currency CHAR(3)（一期只有 USD）；时间 DATETIME(3) UTC。
-- 连接：connection_id 是运行时连接登记 shop.biz.connections 的键（凭证与连接参数在部署配置里），表里的 credential_ref /
-- webhook_secret_ref 只是展示用的引用名（#321）。

CREATE TABLE supply_supplier (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  code               VARCHAR(32)   NOT NULL COMMENT '供应商编码（后台唯一）',
  name               VARCHAR(128)  NOT NULL,
  provider_code      VARCHAR(32)   NOT NULL COMMENT '货源接入包的提供方 code（如 cj、manual）',
  fulfillment_modes  VARCHAR(64)   NOT NULL COMMENT '逗号分隔：DROPSHIP_TO_CONSUMER / SHIP_TO_WAREHOUSE',
  payment_mode       VARCHAR(32)   NOT NULL COMMENT 'PREPAID_WALLET / PAY_PER_ORDER / CREDIT_TERMS / OFFLINE',
  default_ship_from  CHAR(2)       NOT NULL DEFAULT 'US' COMMENT '发货国家',
  warehouse_id       BIGINT        NULL     COMMENT '供应商虚拟仓（库存 warehouse.type = SUPPLIER）',
  sla_days           INT           NOT NULL DEFAULT 2 COMMENT '受理后承诺发货天数',
  return_address_id  BIGINT        NULL,
  status             VARCHAR(16)   NOT NULL COMMENT 'ACTIVE / SUSPENDED',
  version            INT           NOT NULL DEFAULT 0,
  created_by         BIGINT        NOT NULL DEFAULT 0,
  updated_by         BIGINT        NOT NULL DEFAULT 0,
  created_at         DATETIME(3)   NOT NULL,
  updated_at         DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_supply_supplier_code (code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '供应商（业务意义；同一提供方可对应多个供应商）';

CREATE TABLE supply_connection (
  id                  BIGINT        NOT NULL PRIMARY KEY,
  supplier_id         BIGINT        NOT NULL,
  connection_id       VARCHAR(64)   NOT NULL COMMENT '运行时连接 id（shop.biz.connections 的键），Webhook 路径的 {connectionId}',
  environment         VARCHAR(16)   NOT NULL COMMENT 'SANDBOX / LIVE（与运行时连接登记一致）',
  credential_ref      VARCHAR(255)  NULL     COMMENT '凭证引用名（展示用；实际取值见运行时连接登记）',
  webhook_secret_ref  VARCHAR(255)  NULL     COMMENT 'Webhook 密钥引用名（展示用）',
  settings            JSON          NULL     COMMENT '不含密钥的展示参数',
  qps_limit           INT           NULL,
  daily_budget        INT           NULL,
  status              VARCHAR(16)   NOT NULL COMMENT 'ACTIVE / DISABLED',
  health_status       VARCHAR(16)   NOT NULL COMMENT 'UNKNOWN / UP / ERROR（鉴权失败）/ FROZEN（账号被封）',
  last_health_at      DATETIME(3)   NULL,
  last_error          VARCHAR(255)  NULL     COMMENT '最近错误（分类 + 说明，不含个人信息）',
  last_error_at       DATETIME(3)   NULL,
  version             INT           NOT NULL DEFAULT 0,
  created_by          BIGINT        NOT NULL DEFAULT 0,
  updated_by          BIGINT        NOT NULL DEFAULT 0,
  created_at          DATETIME(3)   NOT NULL,
  updated_at          DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_supply_connection_id (connection_id),
  KEY idx_supply_connection_supplier (supplier_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '供应商连接（一个账号 + 一个环境）';

CREATE TABLE supply_source_product (
  id               BIGINT        NOT NULL PRIMARY KEY,
  supplier_id      BIGINT        NOT NULL,
  ext_product_id   VARCHAR(64)   NOT NULL,
  title            VARCHAR(255)  NOT NULL,
  ext_category_id  VARCHAR(64)   NULL,
  status           VARCHAR(16)   NOT NULL COMMENT 'ACTIVE / DELISTED',
  content_hash     VARCHAR(64)   NULL,
  snapshot_s3_key  VARCHAR(255)  NULL     COMMENT '原始报文快照（对象存储键）',
  attributes       JSON          NULL     COMMENT '供应商专属字段',
  curation_status  VARCHAR(16)   NOT NULL COMMENT 'CANDIDATE / APPROVED / REJECTED / LISTED',
  curation_note    VARCHAR(255)  NULL,
  last_synced_at   DATETIME(3)   NULL,
  version          INT           NOT NULL DEFAULT 0,
  created_by       BIGINT        NOT NULL DEFAULT 0,
  updated_by       BIGINT        NOT NULL DEFAULT 0,
  created_at       DATETIME(3)   NOT NULL,
  updated_at       DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_supply_source_product (supplier_id, ext_product_id),
  KEY idx_supply_source_product_curation (curation_status, updated_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '货源商品';

CREATE TABLE supply_source_variant (
  id                 BIGINT         NOT NULL PRIMARY KEY,
  supplier_id        BIGINT         NOT NULL,
  source_product_id  BIGINT         NOT NULL,
  ext_variant_id     VARCHAR(64)    NOT NULL COMMENT '下单时的 sourceVariantId',
  ext_sku            VARCHAR(64)    NULL,
  options            JSON           NULL,
  weight_g           INT            NULL,
  dims_mm            VARCHAR(32)    NULL     COMMENT '长x宽x高',
  hs_code            VARCHAR(16)    NULL,
  cost_amount        DECIMAL(18,2)  NOT NULL,
  cost_currency      CHAR(3)        NOT NULL,
  status             VARCHAR(16)    NOT NULL COMMENT 'ACTIVE / DELISTED',
  cost_updated_at    DATETIME(3)    NULL     COMMENT '最近一次被采纳的成本报文时间，更早的忽略',
  version            INT            NOT NULL DEFAULT 0,
  created_at         DATETIME(3)    NOT NULL,
  updated_at         DATETIME(3)    NOT NULL,
  UNIQUE KEY uk_supply_source_variant (supplier_id, ext_variant_id),
  KEY idx_supply_source_variant_product (source_product_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '货源变体：成本与物理属性';

CREATE TABLE supply_cost_history (
  id                 BIGINT         NOT NULL PRIMARY KEY,
  supplier_id        BIGINT         NOT NULL,
  source_variant_id  BIGINT         NOT NULL,
  old_amount         DECIMAL(18,2)  NULL,
  new_amount         DECIMAL(18,2)  NOT NULL,
  currency           CHAR(3)        NOT NULL,
  change_ratio       DECIMAL(9,4)   NULL     COMMENT '(新 - 旧) / 旧',
  source             VARCHAR(16)    NOT NULL COMMENT 'WEBHOOK / PULL / IMPORT / PURCHASE',
  ref_key            VARCHAR(128)   NULL     COMMENT '来源键（收件箱 dedup_key、采购单号等）',
  observed_at        DATETIME(3)    NOT NULL,
  created_at         DATETIME(3)    NOT NULL,
  KEY idx_supply_cost_history_variant (source_variant_id, observed_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '货源成本变更历史';

CREATE TABLE supply_source_stock (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  supplier_id        BIGINT        NOT NULL,
  source_variant_id  BIGINT        NOT NULL,
  warehouse_code     VARCHAR(32)   NOT NULL DEFAULT '' COMMENT '供应商仓编码，空 = 不分仓',
  country            CHAR(2)       NOT NULL DEFAULT '',
  available          BIGINT        NOT NULL,
  verified           TINYINT       NOT NULL DEFAULT 1,
  observed_at        DATETIME(3)   NOT NULL,
  version            INT           NOT NULL DEFAULT 0,
  updated_at         DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_supply_source_stock (source_variant_id, warehouse_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '货源按仓库存（只保留最新一条）';

CREATE TABLE supply_sku_binding (
  id                 BIGINT          NOT NULL PRIMARY KEY,
  supplier_id        BIGINT          NOT NULL,
  offer_id           BIGINT          NOT NULL,
  product_id         BIGINT          NOT NULL COMMENT '平台产品 id（同步虚拟仓可售数时库存建行要用，#323）',
  source_variant_id  BIGINT          NOT NULL COMMENT 'supply_source_variant.id',
  pack_qty           INT             NOT NULL DEFAULT 1 COMMENT '平台 1 件 = 货源 pack_qty 件',
  priority           INT             NOT NULL DEFAULT 100 COMMENT '小者优先',
  warehouse_id       BIGINT          NOT NULL COMMENT '该货源对应的供应商虚拟仓',
  stock_cap          DECIMAL(18,3)   NULL     COMMENT '同步到虚拟仓的可售上限，空 = 不设',
  active             TINYINT         NOT NULL DEFAULT 1,
  version            INT             NOT NULL DEFAULT 0,
  created_by         BIGINT          NOT NULL DEFAULT 0,
  updated_by         BIGINT          NOT NULL DEFAULT 0,
  created_at         DATETIME(3)     NOT NULL,
  updated_at         DATETIME(3)     NOT NULL,
  UNIQUE KEY uk_supply_sku_binding (offer_id, supplier_id, source_variant_id),
  KEY idx_supply_sku_binding_variant (source_variant_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '平台商品（offer）↔ 货源变体；只由供应链模块 api 写入';

CREATE TABLE supply_purchase_order (
  id                    BIGINT          NOT NULL PRIMARY KEY,
  po_no                 VARCHAR(40)     NOT NULL COMMENT '采购单号 = 供应商幂等键；换源时为 <首单号>-<序号>',
  root_po_no            VARCHAR(40)     NOT NULL COMMENT '同一发货单首张采购单号',
  delivery_no           VARCHAR(32)     NOT NULL COMMENT '履约发货单号（createForDelivery 的幂等键）',
  route_seq             INT             NOT NULL COMMENT '同一发货单的第几次路由（换源 +1）',
  fulfillment_no        VARCHAR(32)     NOT NULL,
  order_no              VARCHAR(32)     NOT NULL,
  seller_id             BIGINT          NOT NULL,
  supplier_id           BIGINT          NOT NULL,
  provider_code         VARCHAR(32)     NOT NULL,
  connection_id         VARCHAR(64)     NOT NULL,
  biz_code              VARCHAR(64)     NOT NULL,
  warehouse_id          BIGINT          NOT NULL,
  mode                  VARCHAR(32)     NOT NULL COMMENT 'DROPSHIP_TO_CONSUMER / SHIP_TO_WAREHOUSE',
  ship_to_enc           VARBINARY(4096) NOT NULL COMMENT '收件信息密文（AES-GCM，common 数据密钥）',
  ship_to_state         VARCHAR(8)      NULL,
  ship_to_zip3          VARCHAR(3)      NULL,
  address_version       INT             NOT NULL,
  address_change_no     VARCHAR(64)     NULL     COMMENT '最近一次改址请求号（updateShipTo 幂等）',
  status                VARCHAR(24)     NOT NULL,
  expected_total        DECIMAL(18,2)   NOT NULL,
  max_acceptable_total  DECIMAL(18,2)   NOT NULL,
  actual_total          DECIMAL(18,2)   NULL,
  currency              CHAR(3)         NOT NULL,
  adapter_state         JSON            NULL     COMMENT '接入包的续传状态（不透明，原样带回）',
  ext_order_id          VARCHAR(64)     NULL     COMMENT '主供应商订单 id（拆单见 supply_supplier_order）',
  payable               DECIMAL(18,2)   NULL     COMMENT '供应商要求的应付',
  attempt               INT             NOT NULL DEFAULT 0,
  next_attempt_at       DATETIME(3)     NULL     COMMENT '提交循环下次处理时间；空 = 不在循环里（终态或等人工）',
  lease_until           DATETIME(3)     NULL     COMMENT '提交循环认领租约（外部调用期间）',
  last_action           VARCHAR(32)     NULL     COMMENT '最近一次外部动作（SUBMIT / LOOKUP / PAY / CANCEL …）',
  last_error            VARCHAR(255)    NULL,
  reject_code           VARCHAR(32)     NULL,
  promised_ship_by      DATETIME(3)     NULL,
  submitted_at          DATETIME(3)     NULL,
  accepted_at           DATETIME(3)     NULL,
  shipped_at            DATETIME(3)     NULL,
  delivered_at          DATETIME(3)     NULL,
  closed_at             DATETIME(3)     NULL,
  version               INT             NOT NULL DEFAULT 0,
  created_at            DATETIME(3)     NOT NULL,
  updated_at            DATETIME(3)     NOT NULL,
  UNIQUE KEY uk_supply_po_no (po_no),
  UNIQUE KEY uk_supply_po_delivery (delivery_no, route_seq),
  KEY idx_supply_po_due (status, next_attempt_at),
  KEY idx_supply_po_order (order_no),
  KEY idx_supply_po_supplier (supplier_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '采购单';

CREATE TABLE supply_purchase_order_line (
  id                  BIGINT          NOT NULL PRIMARY KEY,
  supplier_id         BIGINT          NOT NULL,
  po_id               BIGINT          NOT NULL,
  line_no             VARCHAR(32)     NOT NULL COMMENT '平台行号 = 订单行 itemId',
  item_id             BIGINT          NOT NULL,
  offer_id            BIGINT          NOT NULL,
  binding_id          BIGINT          NOT NULL,
  source_variant_id   BIGINT          NOT NULL,
  ext_variant_id      VARCHAR(64)     NOT NULL,
  order_qty           INT             NOT NULL COMMENT '平台件数',
  qty                 INT             NOT NULL COMMENT '货源件数 = order_qty × pack_qty',
  expected_unit_cost  DECIMAL(18,2)   NOT NULL,
  actual_unit_cost    DECIMAL(18,2)   NULL,
  currency            CHAR(3)         NOT NULL,
  ext_line_id         VARCHAR(64)     NULL,
  is_supplier_added   TINYINT         NOT NULL DEFAULT 0,
  created_at          DATETIME(3)     NOT NULL,
  UNIQUE KEY uk_supply_po_line (po_id, line_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '采购单行';

CREATE TABLE supply_po_call (
  id           BIGINT        NOT NULL PRIMARY KEY,
  supplier_id  BIGINT        NOT NULL,
  po_id        BIGINT        NOT NULL,
  po_no        VARCHAR(40)   NOT NULL,
  operation    VARCHAR(32)   NOT NULL COMMENT 'SUBMIT / LOOKUP / PAY / GET / CANCEL / UPDATE_ADDRESS',
  outcome      VARCHAR(32)   NOT NULL COMMENT '结果类型或 SpiException 分类',
  detail       VARCHAR(255)  NULL     COMMENT '说明（不含个人信息）',
  created_at   DATETIME(3)   NOT NULL,
  KEY idx_supply_po_call_po (po_id, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '采购单对供应商的调用轨迹（排障与看板）';

CREATE TABLE supply_supplier_order (
  id             BIGINT          NOT NULL PRIMARY KEY,
  supplier_id    BIGINT          NOT NULL,
  po_id          BIGINT          NOT NULL,
  ext_order_id   VARCHAR(64)     NOT NULL,
  ext_parent_id  VARCHAR(64)     NULL,
  raw_status     VARCHAR(64)     NULL,
  status         VARCHAR(24)     NOT NULL COMMENT 'SupplierOrderStatus',
  payable        DECIMAL(18,2)   NULL,
  currency       CHAR(3)         NOT NULL,
  paid_at        DATETIME(3)     NULL,
  pay_txn_id     VARCHAR(64)     NULL,
  version        INT             NOT NULL DEFAULT 0,
  created_at     DATETIME(3)     NOT NULL,
  updated_at     DATETIME(3)     NOT NULL,
  UNIQUE KEY uk_supply_supplier_order (po_id, ext_order_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '供应商侧订单（采购单 1:N，拆单）';

CREATE TABLE supply_shipment (
  id                    BIGINT        NOT NULL PRIMARY KEY,
  supplier_id           BIGINT        NOT NULL,
  po_id                 BIGINT        NOT NULL,
  supplier_order_id     BIGINT        NULL,
  ext_order_id          VARCHAR(64)   NULL,
  ext_carrier_name      VARCHAR(64)   NOT NULL,
  carrier_code          VARCHAR(32)   NULL     COMMENT '平台承运商编码（supply_carrier_mapping），映射不上为空',
  tracking_no           VARCHAR(64)   NOT NULL,
  previous_tracking_no  VARCHAR(64)   NULL,
  status                VARCHAR(16)   NOT NULL COMMENT 'SHIPPED / DELIVERED / REPLACED',
  line_items                 JSON          NULL     COMMENT '[{lineNo, quantity}]，空 = 整单',
  shipped_at            DATETIME(3)   NOT NULL,
  delivered_at          DATETIME(3)   NULL,
  version               INT           NOT NULL DEFAULT 0,
  created_at            DATETIME(3)   NOT NULL,
  updated_at            DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_supply_shipment (po_id, tracking_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '供应商发货（支持运单号替换与部分发货）';

CREATE TABLE supply_claim (
  id                BIGINT          NOT NULL PRIMARY KEY,
  claim_no          VARCHAR(40)     NOT NULL COMMENT '幂等键（= 售后单号）',
  supplier_id       BIGINT          NOT NULL,
  po_id             BIGINT          NOT NULL,
  aftersale_no      VARCHAR(32)     NULL,
  type              VARCHAR(16)     NOT NULL COMMENT 'REFUND / RESHIP / RETURN',
  reason_code       VARCHAR(32)     NOT NULL,
  line_items             JSON            NULL,
  ext_claim_id      VARCHAR(64)     NULL,
  status            VARCHAR(16)     NOT NULL COMMENT 'DRAFT / SUBMITTED / … （S9）',
  requested_amount  DECIMAL(18,2)   NULL,
  settled_amount    DECIMAL(18,2)   NULL,
  currency          CHAR(3)         NOT NULL,
  version           INT             NOT NULL DEFAULT 0,
  created_at        DATETIME(3)     NOT NULL,
  updated_at        DATETIME(3)     NOT NULL,
  UNIQUE KEY uk_supply_claim_no (claim_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '向供应商的索赔（S6 建草稿、S9 提交与跟踪；S3 只建表）';

CREATE TABLE supply_wallet_txn (
  id             BIGINT          NOT NULL PRIMARY KEY,
  supplier_id    BIGINT          NOT NULL,
  connection_id  VARCHAR(64)     NOT NULL,
  ext_txn_id     VARCHAR(64)     NOT NULL,
  type           VARCHAR(32)     NOT NULL,
  amount         DECIMAL(18,2)   NOT NULL,
  currency       CHAR(3)         NOT NULL,
  balance_after  DECIMAL(18,2)   NULL,
  event_time     DATETIME(3)     NOT NULL,
  ref_order      VARCHAR(64)     NULL,
  created_at     DATETIME(3)     NOT NULL,
  updated_at     DATETIME(3)     NOT NULL,
  UNIQUE KEY uk_supply_wallet_txn (connection_id, ext_txn_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '供应商余额流水（S9 对账用；S3 只建表）';

CREATE TABLE supply_inbox (
  id              BIGINT        NOT NULL PRIMARY KEY,
  supplier_id     BIGINT        NOT NULL,
  provider_code   VARCHAR(32)   NOT NULL,
  connection_id   VARCHAR(64)   NOT NULL,
  dedup_key       VARCHAR(128)  NOT NULL COMMENT '接入包验签后给出的去重键',
  topic           VARCHAR(16)   NULL     COMMENT 'EventTopic，不认识为空',
  payload_enc     MEDIUMBLOB    NULL     COMMENT '原始请求体密文（AES-GCM；可能含收件人信息）',
  payload_s3_key  VARCHAR(255)  NULL     COMMENT '预留：超大报文转对象存储时的键（一期不用，#335）',
  payload_size    INT           NOT NULL,
  signature_ok    TINYINT       NOT NULL DEFAULT 1,
  status          VARCHAR(16)   NOT NULL COMMENT 'RECEIVED / PROCESSED / FAILED',
  attempt         INT           NOT NULL DEFAULT 0,
  next_attempt_at DATETIME(3)   NULL,
  received_at     DATETIME(3)   NOT NULL,
  processed_at    DATETIME(3)   NULL,
  error           VARCHAR(255)  NULL,
  version         INT           NOT NULL DEFAULT 0,
  UNIQUE KEY uk_supply_inbox_dedup (connection_id, dedup_key),
  KEY idx_supply_inbox_due (status, next_attempt_at),
  KEY idx_supply_inbox_topic (connection_id, topic, received_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT 'Webhook 收件箱：验签后先写再应答，异步消费';

CREATE TABLE supply_sync_cursor (
  id               BIGINT        NOT NULL PRIMARY KEY,
  supplier_id      BIGINT        NOT NULL,
  connection_id    VARCHAR(64)   NOT NULL,
  job              VARCHAR(64)   NOT NULL,
  cursor_value     VARCHAR(255)  NULL,
  window_from      DATETIME(3)   NULL,
  window_to        DATETIME(3)   NULL,
  last_success_at  DATETIME(3)   NULL,
  version          INT           NOT NULL DEFAULT 0,
  updated_at       DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_supply_sync_cursor (connection_id, job)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '增量同步与对账游标';

CREATE TABLE supply_exception (
  id            BIGINT         NOT NULL PRIMARY KEY,
  supplier_id   BIGINT         NOT NULL DEFAULT 0 COMMENT '0 = 未关联供应商',
  type          VARCHAR(32)    NOT NULL COMMENT 'NEEDS_ACTION / PRICE_ABOVE_MAX / AWAITING_FUNDS / CANCEL_INTERCEPT / CARRIER_UNMAPPED / …',
  ref_type      VARCHAR(16)    NOT NULL COMMENT 'PO / INBOX / CONNECTION / SHIPMENT / BINDING',
  ref_id        VARCHAR(64)    NOT NULL,
  reason_code   VARCHAR(64)    NULL,
  detail        VARCHAR(500)   NULL     COMMENT '不含个人信息',
  open_key      VARCHAR(160)   NULL     COMMENT '未结工单去重键（type:ref_type:ref_id），关闭时置空',
  assignee      BIGINT         NULL,
  status        VARCHAR(16)    NOT NULL COMMENT 'OPEN / CLAIMED / RESOLVED',
  resolution    VARCHAR(32)    NULL     COMMENT 'RETRY / SWITCH_SOURCE / CLOSE / AUTO',
  resolve_note  VARCHAR(500)   NULL,
  sla_due_at    DATETIME(3)    NOT NULL,
  resolved_by   BIGINT         NULL,
  resolved_at   DATETIME(3)    NULL,
  version       INT            NOT NULL DEFAULT 0,
  created_at    DATETIME(3)    NOT NULL,
  updated_at    DATETIME(3)    NOT NULL,
  UNIQUE KEY uk_supply_exception_open (open_key),
  KEY idx_supply_exception_status (status, sla_due_at),
  KEY idx_supply_exception_ref (ref_type, ref_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '供应链异常工单';

CREATE TABLE supply_category_mapping (
  id                    BIGINT        NOT NULL PRIMARY KEY,
  supplier_id           BIGINT        NOT NULL,
  ext_category_id       VARCHAR(64)   NOT NULL,
  platform_category_id  BIGINT        NULL,
  blocked               TINYINT       NOT NULL DEFAULT 0 COMMENT '禁售类目',
  version               INT           NOT NULL DEFAULT 0,
  created_at            DATETIME(3)   NOT NULL,
  updated_at            DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_supply_category_mapping (supplier_id, ext_category_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '供应商类目 → 平台类目与禁售';

CREATE TABLE supply_carrier_mapping (
  id                BIGINT        NOT NULL PRIMARY KEY,
  supplier_id       BIGINT        NOT NULL,
  ext_carrier_name  VARCHAR(64)   NOT NULL COMMENT '规范化（去首尾空白、小写）后的供应商承运商名称',
  carrier_code      VARCHAR(32)   NOT NULL COMMENT '平台承运商编码',
  active            TINYINT       NOT NULL DEFAULT 1,
  version           INT           NOT NULL DEFAULT 0,
  created_by        BIGINT        NOT NULL DEFAULT 0,
  updated_by        BIGINT        NOT NULL DEFAULT 0,
  created_at        DATETIME(3)   NOT NULL,
  updated_at        DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_supply_carrier_mapping (supplier_id, ext_carrier_name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '供应商承运商名称 → 平台承运商编码（评审页 B9）';

CREATE TABLE supply_cancel_request (
  id           BIGINT        NOT NULL PRIMARY KEY,
  supplier_id  BIGINT        NOT NULL,
  request_no   VARCHAR(40)   NOT NULL COMMENT '履约的拦截请求号（售后单号）',
  po_no        VARCHAR(40)   NOT NULL,
  delivery_no  VARCHAR(32)   NOT NULL,
  line_items        JSON          NOT NULL COMMENT '[{itemId, quantity}]',
  status       VARCHAR(16)   NOT NULL COMMENT 'PENDING / SUCCEEDED / FAILED',
  detail       VARCHAR(255)  NULL,
  resolved_at  DATETIME(3)   NULL,
  version      INT           NOT NULL DEFAULT 0,
  created_at   DATETIME(3)   NOT NULL,
  updated_at   DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_supply_cancel_request (request_no),
  KEY idx_supply_cancel_request_po (po_no, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '采购单取消请求（S6 经 PurchaseOrderApi.requestCancel 发起）';
