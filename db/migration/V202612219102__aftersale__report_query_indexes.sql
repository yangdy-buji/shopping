-- 归属：aftersale（review 跟进 C：报表只读查询的索引，只加索引、不改列，前向兼容；变更 iteration-4 #195）。
-- report 钱货互锁巡检（CrossModuleQueries.consistencyCandidates）按 updated_at 区间取前一业务日有变化的售后单，原先无可用索引。
ALTER TABLE aftersale_order
  ADD KEY idx_updated (updated_at);
