-- 归属：payment。一期收尾切片 F（变更 iteration-4 #399，检查表 D2）：隐私删除时渠道客户去标识（user_id 改为 -id、记 erased_at），
-- 渠道 Customer ID 保留（法定交易记录 pay_transaction 仍引用；渠道侧删除 Customer 随 E7）。只追加可空列（前向兼容）。
ALTER TABLE pay_customer
  ADD COLUMN erased_at DATETIME(3) NULL COMMENT '隐私删除去标识时间（user_id 已改为 -id）';
