-- 归属：payment（一期收尾切片 O，变更 iteration-4 #387）。工作台支付成功率经报表只读例外按创建时间区间统计买家支付单
-- （report DashboardQueries.payOrderCounts），原有索引 idx_payer_created 以 user_id 居中、区间查询用不上。只加索引，前向兼容。
ALTER TABLE pay_order
  ADD KEY idx_created (created_at);
