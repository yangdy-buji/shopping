-- 切片 P A17（变更 iteration-4 #361、#362）：线下退款登记（支票 / 银行转账），双人复核（复核人 ≠ 发起人）。
-- refund_order 追加设计中的线下退款列（迭代 2 建表时未建）；只追加可空列（前向兼容）。
ALTER TABLE refund_order
  ADD COLUMN offline_channel      VARCHAR(16)  NULL COMMENT 'CHECK / BANK_TRANSFER',
  ADD COLUMN offline_ref          VARCHAR(128) NULL COMMENT '支票号或转账流水号（不含账号与收款人信息）',
  ADD COLUMN offline_remark       VARCHAR(500) NULL COMMENT '发起说明',
  ADD COLUMN offline_requested_by BIGINT       NULL COMMENT '登记发起人',
  ADD COLUMN offline_requested_at DATETIME(3)  NULL,
  ADD COLUMN offline_approved_by  BIGINT       NULL COMMENT '复核人，须与发起人不同',
  ADD COLUMN offline_reviewed_at  DATETIME(3)  NULL,
  ADD KEY idx_biz_no (biz_no) COMMENT '后台按售后单号 / 交易流水号查退款',
  ADD KEY idx_channel_refund (channel_refund_id) COMMENT '后台与对账按渠道退款 ID 查';

-- 管理后台“支付与退款”按创建时间列支付单
ALTER TABLE pay_order ADD KEY idx_created (created_at);
