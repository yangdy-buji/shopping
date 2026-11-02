-- 归属：report。迭代 4 切片 1 报表与对账（用户决定 #4：report 模块跨模块只读例外；变更 iteration-4 #20–#39）。
--   consistency_diff：钱货互锁禁止组合巡检结果（专题“交易状态机与钱货一致性”§7 设计表名；巡检从交易模块迁来，补齐组合 2、7、8、10）。
--     与交易的 trade_consistency_diff 列兼容；已有记录在本迁移中复制过来。trade_consistency_diff 保留不删（前向兼容：
--     N−1 版本的交易任务在滚动发布期间仍可写入旧表），新版本不再读写旧表，确认无回滚需要后另行删除。
--   amount_check_diff：金额一致性巡检差异（专题“价格与金额一致性”§7 AmountCheckJob；设计在支付模块，因需跨模块数据放报表模块，变更 #22）。
--   recon_daily_summary：每日对账差异汇总快照（巡检差异、金额差异、税务补算差异、事件发布登记未完成数），用于“连续零差异天数”。

CREATE TABLE consistency_diff (
  id            BIGINT       NOT NULL PRIMARY KEY,
  business_day  DATE         NOT NULL COMMENT '巡检的业务日（America/Los_Angeles）',
  check_no      INT          NOT NULL COMMENT '禁止组合编号（专题“交易状态机与钱货一致性”§3）',
  order_no      VARCHAR(32)  NOT NULL COMMENT '子单号',
  snapshot      JSON         NOT NULL COMMENT '各维度状态快照（不含个人信息）',
  status        VARCHAR(16)  NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN / RESOLVED / IGNORED',
  created_at    DATETIME(3)  NOT NULL,
  updated_at    DATETIME(3)  NOT NULL,
  UNIQUE KEY uk_day_check_order (business_day, check_no, order_no),
  KEY idx_status (status, created_at),
  KEY idx_order (order_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '钱货互锁禁止组合巡检结果（报表模块）';

INSERT IGNORE INTO consistency_diff (id, business_day, check_no, order_no, snapshot, status, created_at, updated_at)
SELECT id, business_day, check_no, order_no, snapshot, status, created_at, updated_at FROM trade_consistency_diff;

CREATE TABLE amount_check_diff (
  id               BIGINT        NOT NULL PRIMARY KEY,
  business_day     DATE          NOT NULL COMMENT '核对的业务日（America/Los_Angeles）',
  check_code       VARCHAR(32)   NOT NULL COMMENT 'AmountRules：PAY_ORDER_AMOUNT / PAID_AMOUNT / COLLECT_FLOW / LEDGER_RECEIPT / LEDGER_COLLECT / REFUND_LEDGER / REFUND_FLOW / LEDGER_REFUND / DUPLICATE_REFUND / DUPLICATE_REFUND_PAID_TXN / LEDGER_SUSPENSE',
  parent_order_no  VARCHAR(32)   NOT NULL DEFAULT '' COMMENT '父单号；日级核对（待匹配科目）为空串',
  ref_no           VARCHAR(64)   NOT NULL DEFAULT '' COMMENT '退款单号 / 科目编码等',
  expected         DECIMAL(18,2) NOT NULL COMMENT '基准值（订单侧或 0）',
  actual           DECIMAL(18,2) NOT NULL COMMENT '被核对值（支付、渠道流水或账本）',
  diff_amount      DECIMAL(18,2) NOT NULL COMMENT 'actual − expected',
  currency         CHAR(3)       NOT NULL DEFAULT 'USD',
  status           VARCHAR(16)   NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN / RESOLVED / IGNORED',
  created_at       DATETIME(3)   NOT NULL,
  updated_at       DATETIME(3)   NOT NULL,
  UNIQUE KEY uk_day_check_ref (business_day, check_code, parent_order_no, ref_no),
  KEY idx_status (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '金额一致性巡检差异';

CREATE TABLE recon_daily_summary (
  business_day        DATE         NOT NULL PRIMARY KEY,
  consistency_diffs   INT          NOT NULL DEFAULT 0 COMMENT '当日钱货互锁巡检命中数',
  amount_diffs        INT          NOT NULL DEFAULT 0 COMMENT '当日金额一致性差异数',
  tax_recalc_diffs    INT          NOT NULL DEFAULT 0 COMMENT '当日重算出差异的税务补算笔数（diff_amount ≠ 0）',
  events_incomplete   INT          NOT NULL DEFAULT 0 COMMENT '汇总时事件发布登记中超过 5 分钟未完成的条数',
  total_diffs         INT          NOT NULL DEFAULT 0,
  zero_diff           TINYINT      NOT NULL DEFAULT 0 COMMENT '1 = 四项全部为 0',
  computed_at         DATETIME(3)  NOT NULL,
  updated_at          DATETIME(3)  NOT NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '每日对账差异汇总（连续零差异天数）';
