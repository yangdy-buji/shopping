-- 归属：report（一期收尾切片 O，变更 iteration-4 #383）。库存每日对账（库存与仓储“对账”，report.inventory-recon）：
--   LEDGER    ：stock 当前四个数量 = stock_log 各 delta 累加（逐 offer × 仓）
--   LOCKED    ：Σ stock.locked = 待支付子单（WAIT_PAY）商品与赠品行数量合计（逐 offer）
--   COMMITTED ：Σ stock.committed = 未出库发货单未发数量合计（逐 offer × 仓）
-- 同一只读一致性快照内取数；LEDGER 差异当日即确认，LOCKED / COMMITTED 连续两个业务日出现同一键才确认告警（排除售后拦截后待退款等在途窗口）。
-- 重跑同一业务日先删后写（本模块自有表），不改其他模块的表。
CREATE TABLE inventory_recon_diff (
  id            BIGINT         NOT NULL PRIMARY KEY,
  business_day  DATE           NOT NULL COMMENT '对账业务日（America/Los_Angeles）',
  check_type    VARCHAR(16)    NOT NULL COMMENT 'LEDGER / LOCKED / COMMITTED',
  offer_id      BIGINT         NOT NULL,
  warehouse_id  BIGINT         NOT NULL DEFAULT 0 COMMENT 'LOCKED 按 offer 汇总，记 0',
  expected      DECIMAL(18,3)  NOT NULL COMMENT '基准（流水累加 / 待支付订单 / 未出库发货单）',
  actual        DECIMAL(18,3)  NOT NULL COMMENT '库存当前值',
  detail        VARCHAR(255)   NOT NULL DEFAULT '' COMMENT 'LEDGER 时列出不一致的数量列',
  confirmed     TINYINT        NOT NULL DEFAULT 0 COMMENT '1 = 已确认（告警、计入待办）',
  status        VARCHAR(16)    NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN / RESOLVED / IGNORED',
  created_at    DATETIME(3)    NOT NULL,
  updated_at    DATETIME(3)    NOT NULL,
  UNIQUE KEY uk_day_type_key (business_day, check_type, offer_id, warehouse_id),
  KEY idx_status (status, confirmed)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '库存每日对账差异（报表模块）';
