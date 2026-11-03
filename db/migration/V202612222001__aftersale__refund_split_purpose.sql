-- 切片 P A19（变更 iteration-4 #360）：退款拆分带券用途，结算据此把赔付券（purpose = COMPENSATION）冲回赔付券负债而不是冲减收入。
-- 只追加可空列（前向兼容）；已有拆分行为空，按营销券处理（与修复前一致）。
ALTER TABLE aftersale_refund_split
  ADD COLUMN purpose VARCHAR(16) NULL COMMENT '券用途（COUPON：MARKETING / COMPENSATION），取自 order_amount_detail.purpose；其余组件为空' AFTER bearer;
