-- 全局 review H12（变更 iteration-5 #816）：按支付单号查进行中的售后（拒付、退款回写），后台列表按父单号搜索
ALTER TABLE aftersale_order
  ADD KEY idx_pay (pay_no),
  ADD KEY idx_parent (parent_order_no);
