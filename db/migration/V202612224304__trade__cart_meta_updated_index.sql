-- 归属：trade。弃购邮件候选按 cart_meta.updated_at 区间扫描（迭代 6 切片 6B，变更 iteration-5 #158）。
ALTER TABLE cart_meta ADD KEY idx_updated (updated_at, user_id);
