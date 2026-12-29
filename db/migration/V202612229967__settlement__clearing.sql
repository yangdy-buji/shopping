-- 归属：settlement。多商家清分（资金与结算 §3、§5、§6，变更 iteration-5 #1063）：扣点规则、清分明细，收入台账记合作模式与联营成本。
CREATE TABLE commission_rule (
  id              BIGINT        NOT NULL PRIMARY KEY,
  scope_type      VARCHAR(16)   NOT NULL COMMENT 'PLATFORM / CATEGORY / SELLER / OFFER，优先级 OFFER > SELLER > CATEGORY > PLATFORM',
  scope_id        BIGINT        NOT NULL DEFAULT 0 COMMENT 'PLATFORM 为 0',
  rate            DECIMAL(6,4)  NOT NULL COMMENT '0.1000 = 10%',
  min_fee         DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '每件最低佣金',
  include_freight TINYINT       NOT NULL DEFAULT 1 COMMENT '运费是否计佣金',
  effective_from  DATETIME(3)   NOT NULL,
  effective_to    DATETIME(3)   NULL,
  version         INT           NOT NULL DEFAULT 1,
  status          VARCHAR(16)   NOT NULL COMMENT 'ACTIVE / RETIRED',
  created_by      BIGINT        NOT NULL,
  created_at      DATETIME(3)   NOT NULL,
  KEY idx_scope (scope_type, scope_id, status, effective_from)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '扣点（佣金）规则，生效后不改，只新增版本';

CREATE TABLE settle_entry (
  id                      BIGINT        NOT NULL PRIMARY KEY,
  entry_no                VARCHAR(32)   NOT NULL,
  seller_id               BIGINT        NOT NULL,
  order_no                VARCHAR(32)   NOT NULL DEFAULT '',
  parent_order_no         VARCHAR(32)   NOT NULL DEFAULT '',
  item_id                 BIGINT        NOT NULL DEFAULT 0 COMMENT '运费与非订单行清分为 0',
  entry_type              VARCHAR(24)   NOT NULL COMMENT 'SALE 销售 / REFUND 退款 / DEDUCTION 退款时归商家的扣款（买家付的退货面单费、赠品款、上架费）/ FEE 平台代购的面单费 / COMPENSATION 商家承担的赔付 / DISPUTE 拒付败诉未发货冲回',
  biz_no                  VARCHAR(32)   NOT NULL COMMENT '子单号 / 退款单号 / 包裹号 / 赔付单号，对账单展示用',
  source_event_id         VARCHAR(64)   NOT NULL COMMENT '来源事件 eventId，幂等键',
  seller_income           DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '商家收入（带符号）',
  platform_subsidy        DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '平台出资的优惠，正数为补贴，只统计',
  commission              DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '正数为收取，负数为退还',
  other_fee               DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '正数为商家承担，负数为补给商家',
  seller_amount           DECIMAL(18,2) NOT NULL COMMENT '= seller_income − commission − other_fee',
  commission_rate         DECIMAL(6,4)  NOT NULL DEFAULT 0 COMMENT '支付时生效的费率快照；运费不计佣金时为 0',
  commission_rule_id      BIGINT        NULL,
  commission_rule_version INT           NULL,
  currency                CHAR(3)       NOT NULL,
  status                  VARCHAR(16)   NOT NULL COMMENT 'PENDING / HELD / SETTLEABLE / SETTLED',
  settle_at               DATETIME(3)   NULL COMMENT '可放款时点：签收 + settlement.release-days；未签收为空',
  hold_reason             VARCHAR(32)   NULL,
  bill_no                 VARCHAR(32)   NULL,
  version                 INT           NOT NULL DEFAULT 0,
  created_at              DATETIME(3)   NOT NULL,
  updated_at              DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_entry_no (entry_no),
  UNIQUE KEY uk_source (source_event_id, entry_type, item_id),
  KEY idx_biz (entry_type, biz_no),
  KEY idx_seller_status (seller_id, status, settle_at),
  KEY idx_status_settle (status, settle_at),
  KEY idx_order (order_no),
  KEY idx_bill (bill_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '清分明细';

ALTER TABLE ledger_revenue_recognition
  ADD COLUMN cooperation_mode VARCHAR(16)   NOT NULL DEFAULT 'SELF' COMMENT '订单快照：SELF / CONSIGNMENT / MARKETPLACE',
  ADD COLUMN cost_booked      DECIMAL(18,2) NOT NULL DEFAULT 0 COMMENT '联营：已记入 CONSIGNMENT_COGS 的应付商家净额';
