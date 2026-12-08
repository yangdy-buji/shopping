-- 归属：supply。变更 iteration-5 #842：已处理的 supply_inbox 按 processed_at 分批删除（保留 30 天），补索引。
ALTER TABLE supply_inbox ADD KEY idx_supply_inbox_processed (status, processed_at);
