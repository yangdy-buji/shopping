-- 归属：user（staff_reconcile_state）。新建表，前向兼容。
-- 员工对账游标（变更 5-#785，规格 §7.7，计划 Task 6）：记最近一次全部页处理成功的对账开始时间（UTC），
-- 下一轮按它减 5 分钟作为 updatedSince 增量拉取 Passport 成员；没有记录时全量拉取。sys_config 归属 config 模块且可在后台改，不适合存游标。
CREATE TABLE staff_reconcile_state (
  job             VARCHAR(64) NOT NULL COMMENT '任务名，如 user.staff-reconcile',
  last_success_at DATETIME(3) NOT NULL COMMENT '最近一次成功的本轮开始时间（UTC）',
  updated_at      DATETIME(3) NOT NULL,
  PRIMARY KEY (job)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '员工对账游标';
