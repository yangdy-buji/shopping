-- 归属：aftersale（review 跟进 C 残余风险，变更 iteration-4 #240–#242）。只加可空列与索引，前向兼容。
-- ① 退货面单购买占位：return_shipment 每个售后单唯一一行（uk_aftersale），条件更新抢占
--    （WHERE label_url IS NULL AND (label_claim_until IS NULL OR label_claim_until <= now)），抢到的请求才调履约 / 渠道买面单；
--    租约过期（进程在购买中退出）后允许新请求接管，接管时履约按“售后单号#1”、渠道按登记的 Shipment 先查是否已买到。
ALTER TABLE return_shipment
  ADD COLUMN label_claim_token VARCHAR(32) NULL COMMENT '面单购买占位令牌（PURCHASING）；回写或失败后清空',
  ADD COLUMN label_claim_until DATETIME(3) NULL COMMENT '面单购买占位租约到期（UTC），过期可被接管';

-- ② 人工重试退款的占位时间与操作人：进程在占位后、调支付前退出时 refund_status 停在 PROCESSING，
--    aftersale.compensate 按 refund_retry_at 超过阈值扫描，比对支付侧退款单后补发重试或推进到成功 / 失败。
ALTER TABLE aftersale_order
  ADD COLUMN refund_retry_at DATETIME(3) NULL COMMENT '最近一次人工重试退款置 PROCESSING 的时间（UTC）',
  ADD COLUMN refund_retry_by BIGINT NULL COMMENT '最近一次人工重试退款的操作人',
  ADD KEY idx_refund_retry (refund_status, refund_retry_at);
