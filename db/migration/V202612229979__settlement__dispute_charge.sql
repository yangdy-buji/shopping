-- 归属：settlement。拒付败诉后由商家承担（iteration-5 #1069）：记下败诉的结果与金额，运营据此向商家追款。
ALTER TABLE settle_hold
  ADD COLUMN lost_amount   DECIMAL(18,2) NULL COMMENT '拒付败诉或接受时被扣回的金额，空为还没败诉' AFTER parent_order_no,
  ADD COLUMN lost_currency CHAR(3)       NULL AFTER lost_amount;
