-- 归属：trade。子单业务身份（平台 SPI 计划 A3，设计变更 platform-spi #9–#10；SPI 规范“业务身份规范 · 全链路传递”）。
-- 下单时由 config 模块 BizIdentityApi.resolve(sellerId, fulfillmentType, shipNodeType) 算出并写入，之后不变。
-- 默认空串：迁移后、新版本应用上线前由旧版本写入的行为空串（前向兼容），由下面的回填语句覆盖存量。
ALTER TABLE trade_order
  ADD COLUMN biz_code VARCHAR(64) NOT NULL DEFAULT '' COMMENT '业务身份编码（如 self.vsmall.2c），下单时写入' AFTER order_type,
  ADD KEY idx_biz_created (biz_code, created_at);

-- 存量回填：按 A2 的解析规则（BizIdentityRules）用 CASE 推算，不读 config 模块的 biz_identity 表（禁止跨模块 join），
-- 注册表按迁移时的预置 6 条硬编码：
--   seller_id = 1：VOUCHER → voucher.self.vsmall.2c，CREDENTIAL → credential.self.vsmall.2c，
--                  其余（PHYSICAL、SERVICE_APPOINTMENT）→ self.vsmall.2c（存量没有供应商直发，不出现 dropship）；
--   seller_id <> 1：s<id>.vsmall.2c 与其子身份均未登记，按“逐级取父编码”回落到 vsmall.2c。
-- updated_at、version 不动（回填不是业务变更，避免报表按 updated_at 增量同步时把全表当作变更）。
UPDATE trade_order
SET biz_code = CASE
    WHEN seller_id <> 1 THEN 'vsmall.2c'
    WHEN fulfillment_type = 'VOUCHER' THEN 'voucher.self.vsmall.2c'
    WHEN fulfillment_type = 'CREDENTIAL' THEN 'credential.self.vsmall.2c'
    ELSE 'self.vsmall.2c'
  END
WHERE biz_code = '';
