-- 归属：settlement。商家出账（资金与结算 §4、§6，变更 iteration-5 #1064）：放款暂停、结算单、人工调账。
CREATE TABLE settle_hold (
  id              BIGINT       NOT NULL PRIMARY KEY,
  hold_type       VARCHAR(16)  NOT NULL COMMENT 'AFTERSALE 售后处理中 / DISPUTE 拒付',
  ref_no          VARCHAR(32)  NOT NULL COMMENT '售后单号 / 拒付单号',
  order_no        VARCHAR(32)  NOT NULL DEFAULT '' COMMENT '售后按子单暂停',
  parent_order_no VARCHAR(32)  NOT NULL DEFAULT '' COMMENT '拒付按父单暂停',
  created_at      DATETIME(3)  NOT NULL,
  released_at     DATETIME(3)  NULL COMMENT '为空即暂停中',
  release_reason  VARCHAR(255) NULL,
  released_by     BIGINT       NULL COMMENT '运营手动解除时的操作人',
  UNIQUE KEY uk_ref (hold_type, ref_no),
  KEY idx_order (order_no, released_at),
  KEY idx_parent (parent_order_no, released_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '放款暂停：有未解除记录的订单不进结算单';

CREATE TABLE settle_bill (
  id              BIGINT        NOT NULL PRIMARY KEY,
  bill_no         VARCHAR(32)   NOT NULL,
  seller_id       BIGINT        NOT NULL,
  source          VARCHAR(16)   NOT NULL COMMENT 'MONTHLY 每月自动 / MANUAL 运营手动',
  period_start    DATE          NOT NULL COMMENT '本单最早一笔的可放款日（站点业务时区）',
  period_end      DATE          NOT NULL COMMENT '截止日（含）',
  entry_count     INT           NOT NULL,
  sale_amount     DECIMAL(18,2) NOT NULL,
  refund_amount   DECIMAL(18,2) NOT NULL COMMENT '退款与拒付冲回，负数',
  commission      DECIMAL(18,2) NOT NULL,
  other_fee       DECIMAL(18,2) NOT NULL COMMENT '正数为商家承担，负数为补给商家',
  adjustment      DECIMAL(18,2) NOT NULL DEFAULT 0,
  net_amount      DECIMAL(18,2) NOT NULL COMMENT '= sale + refund + adjustment − commission − other_fee，恒为正',
  currency        CHAR(3)       NOT NULL,
  status          VARCHAR(16)   NOT NULL COMMENT 'CREATED 待付款 / PAID 已付款 / VOID 已作废（清分退回待结算）',
  paid_on         DATE          NULL COMMENT '线下付款日期',
  pay_reference   VARCHAR(64)   NULL COMMENT '银行回单号等付款凭证号',
  closed_by       BIGINT        NULL COMMENT '登记付款或作废的操作人',
  close_reason    VARCHAR(255)  NULL,
  created_by      BIGINT        NOT NULL DEFAULT 0 COMMENT '0 为定时任务',
  created_at      DATETIME(3)   NOT NULL,
  updated_at      DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_bill_no (bill_no),
  KEY idx_seller (seller_id, period_end),
  KEY idx_status (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '商家结算单';

CREATE TABLE settle_adjustment (
  id             BIGINT        NOT NULL PRIMARY KEY,
  adjustment_no  VARCHAR(32)   NOT NULL,
  seller_id      BIGINT        NOT NULL,
  amount         DECIMAL(18,2) NOT NULL COMMENT '正数补给商家，负数向商家收取',
  currency       CHAR(3)       NOT NULL,
  reason         VARCHAR(500)  NOT NULL,
  status         VARCHAR(16)   NOT NULL COMMENT 'PENDING_APPROVAL / APPROVED / REJECTED',
  created_by     BIGINT        NOT NULL,
  reviewed_by    BIGINT        NULL COMMENT '须与创建人不同',
  created_at     DATETIME(3)   NOT NULL,
  updated_at     DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_no (adjustment_no),
  KEY idx_seller (seller_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '人工调账，双人复核';
