-- 归属：user。买家生命周期最小实现（迭代 3 #29 协调人决定：切片 2 在用户模块实现，监听 OrderPaid 记首单时间；新客判定用它）。
-- 表结构按设计“用户、商家与权限·买家生命周期”；本迭代只做 OrderPaid → ACTIVE，沉睡扫描与 CustomerLifecycleChanged 随后续迭代（#67）。
CREATE TABLE customer_lifecycle (
  user_id           BIGINT       NOT NULL PRIMARY KEY,
  stage             VARCHAR(16)  NOT NULL DEFAULT 'NEW' COMMENT 'NEW / ACTIVE / DORMANT',
  first_paid_at     DATETIME(3)  NULL,
  first_order_no    VARCHAR(32)  NULL     COMMENT '首个已付父单号',
  first_by_identity TINYINT      NULL     COMMENT '首单时 isFirstPaidOrder 的值',
  last_paid_at      DATETIME(3)  NULL,
  paid_order_count  INT          NOT NULL DEFAULT 0 COMMENT '取自事件 buyerPaidOrderCount，只增不减（乱序时取较大值）',
  stage_changed_at  DATETIME(3)  NOT NULL,
  version           INT          NOT NULL DEFAULT 0,
  updated_at        DATETIME(3)  NOT NULL,
  KEY idx_stage_last_paid (stage, last_paid_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '买家生命周期；不存个人信息';
