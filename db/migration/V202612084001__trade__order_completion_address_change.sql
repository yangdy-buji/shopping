-- 归属：trade（交易“订单完成判定”“付款后改收货地址”“付款后取消”；专题“交易状态机与钱货一致性”§3、§7、§8）。
-- 迭代 3 切片 4：
--   auto_complete_hold：自动完成暂停原因（设计 DDL 原样；reason 取值与 AutoCompleteHoldReason 一致）；
--   order_address_change：改地址变更记录（设计 DDL；refund_status 由差额退款结果回写）；
--   trade_order 追加 outbound_at（首个包裹出库时间，来自履约 PackageShipped，改地址 / 付款后取消的“已出库”判定）、
--     cancel_request_no / cancel_requested_at / cancel_reason（付款后取消请求的幂等与展示，变更 iteration-3 #101）；
--   trade_consistency_diff：钱货互锁禁止组合巡检结果（设计放在报表模块 consistency_diff，变更 iteration-3 #106）。

CREATE TABLE auto_complete_hold (
  order_no    VARCHAR(32)  NOT NULL,
  reason      VARCHAR(24)  NOT NULL COMMENT 'AFTERSALE / LOGISTICS_EXCEPTION / RETURN_TO_SENDER / SERVICE_PENDING / PACKAGE_LOST / DISPUTE',
  biz_no      VARCHAR(32)  NOT NULL DEFAULT '' COMMENT '售后单号、包裹号、拒付号等；无则空串',
  created_at  DATETIME(3)  NOT NULL,
  PRIMARY KEY (order_no, reason, biz_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '自动完成暂停原因：任一存在即暂停，全部删除才恢复计时；子单待发货时也可预置';

CREATE TABLE order_address_change (
  id                BIGINT          NOT NULL PRIMARY KEY,
  change_no         VARCHAR(32)     NOT NULL COMMENT '变更单号，亦作差额退款的 bizNo',
  parent_order_no   VARCHAR(32)     NOT NULL,
  request_id        VARCHAR(80)     NOT NULL COMMENT '幂等键（买家 / 运营各自加前缀）',
  from_version      INT             NOT NULL,
  to_version        INT             NOT NULL,
  old_receiver_enc  VARBINARY(2048) NOT NULL COMMENT '旧收货信息，应用层 AES-GCM 加密',
  new_receiver_enc  VARBINARY(2048) NOT NULL,
  old_state         CHAR(2)         NOT NULL,
  new_state         CHAR(2)         NOT NULL,
  fee_diffs         JSON            NOT NULL COMMENT '各子单 {orderNo, freightDiff, shippingPromoDiff, taxDiff, feeDiff}，负数为减少',
  refund_amount     DECIMAL(18,2)   NOT NULL DEFAULT 0,
  refund_no         VARCHAR(32)     NULL,
  refund_status     VARCHAR(16)     NOT NULL DEFAULT 'NONE' COMMENT 'NONE / PROCESSING / SUCCEEDED / FAILED',
  risk_verdict      VARCHAR(16)     NOT NULL COMMENT 'ALLOW / CHALLENGE（已通过）',
  risk_reasons      JSON            NULL,
  operator_type     VARCHAR(16)     NOT NULL COMMENT 'BUYER / OPS',
  operator_id       BIGINT          NOT NULL,
  channel           VARCHAR(16)     NOT NULL COMMENT 'WEB / APP / ADMIN',
  reason            VARCHAR(255)    NULL     COMMENT '运营代改必填',
  currency          CHAR(3)         NOT NULL DEFAULT 'USD',
  created_at        DATETIME(3)     NOT NULL,
  updated_at        DATETIME(3)     NOT NULL,
  UNIQUE KEY uk_change_no (change_no),
  UNIQUE KEY uk_request (request_id),
  KEY idx_parent (parent_order_no, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '收货地址变更记录';

ALTER TABLE trade_order
  ADD COLUMN outbound_at         DATETIME(3) NULL COMMENT '首个包裹出库时间（履约 PackageShipped）' AFTER shipped_at,
  ADD COLUMN cancel_request_no   VARCHAR(40) NULL COMMENT '付款后取消请求号（OrderCancelRequested.requestNo），非空即已有取消请求' AFTER close_reason,
  ADD COLUMN cancel_requested_at DATETIME(3) NULL AFTER cancel_request_no,
  ADD COLUMN cancel_reason       VARCHAR(32) NULL COMMENT 'CancelRequestReason' AFTER cancel_requested_at;

CREATE TABLE trade_consistency_diff (
  id            BIGINT       NOT NULL PRIMARY KEY,
  business_day  DATE         NOT NULL COMMENT '巡检的业务日（America/Los_Angeles）',
  check_no      INT          NOT NULL COMMENT '禁止组合编号（专题“交易状态机与钱货一致性”§3）',
  order_no      VARCHAR(32)  NOT NULL,
  snapshot      JSON         NOT NULL COMMENT '各维度状态快照（不含个人信息）',
  status        VARCHAR(16)  NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN / RESOLVED / IGNORED',
  created_at    DATETIME(3)  NOT NULL,
  updated_at    DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_day_check_order (business_day, check_no, order_no),
  KEY idx_status (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '钱货互锁禁止组合巡检结果';
