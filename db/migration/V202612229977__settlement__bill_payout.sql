-- 归属：settlement。结算单经渠道转账（iteration-5 #1068）：状态加 PAYING（渠道转账中，不能作废或改登记线下付款），被渠道拒绝时退回 CREATED 并记原因。
-- 只加可空列与参数，前向兼容。
ALTER TABLE settle_bill
  MODIFY COLUMN status VARCHAR(16) NOT NULL COMMENT 'CREATED 待付款 / PAYING 渠道转账中 / PAID 已付款 / VOID 已作废（清分退回待结算）',
  ADD COLUMN payout_error VARCHAR(64) NULL COMMENT '最近一次渠道转账被拒的原因码';
