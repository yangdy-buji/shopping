-- 归属：payment。支付单与退款单的业务身份（平台 SPI 计划 A4，设计变更 platform-spi #16–#22；SPI 规范“业务身份规范 · 全链路传递”）。
-- 支付单按父单建，取父单身份（各子单身份的最近公共祖先，platform-spi #11）：由交易在发起支付 / 零元结算 / 关单 tryClose 时传入，
-- 建单后不变；退款单取原支付单的 biz_code。
-- 默认空串：迁移后、新版本应用上线前由旧版本写入的行为空串（前向兼容）。
ALTER TABLE pay_order
  ADD COLUMN biz_code VARCHAR(64) NOT NULL DEFAULT '' COMMENT '业务身份编码（父单身份，如 self.vsmall.2c），建单时写入' AFTER biz_type,
  ADD KEY idx_biz_created (biz_code, created_at);

ALTER TABLE refund_order
  ADD COLUMN biz_code VARCHAR(64) NOT NULL DEFAULT '' COMMENT '业务身份编码，取原支付单的 biz_code' AFTER biz_no,
  ADD KEY idx_biz_created (biz_code, created_at);

-- 存量不在本脚本回填：两张表都没有 seller_id、履约类型等可按规则推算的列，又不能 join 交易的表。
-- 回填由交易侧一次性任务 trade.payment-biz-code-backfill（PaymentBizCodeBackfill）按父单号向交易查父单身份后，
-- 调支付 PaymentBizCodeApi.backfillBizCodes 只写空值行（同时把该支付单下的空值退款单补成支付单的值）；不改 updated_at 与 version。
