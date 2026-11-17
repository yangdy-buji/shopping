-- 归属：fulfillment。履约单、发货单的业务身份（平台 SPI 计划 A5，设计变更 platform-spi #30–#32；SPI 规范“业务身份规范 · 全链路传递”）。
-- 建单时取交易传入的子单业务身份（FulfillmentApi.FulfillCommand.bizCode = trade_order.biz_code）写入，之后不变；
-- 改派拆出的发货单与补发发货单沿用原发货单。只存储与传递，不参与任何判定。
-- 默认空串：迁移后、新版本应用上线前由旧版本写入的行为空串（前向兼容），由下面的回填语句覆盖存量。
ALTER TABLE fulfillment_order
  ADD COLUMN biz_code VARCHAR(64) NOT NULL DEFAULT '' COMMENT '子单业务身份编码（如 self.vsmall.2c），建单时写入' AFTER parent_order_no,
  ADD KEY idx_biz_created (biz_code, created_at);

ALTER TABLE delivery_order
  ADD COLUMN biz_code VARCHAR(64) NOT NULL DEFAULT '' COMMENT '子单业务身份编码，建单时写入（拆单、补发沿用原单）' AFTER parent_order_no,
  ADD KEY idx_biz_created (biz_code, created_at);

-- 存量回填（补充约定：本表有可推算的列就用 SQL CASE，不经交易）。履约单有 seller_id 与 fulfillment_type，
-- 规则与 V202612229010（trade_order 回填）逐字相同：交易的 biz_code 由子单的 seller_id、fulfillment_type 推算，
-- 履约单的这两列取自同一子单（FulfillCommand；服务行另建的 SERVICE_APPOINTMENT 履约单与实物同为 self），所以结果与订单一致：
--   seller_id = 1：VOUCHER → voucher.self.vsmall.2c，CREDENTIAL → credential.self.vsmall.2c，
--                  其余（PHYSICAL、SERVICE_APPOINTMENT）→ self.vsmall.2c（存量没有供应商直发）；
--   seller_id <> 1：s<id> 未登记，逐级回落到 vsmall.2c。
-- 不读 trade_order（禁止跨模块 join）；updated_at、version 不动（回填不是业务变更）。
UPDATE fulfillment_order
SET biz_code = CASE
    WHEN seller_id <> 1 THEN 'vsmall.2c'
    WHEN fulfillment_type = 'VOUCHER' THEN 'voucher.self.vsmall.2c'
    WHEN fulfillment_type = 'CREDENTIAL' THEN 'credential.self.vsmall.2c'
    ELSE 'self.vsmall.2c'
  END
WHERE biz_code = '';

-- 发货单没有履约类型列：取所属履约单（同模块的表，按 fulfillment_no 关联）；
-- 找不到履约单的（理论上没有）按卖家推算——发货单只属于实物与送装履约单，都不加业务形态段。
UPDATE delivery_order d
  JOIN fulfillment_order f ON f.fulfillment_no = d.fulfillment_no
SET d.biz_code = f.biz_code
WHERE d.biz_code = '' AND f.biz_code <> '';

UPDATE delivery_order
SET biz_code = CASE WHEN seller_id <> 1 THEN 'vsmall.2c' ELSE 'self.vsmall.2c' END
WHERE biz_code = '';
