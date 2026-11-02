-- 归属：payment（review-money：报表只读查询的索引，只加索引、不改列，前向兼容）。
-- report 的财务报表 / 金额巡检按“成功状态 + 完成时间区间”取退款单（CrossModuleQueries.refundsPaid / refundFacts），
-- 钱货互锁巡检按 updated_at 区间取有变化的退款单（consistencyCandidates）；原有 idx_status_updated 以 status 打头，
-- 用不上纯 updated_at 区间，finished_at 则无索引，两者都会全表扫描。
ALTER TABLE refund_order
  ADD KEY idx_status_finished (status, finished_at),
  ADD KEY idx_updated (updated_at);
