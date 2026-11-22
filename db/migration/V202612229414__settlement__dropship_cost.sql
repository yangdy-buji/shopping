-- 归属：settlement。直发成本入账（平台 SPI 计划 S7，设计变更 platform-spi #897–#903；评审页 B6：直发订单按采购单实际成本个别计价，发货时确认成本）。
-- 供应链的采购单实付（SupplierCostIncurred）与履约的直发包裹出库（PackageShipped，biz_code = dropship.*）到达先后不定，两边各自先落暂存表，
-- 后到的一方按发货单（delivery_no）配对出凭证 COGS / 包裹号：借 DROPSHIP_COGS，贷 SUPPLIER_PREPAID（预充值）或 PURCHASE_PAYABLE（其余付款方式）。
-- 索赔结果（SupplierClaimSettled）同样先暂存，退回余额 / 应收的冲减 DROPSHIP_COGS。开关 settlement.dropship-cost 关闭时只暂存、不出凭证，
-- 打开后由补记接口按暂存补出（来源键与实时路径相同，幂等）。凭证仍以 ledger_journal / ledger_posting 为准。

CREATE TABLE ledger_supplier_cost (
  id               BIGINT        NOT NULL PRIMARY KEY,
  po_no            VARCHAR(40)   NOT NULL COMMENT '采购单号（供应链）',
  delivery_no      VARCHAR(32)   NOT NULL COMMENT '发货单号（履约），与包裹配对的键',
  order_no         VARCHAR(32)   NOT NULL COMMENT '子单号',
  seller_id        BIGINT        NOT NULL,
  supplier_id      BIGINT        NOT NULL,
  payment_mode     VARCHAR(24)   NOT NULL DEFAULT '' COMMENT 'PREPAID_WALLET / PAY_PER_ORDER / CREDIT_TERMS / OFFLINE；旧事件为空串',
  biz_code         VARCHAR(64)   NOT NULL DEFAULT '',
  amount           DECIMAL(18,2) NOT NULL COMMENT '采购单实付（actualTotal）',
  currency         CHAR(3)       NOT NULL,
  line_items         JSON          NOT NULL COMMENT '[{itemId, offerId, quantity, unitCost}]，平台件数与平台每件成本',
  source_event_id  VARCHAR(64)   NOT NULL,
  incurred_at      DATETIME(3)   NOT NULL COMMENT '受理时间（事件 occurredAt）',
  created_at       DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_po_no (po_no),
  KEY idx_delivery (delivery_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '直发采购单实付暂存（S7）';

CREATE TABLE ledger_dropship_package (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  package_no         VARCHAR(32)   NOT NULL,
  delivery_no        VARCHAR(32)   NOT NULL,
  order_no           VARCHAR(32)   NOT NULL,
  parent_order_no    VARCHAR(32)   NOT NULL DEFAULT '',
  biz_code           VARCHAR(64)   NOT NULL DEFAULT '',
  line_items           JSON          NOT NULL COMMENT '[{itemId, quantity}]，本包裹的订单行与平台件数',
  shipped_at         DATETIME(3)   NOT NULL,
  posted_po_no       VARCHAR(40)   NULL     COMMENT '出凭证时配对的采购单',
  posted_amount      DECIMAL(18,2) NULL     COMMENT '本包裹确认的成本（拆包按行累计分摊，补齐全部件数的包裹吃尾差）',
  posted_journal_no  VARCHAR(32)   NULL     COMMENT '金额为 0 时为空',
  posted_at          DATETIME(3)   NULL     COMMENT '已配对确认成本的时间；为空 = 待配对',
  created_at         DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_package_no (package_no),
  KEY idx_delivery (delivery_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '直发包裹出库暂存（S7）';

CREATE TABLE ledger_supplier_claim (
  id                 BIGINT        NOT NULL PRIMARY KEY,
  claim_no           VARCHAR(40)   NOT NULL,
  po_no              VARCHAR(40)   NOT NULL DEFAULT '',
  order_no           VARCHAR(32)   NOT NULL DEFAULT '',
  aftersale_no       VARCHAR(40)   NOT NULL DEFAULT '',
  supplier_id        BIGINT        NOT NULL,
  settlement_type    VARCHAR(24)   NOT NULL COMMENT 'REFUND_TO_BALANCE / RECEIVABLE / RESHIP / REJECTED',
  amount             DECIMAL(18,2) NOT NULL DEFAULT 0,
  currency           CHAR(3)       NOT NULL DEFAULT 'USD',
  biz_code           VARCHAR(64)   NOT NULL DEFAULT '',
  source_event_id    VARCHAR(64)   NOT NULL,
  settled_at         DATETIME(3)   NOT NULL,
  posted_journal_no  VARCHAR(32)   NULL,
  posted_at          DATETIME(3)   NULL     COMMENT '已处理（出凭证或无需凭证）的时间；为空 = 待补记',
  created_at         DATETIME(3)   NOT NULL,
  updated_at         DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_claim_no (claim_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '供应商索赔结果暂存（S7）';

CREATE TABLE ledger_dropship_delivery (
  delivery_no  VARCHAR(32)  NOT NULL PRIMARY KEY,
  created_at   DATETIME(3)  NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '直发成本配对的发货单锁行（S7）：两个监听器先 upsert 并锁本行再读写暂存，避免两边同时到达都没出凭证';
