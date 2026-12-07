-- 归属：aftersale（变更 iteration-5 #839）。节点超时处理失败的退避：原来失败的单每分钟原样重试，一直失败就一直占每轮名额、刷错误日志。
-- 失败时累加次数并写下次可重试时间，扫描跳过未到时间的单；处理成功后清零。只加两列（INSTANT），不加索引：筛选仍走 idx_status_deadline。
ALTER TABLE aftersale_order
  ADD COLUMN timeout_fail_count INT         NOT NULL DEFAULT 0 COMMENT '节点超时处理连续失败次数，成功后清零',
  ADD COLUMN timeout_retry_at   DATETIME(3) NULL               COMMENT '超时处理失败后下次可重试时间（UTC），未失败为空';
