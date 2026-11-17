-- 归属：aftersale。售后单的业务身份（平台 SPI 计划 A5，设计变更 platform-spi #30、#33；SPI 规范“业务身份规范 · 全链路传递”）。
-- 建单时取原子单的业务身份（TradeInternalApi.getOrderForAftersale(..).bizCode()）写入，之后不变。只存储与传递，不参与任何判定。
-- 默认空串：迁移后、新版本应用上线前由旧版本写入的行为空串（前向兼容），由下面的回填语句覆盖存量。
ALTER TABLE aftersale_order
  ADD COLUMN biz_code VARCHAR(64) NOT NULL DEFAULT '' COMMENT '原子单业务身份编码（如 self.vsmall.2c），建单时写入' AFTER parent_order_no,
  ADD KEY idx_biz_created (biz_code, created_at);

-- 存量回填（补充约定：本表有可推算的列就用 SQL CASE，不调用交易）。售后单的 seller_id、fulfillment_type 是建单时从
-- 原子单快照的（AftersaleFlow.create），规则与 V202612229010（trade_order 回填）逐字相同，所以结果与订单一致：
--   seller_id = 1：VOUCHER → voucher.self.vsmall.2c，CREDENTIAL → credential.self.vsmall.2c，其余 → self.vsmall.2c；
--   seller_id <> 1：s<id> 未登记，逐级回落到 vsmall.2c。
-- 不读 trade_order（禁止跨模块 join）；updated_at、version 不动（报表按 updated_at 增量同步）。
UPDATE aftersale_order
SET biz_code = CASE
    WHEN seller_id <> 1 THEN 'vsmall.2c'
    WHEN fulfillment_type = 'VOUCHER' THEN 'voucher.self.vsmall.2c'
    WHEN fulfillment_type = 'CREDENTIAL' THEN 'credential.self.vsmall.2c'
    ELSE 'self.vsmall.2c'
  END
WHERE biz_code = '';
