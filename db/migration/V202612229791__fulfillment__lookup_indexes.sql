-- 全局 review H12（变更 iteration-5 #816）：这些列是查询条件但没有可用索引，数据量上来后会全表扫描
-- package：扫码出库 / 退回签收、卖家自发与直发回写按运单号查，不带承运商，用不上 uk_tracking (carrier_code, tracking_no)
ALTER TABLE `package`
  ADD KEY idx_tracking_direction (tracking_no, direction),
  ADD KEY idx_claimed_tracking (claimed_tracking_no);

-- service_work_order：同一履约单下工单的汇总、买家的工单列表与隐私清理
ALTER TABLE service_work_order
  ADD KEY idx_fulfillment (fulfillment_no),
  ADD KEY idx_buyer (buyer_id);
