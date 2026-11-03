-- 归属：trade（review 跟进 C：报表只读查询的索引，只加索引、不改列，前向兼容；变更 iteration-4 #195）。
-- report CrossModuleQueries 按时间区间取数，以下列原先无可用索引（以其他列打头的复合索引用不上纯区间），会全表扫描：
--   trade_order.paid_at             taxLines / orderTotals（财务报表，最长 366 天）
--   trade_order.updated_at          consistencyCandidates（钱货互锁巡检，前一业务日有变化的子单）
--   parent_order.paid_at            paymentFacts（金额巡检父单部分）
--   order_refund_detail.created_at  taxRefunds（按州销售税的退款冲回）
--   order_tax_recalc.quoted_at      taxRecalcDiffs / countTaxRecalcDiffs（每日对账汇总；paid_at 已有 idx_paid）
-- EXPLAIN 核实见 app ReportReadOnlyIntegrationTest#reportRangeQueriesCanUseTheirIndexes（断言 possible_keys）。
ALTER TABLE trade_order
  ADD KEY idx_paid (paid_at),
  ADD KEY idx_updated (updated_at);

ALTER TABLE parent_order
  ADD KEY idx_paid (paid_at);

ALTER TABLE order_refund_detail
  ADD KEY idx_created (created_at);

ALTER TABLE order_tax_recalc
  ADD KEY idx_quoted (quoted_at);
