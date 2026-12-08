-- 归属：infra。变更 iteration-5 #842：consumed_event 按 consumed_at 分批删除（保留 30 天），补索引，避免按主键全表扫描。
ALTER TABLE consumed_event ADD KEY idx_consumed_at (consumed_at);
