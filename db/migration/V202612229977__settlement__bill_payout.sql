-- 归属：settlement。结算单经渠道转账（iteration-5 #1068）：状态加 PAYING（渠道转账中，不能作废或改登记线下付款），被渠道拒绝时退回 CREATED 并记原因。
-- 只加可空列，前向兼容；status 列定义不变，原列注释里没有 PAYING。
ALTER TABLE settle_bill
  ADD COLUMN payout_error VARCHAR(64) NULL COMMENT '最近一次渠道转账被拒的原因码；转账中 status = PAYING，被拒退回 CREATED';
