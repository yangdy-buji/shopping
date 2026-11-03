-- 归属：inventory。一期收尾切片 D（变更 iteration-4 #400，检查表 D3 自营 COGS）：退货入仓按订单行原出库成本（SHIP 流水 unit_cost 按数量加权）
-- 记 RESTORE 流水 unit_cost 并发 ReturnRestocked，按 (item_id, biz_type) 查流水需要索引。只加索引（前向兼容）。
ALTER TABLE stock_log ADD KEY idx_item_type (item_id, biz_type);
