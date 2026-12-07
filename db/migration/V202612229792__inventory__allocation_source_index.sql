-- 全局 review H12（变更 iteration-5 #816）：补发分配按售后单号（source_biz_no）做幂等查询，
-- uk_item_wh 以 order_no 开头用不上
ALTER TABLE order_allocation
  ADD KEY idx_source_biz (source_biz_no);
