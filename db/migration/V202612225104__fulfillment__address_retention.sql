-- 归属：fulfillment。验收修复 B（变更 iteration-5 #331）：收件地址到期匿名化的标记，只加列加索引（N−1 兼容）。
ALTER TABLE delivery_order
  ADD COLUMN address_anonymized_at DATETIME(3) NULL COMMENT '收件地址到期匿名化时间（快照已只含州与邮编）',
  ADD KEY idx_addr_retention (address_anonymized_at, updated_at);
ALTER TABLE service_work_order
  ADD COLUMN address_anonymized_at DATETIME(3) NULL COMMENT '服务地址到期匿名化时间（快照已只含州与邮编）',
  ADD KEY idx_addr_retention (address_anonymized_at, updated_at);
